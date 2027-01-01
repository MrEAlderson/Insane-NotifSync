package de.marcely.notifsyncer.overlay.stt

import android.content.Context
import android.os.Process
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import de.marcely.notifsyncer.BuildConfig
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.WhisperModelSize
import de.marcely.notifsyncer.utils.supervisedScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** One file of a model: where it comes from, how big it is, and its checksum. */
data class ModelFile(
    val name: String,
    val url: String,
    val sizeBytes: Long,
    val sha256: String,
    /** Set if the file is a part of a ZIP file at [url]. Size and checksum are those of the unpacked file. */
    val packed: PackedRange? = null
) {
    val downloadBytes: Long get() = packed?.length ?: sizeBytes
}

/** The compressed (deflate) data of one file within a ZIP file. */
data class PackedRange(val offset: Long, val length: Long)

/** An on-device speech model, downloaded on demand. */
enum class SpeechModel(val id: String, val files: List<ModelFile>) {
    WHISPER_BASE(
        "whisper-base",
        hf(
            "sherpa-onnx-whisper-base", "bb53ee204431c90d314c1cc08d28d23e5b7927cc",
            HfFile("base-encoder.int8.onnx", 29_120_534L, "0b8fb1304b6109976038efff5ace81720e00386f3ff6b54ee8c75291ca0a1e11"),
            HfFile("base-decoder.int8.onnx", 130_672_026L, "9759d217388a01b3a4c7c15533201067b48ae819c4daafc8624e64b9409dc02d"),
            HfFile("base-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126")
        )
    ),
    WHISPER_SMALL(
        "whisper-small",
        hf(
            "sherpa-onnx-whisper-small", "8f3c18b358db4d1f2fc1eae49d75cd20989e4309",
            HfFile("small-encoder.int8.onnx", 112_442_483L, "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9"),
            HfFile("small-decoder.int8.onnx", 262_226_114L, "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee"),
            HfFile("small-tokens.txt", 816_730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126")
        )
    ),
    PARAKEET_V3(
        "parakeet-tdt-0.6b-v3",
        hf(
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "1b9656b62082e659d631466eedad15e7fa75b2e0",
            HfFile("encoder.int8.onnx", 653_312_901L, "75746d7d8c3c386eb12e4a853f97bc821c577f2635aba078777ed3466c5dfd2f"),
            HfFile("decoder.int8.onnx", 11_845_274L, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
            HfFile("joiner.int8.onnx", 6_355_277L, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
            HfFile("tokens.txt", 93_939L, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d")
        )
    ),
    /** Tells which of the chosen languages is spoken (experimental), see [LanguageId]. With what runs it. */
    LANGUAGE_ID(
        "lang-id-ecapa",
        listOf(
            OnnxRuntimeLibrary.file(BuildConfig.FLAVOR, Process.is64Bit()),
            languageIdFile("lang-id-ecapa.onnx", 759_814L, "4af3b6a5b4165f78715fe363ed6b7650d5f77ed0a6e2966c500eadc46252a288"),
            languageIdFile("lang-id-ecapa.onnx.data", 85_327_872L, "78fefd776536f4a686bcf705dedb8e9a497b924a2107a949b42a24b2b90174a2")
        )
    ),
    /** Voice activity detection: tells when you started and stopped speaking. Needed by all local models. */
    SILERO_VAD(
        "silero-vad",
        listOf(
            ModelFile(
                // Silero VAD v6.3
                "silero_vad.onnx",
                "https://raw.githubusercontent.com/snakers4/silero-vad/63d4a2a7bfce8cd9bb39ed8fa0afcb5236d73e01/src/silero_vad/data/silero_vad.onnx",
                2_204_103L, "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31"
            )
        )
    );

    /** What has to be downloaded for it. */
    val totalBytes: Long get() = files.sumOf { it.downloadBytes }

    companion object {
        fun forEngine(engine: SpeechEngineType, whisperSize: WhisperModelSize): SpeechModel? = when (engine) {
            SpeechEngineType.GOOGLE -> null
            SpeechEngineType.WHISPER -> if (whisperSize == WhisperModelSize.SMALL) WHISPER_SMALL else WHISPER_BASE
            SpeechEngineType.PARAKEET -> PARAKEET_V3
        }
    }
}

/** SpeechBrain's VoxLingua107 model, converted to ONNX for Kesha Voice Kit; one fixed revision. */
private fun languageIdFile(name: String, size: Long, sha256: String) = ModelFile(
    name, "https://huggingface.co/aoiandroid/SpeechBrain-coreml/resolve/3b2760ebce584c5f2af0872e8b8b1e39b612bd91/$name", size, sha256
)

private class HfFile(val name: String, val size: Long, val sha256: String)

/** Files of a Hugging Face repository at one fixed [revision], which their sizes and checksums belong to. */
private fun hf(repo: String, revision: String, vararg files: HfFile): List<ModelFile> =
    files.map { ModelFile(it.name, "https://huggingface.co/csukuangfj/$repo/resolve/$revision/${it.name}", it.size, it.sha256) }

sealed interface ModelState {
    data object NotDownloaded : ModelState
    /** [progress] 0..1 over all files of the model (and the VAD, if it is fetched along). */
    data class Downloading(val progress: Float, val downloadedBytes: Long, val totalBytes: Long) : ModelState
    data object Ready : ModelState
    data class Failed(val message: String) : ModelState
}

/**
 * Downloads, stores and loads the on-device speech models. Files live in
 * `filesDir/stt-models/<model id>/`. One recognizer is kept loaded (loading a model takes a few
 * seconds), and replaced when another model or language is needed.
 */
class SpeechModelManager(context: Context) {
    private val appContext = context.applicationContext
    private val scope = supervisedScope(TAG, Dispatchers.IO)
    private val rootDir = File(appContext.filesDir, "stt-models")

    private val _states = MutableStateFlow(SpeechModel.entries.associateWith { stateOnDisk(it) })
    val states: StateFlow<Map<SpeechModel, ModelState>> = _states.asStateFlow()

    private val downloads = mutableMapOf<SpeechModel, Job>()
    /** One download or deletion of a model's files at a time: a cancelled download may still be at it. */
    private val fileLocks = SpeechModel.entries.associateWith { Mutex() }

    private fun dirOf(model: SpeechModel) = File(rootDir, model.id)
    fun fileOf(model: SpeechModel, name: String) = File(dirOf(model), name)

    private fun stateOnDisk(model: SpeechModel): ModelState =
        // A file is only moved in place once it arrived completely (see downloadFile).
        if (model.files.all { fileOf(model, it.name).let { f -> f.isFile && f.length() == it.sizeBytes } }) {
            ModelState.Ready
        } else {
            ModelState.NotDownloaded
        }

    fun isReady(model: SpeechModel): Boolean = _states.value[model] == ModelState.Ready

    /** The model plus the voice detector are on the device. */
    fun isUsable(model: SpeechModel): Boolean = isReady(model) && isReady(SpeechModel.SILERO_VAD)

    private fun setState(model: SpeechModel, state: ModelState) = _states.update { it + (model to state) }

    /** Downloads [model] (and the voice detector, if missing). */
    @Synchronized
    fun download(model: SpeechModel) {
        if (downloads[model]?.isActive == true) return
        val parts = buildList {
            add(model)
            if (model != SpeechModel.SILERO_VAD && !isReady(SpeechModel.SILERO_VAD)) add(SpeechModel.SILERO_VAD)
        }
        val total = parts.sumOf { it.totalBytes }
        setState(model, ModelState.Downloading(0f, 0L, total))

        downloads[model] = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var done = 0L
            try {
                // Undispatched, this is still the caller's (main) thread, and withContext(IO) wouldn't
                // leave it: the scope is on IO already. yield() does.
                yield()
                for (part in parts) {
                    fileLocks.getValue(part).withLock {
                        for (file in part.files) {
                            val target = fileOf(part, file.name)
                            if (target.isFile && target.length() == file.sizeBytes) {
                                done += file.downloadBytes
                                continue
                            }
                            val base = done
                            downloadFile(file, target) { bytes ->
                                done = base + bytes
                                setState(model, ModelState.Downloading((done.toFloat() / total).coerceIn(0f, 1f), done, total))
                            }
                            done = base + file.downloadBytes
                        }
                        // Left over from an earlier version of the app.
                        dirOf(part).listFiles()?.filter { f -> part.files.none { it.name == f.name } }?.forEach { it.delete() }
                    }
                    if (part != model) setState(part, stateOnDisk(part))
                }
                setState(model, stateOnDisk(model))
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Unless it was started again meanwhile.
                synchronized(this@SpeechModelManager) {
                    if (downloads[model]?.isActive != true) setState(model, stateOnDisk(model))
                }
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Download of ${model.id} failed", e)
                setState(model, ModelState.Failed(e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun cancelDownload(model: SpeechModel) {
        synchronized(this) { downloads.remove(model) }?.cancel()
    }

    /** Returns at once; the files go once nothing uses them anymore. */
    fun delete(model: SpeechModel) {
        cancelDownload(model)
        // Nobody starts using it from now on.
        setState(model, ModelState.NotDownloaded)
        // Undispatched, so that a download started right after this waits its turn.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileLocks.getValue(model).withLock {
                yield() // Off the caller's thread, see download().
                if (model == SpeechModel.LANGUAGE_ID) LanguageId.release()
                val released = CompletableDeferred<Unit>()
                runOnWorker {
                    if (loadedKey?.model == model) releaseLoaded()
                    released.complete(Unit)
                }
                released.await()
                dirOf(model).deleteRecursively()
            }
        }
    }

    private suspend fun downloadFile(file: ModelFile, target: File, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        val free = appContext.filesDir.usableSpace
        if (free < file.sizeBytes + SPARE_BYTES) {
            throw IOException("Not enough storage: ${(file.sizeBytes + SPARE_BYTES - free) / 1_000_000 + 1} MB more needed")
        }
        val part = File(target.path + ".part")
        part.delete()
        var url = URL(file.url)
        var connection: HttpURLConnection
        // HttpURLConnection doesn't follow redirects to another host on its own (Hugging Face and
        // GitHub both redirect to their CDNs).
        var redirects = 0
        while (true) {
            connection = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                // One byte more than needed: Inflater may ask for it at the end.
                file.packed?.let { setRequestProperty("Range", "bytes=${it.offset}-${it.offset + it.length}") }
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location") ?: throw IOException("Redirect without location")
                connection.disconnect()
                url = URL(url, location)
                if (++redirects > 8) throw IOException("Too many redirects")
                continue
            }
            if (code != if (file.packed != null) HttpURLConnection.HTTP_PARTIAL else HttpURLConnection.HTTP_OK) {
                connection.disconnect()
                throw IOException("HTTP $code for ${file.name}")
            }
            break
        }

        val inflater = file.packed?.let { Inflater(true) }
        try {
            var read = 0L
            var lastReport = 0L
            val digest = MessageDigest.getInstance("SHA-256")
            connection.inputStream.let { if (inflater != null) InflaterInputStream(it, inflater, 64 * 1024) else it }.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        read += n
                        if (read - lastReport > 512 * 1024) {
                            lastReport = read
                            onProgress(inflater?.bytesRead ?: read)
                        }
                    }
                }
            }
            if (read != file.sizeBytes) {
                throw IOException("${file.name}: got $read of ${file.sizeBytes} bytes")
            }
            // A damaged model can crash the app from native code when it is loaded.
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            if (sha256 != file.sha256) throw IOException("${file.name} arrived damaged, please try again")
            // Since Android 17, a native library that could be written to is refused.
            if (file.name.endsWith(".so")) part.setReadOnly()
            if (!part.renameTo(target)) throw IOException("Could not store ${file.name}")
        } finally {
            inflater?.end()
            connection.disconnect()
            if (part.exists() && !target.exists()) part.delete()
        }
    }

    // ---- Loaded recognizer ----------------------------------------------------------------------

    /**
     * The recognizer lives in native memory: released while it transcribes, it would take the whole
     * app down. So everything to do with it runs here, one after another. Shared by all cards.
     */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "local-stt").apply { isDaemon = true } }

