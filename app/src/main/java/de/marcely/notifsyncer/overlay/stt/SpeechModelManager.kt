package de.marcely.notifsyncer.overlay.stt

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.WhisperModelSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One file of a model: where it comes from and how big it is. */
data class ModelFile(val name: String, val url: String, val sizeBytes: Long)

/** An on-device speech model, downloaded on demand. */
enum class SpeechModel(val id: String, val files: List<ModelFile>) {
    WHISPER_BASE(
        "whisper-base",
        hf("sherpa-onnx-whisper-base", "bb53ee204431c90d314c1cc08d28d23e5b7927cc", "base-encoder.int8.onnx" to 29_120_534L, "base-decoder.int8.onnx" to 130_672_026L, "base-tokens.txt" to 816_730L)
    ),
    WHISPER_SMALL(
        "whisper-small",
        hf("sherpa-onnx-whisper-small", "8f3c18b358db4d1f2fc1eae49d75cd20989e4309", "small-encoder.int8.onnx" to 112_442_483L, "small-decoder.int8.onnx" to 262_226_114L, "small-tokens.txt" to 816_730L)
    ),
    PARAKEET_V3(
        "parakeet-tdt-0.6b-v3",
        hf(
            "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "ed5d745623472f97cfc2e6c2916ee248798fc5a8",
            "encoder.int8.onnx" to 652_282_294L, "decoder.int8.onnx" to 11_845_274L,
            "joiner.int8.onnx" to 6_355_277L, "tokens.txt" to 93_939L
        )
    ),
    /** Tells which of the chosen languages is spoken (experimental), see [LanguageId]. */
    LANGUAGE_ID(
        "lang-id-ecapa",
        listOf(
            languageIdFile("lang-id-ecapa.onnx", 759_814L),
            languageIdFile("lang-id-ecapa.onnx.data", 85_327_872L)
        )
    ),
    /** Voice activity detection: tells when you started and stopped speaking. Needed by all local models. */
    SILERO_VAD(
        "silero-vad",
        listOf(ModelFile("silero_vad.onnx", "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx", 643_854L))
    );

    val totalBytes: Long get() = files.sumOf { it.sizeBytes }

    companion object {
        fun forEngine(engine: SpeechEngineType, whisperSize: WhisperModelSize): SpeechModel? = when (engine) {
            SpeechEngineType.GOOGLE -> null
            SpeechEngineType.WHISPER -> if (whisperSize == WhisperModelSize.SMALL) WHISPER_SMALL else WHISPER_BASE
            SpeechEngineType.PARAKEET -> PARAKEET_V3
        }
    }
}

/** SpeechBrain's VoxLingua107 model, converted to ONNX for Kesha Voice Kit; one fixed revision. */
private fun languageIdFile(name: String, size: Long) = ModelFile(
    name, "https://huggingface.co/aoiandroid/SpeechBrain-coreml/resolve/3b2760ebce584c5f2af0872e8b8b1e39b612bd91/$name", size
)

/** Files of a Hugging Face repository at one fixed [revision], which their sizes belong to. */
private fun hf(repo: String, revision: String, vararg files: Pair<String, Long>): List<ModelFile> =
    files.map { (name, size) -> ModelFile(name, "https://huggingface.co/csukuangfj/$repo/resolve/$revision/$name", size) }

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
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val rootDir = File(appContext.filesDir, "stt-models")

    private val _states = MutableStateFlow(SpeechModel.entries.associateWith { stateOnDisk(it) })
    val states: StateFlow<Map<SpeechModel, ModelState>> = _states.asStateFlow()

    private val downloads = mutableMapOf<SpeechModel, Job>()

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

        downloads[model] = scope.launch {
            var done = 0L
            try {
                for (part in parts) {
                    for (file in part.files) {
                        val target = fileOf(part, file.name)
                        if (target.isFile && target.length() == file.sizeBytes) {
                            done += file.sizeBytes
                            continue
                        }
                        val base = done
                        downloadFile(file, target) { bytes ->
                            done = base + bytes
                            setState(model, ModelState.Downloading((done.toFloat() / total).coerceIn(0f, 1f), done, total))
                        }
                        done = base + file.sizeBytes
                    }
                    if (part != model) setState(part, stateOnDisk(part))
                }
                setState(model, stateOnDisk(model))
            } catch (e: kotlinx.coroutines.CancellationException) {
                setState(model, stateOnDisk(model))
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

    fun delete(model: SpeechModel) {
        cancelDownload(model)
        if (model == SpeechModel.LANGUAGE_ID) LanguageId.release()
        synchronized(recognizerLock) {
            if (loadedKey?.model == model) releaseRecognizerLocked()
        }
        dirOf(model).deleteRecursively()
        setState(model, ModelState.NotDownloaded)
    }

    private suspend fun downloadFile(file: ModelFile, target: File, onProgress: (Long) -> Unit) {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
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
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location") ?: throw IOException("Redirect without location")
                connection.disconnect()
                url = URL(url, location)
                if (++redirects > 8) throw IOException("Too many redirects")
                continue
            }
            if (code != HttpURLConnection.HTTP_OK) {
                connection.disconnect()
                throw IOException("HTTP $code for ${file.name}")
            }
            break
        }

        try {
            var read = 0L
            var lastReport = 0L
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        if (read - lastReport > 512 * 1024) {
                            lastReport = read
                            onProgress(read)
                        }
                    }
                }
            }
            if (read != file.sizeBytes) {
                throw IOException("${file.name}: got $read of ${file.sizeBytes} bytes")
            }
            if (!part.renameTo(target)) throw IOException("Could not store ${file.name}")
        } finally {
            connection.disconnect()
            if (part.exists() && !target.exists()) part.delete()
        }
    }

    // ---- Loaded recognizer ----------------------------------------------------------------------

    private data class RecognizerKey(val model: SpeechModel, val language: String)

    private val recognizerLock = Any()
    private var loadedKey: RecognizerKey? = null
    private var loaded: OfflineRecognizer? = null

    /**
     * The recognizer for [model], loaded if needed (slow: call off the main thread). [language] is
     * a Whisper language code ("de"), or "" to detect it; Parakeet detects it by itself.
     */
    fun obtainRecognizer(model: SpeechModel, language: String): OfflineRecognizer {
        val key = RecognizerKey(model, if (model == SpeechModel.PARAKEET_V3) "" else language)
        synchronized(recognizerLock) {
            loaded?.let { if (loadedKey == key) return it }
            releaseRecognizerLocked()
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
    }

    /** [language] is ISO 639-1, "" if the model doesn't say. */
    data class Decoded(val text: String, val language: String)

    /**
     * Transcribes [audio] (slow: call off the main thread). [options] apply to this one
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

    /** Frees the loaded model's memory (e.g. when another engine was chosen). */
    fun releaseRecognizer() = synchronized(recognizerLock) { releaseRecognizerLocked() }

    private fun releaseRecognizerLocked() {
        try { loaded?.release() } catch (_: Exception) {}
        loaded = null
        loadedKey = null
    }

    val vadModelPath: String get() = fileOf(SpeechModel.SILERO_VAD, "silero_vad.onnx").path

    companion object {
        private const val TAG = "SpeechModels"
    }
}