    fun runOnWorker(task: () -> Unit) = worker.execute {
        try {
            task()
        } catch (e: Throwable) {
            Log.e(TAG, "Speech task failed", e)
        }
    }

    private data class RecognizerKey(val model: SpeechModel, val language: String)

    // Only touched on the worker.
    private var loadedKey: RecognizerKey? = null
    private var loaded: OfflineRecognizer? = null

    /**
     * The recognizer for [model], loaded if needed. Only on the worker ([runOnWorker]). [language] is
     * a Whisper language code ("de"), or "" to detect it; Parakeet detects it by itself.
     */
    fun obtainRecognizer(model: SpeechModel, language: String): OfflineRecognizer {
        val key = RecognizerKey(model, if (model == SpeechModel.PARAKEET_V3) "" else language)
        loaded?.let { if (loadedKey == key) return it }
        releaseLoaded()
        // With a file missing, native code would fail in ways that can't be caught.
        check(stateOnDisk(model) == ModelState.Ready) { "${model.id} is not on the device" }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val modelConfig = when (model) {
            SpeechModel.WHISPER_BASE, SpeechModel.WHISPER_SMALL -> {
                val prefix = if (model == SpeechModel.WHISPER_SMALL) "small" else "base"
                OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = fileOf(model, "$prefix-encoder.int8.onnx").path,
                        decoder = fileOf(model, "$prefix-decoder.int8.onnx").path,
                        language = key.language,
                        task = "transcribe"
                    ),
                    tokens = fileOf(model, "$prefix-tokens.txt").path,
                    modelType = "whisper",
                    numThreads = threads
                )
            }
            SpeechModel.PARAKEET_V3 -> OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = fileOf(model, "encoder.int8.onnx").path,
                    decoder = fileOf(model, "decoder.int8.onnx").path,
                    joiner = fileOf(model, "joiner.int8.onnx").path
                ),
                tokens = fileOf(model, "tokens.txt").path,
                modelType = "nemo_transducer",
                numThreads = threads
            )
            SpeechModel.LANGUAGE_ID, SpeechModel.SILERO_VAD -> throw IllegalArgumentException("Not a recognizer model")
        }
        val started = System.currentTimeMillis()
        val recognizer = OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = modelConfig))
        Log.i(TAG, "Loaded ${model.id} (language '${key.language}') in ${System.currentTimeMillis() - started} ms")
        loaded = recognizer
        loadedKey = key
        return recognizer
    }

    /** [language] is ISO 639-1, "" if the model doesn't say. */
    data class Decoded(val text: String, val language: String)

    /**
     * Transcribes [audio]. Only on the worker ([runOnWorker]). [options] apply to this one
     * transcription only; Whisper knows "language" and "language_candidates".
     */
    fun decode(
        model: SpeechModel, language: String, audio: FloatArray, sampleRate: Int,
        options: Map<String, String> = emptyMap()
    ): Decoded {
        val recognizer = obtainRecognizer(model, language)
        val stream = recognizer.createStream()
        try {
            options.forEach { (key, value) -> stream.setOption(key, value) }
            stream.acceptWaveform(audio, sampleRate)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            return Decoded(result.text, result.lang.removePrefix("<|").removeSuffix("|>"))
        } finally {
            stream.release()
        }
    }

    /** Frees the loaded model's memory (e.g. when another engine was chosen), once it isn't in use. */
    fun releaseRecognizer() = runOnWorker { releaseLoaded() }

    private fun releaseLoaded() {
        val current = loaded ?: return
        loaded = null
        loadedKey = null
        current.release()
    }

    val vadModelPath: String get() = fileOf(SpeechModel.SILERO_VAD, "silero_vad.onnx").path

    companion object {
        private const val TAG = "SpeechModels"
        /** Storage left free after a download. */
        private const val SPARE_BYTES = 50L * 1024 * 1024
    }
}
