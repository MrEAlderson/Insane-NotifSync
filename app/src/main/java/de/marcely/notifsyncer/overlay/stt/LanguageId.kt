package de.marcely.notifsyncer.overlay.stt

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import java.nio.FloatBuffer
import java.util.concurrent.Executors

/**
 * Which of the chosen languages is spoken: SpeechBrain's VoxLingua107 ECAPA-TDNN (Apache-2.0), a
 * model made only for telling languages apart, run on the device with ONNX Runtime. It takes
 * 16 kHz audio and rates 107 languages; only the chosen ones are compared, so that a short phrase
 * from a car's microphone is never taken for a language nobody speaks. (Experimental.)
 *
 * One per process, loaded when first needed; given back when Android runs short of memory while
 * the app is in the background.
 */
object LanguageId {
    private const val TAG = "LanguageId"
    private const val RETRY_AFTER_MS = 30_000L
    /** Past about this much audio the model learns little, and the wait grows with it. */
    private const val MAX_SAMPLES = 6 * 16_000

    /** The model's 107 outputs, in order: ISO 639-1 codes (and a few others). */
    private val LABELS = listOf(
        "ab", "af", "am", "ar", "as", "az", "ba", "be", "bg", "bn", "bo", "br", "bs", "ca", "ceb",
        "cs", "cy", "da", "de", "el", "en", "eo", "es", "et", "eu", "fa", "fi", "fo", "fr", "gl",
        "gn", "gu", "gv", "ha", "haw", "hi", "hr", "ht", "hu", "hy", "ia", "id", "is", "it", "iw",
        "ja", "jw", "ka", "kk", "km", "kn", "ko", "la", "lb", "ln", "lo", "lt", "lv", "mg", "mi",
        "mk", "ml", "mn", "mr", "ms", "mt", "my", "ne", "nl", "nn", "no", "oc", "pa", "pl", "ps",
        "pt", "ro", "ru", "sa", "sco", "sd", "si", "sk", "sl", "sn", "so", "sq", "sr", "su", "sv",
        "sw", "ta", "te", "tg", "th", "tk", "tl", "tr", "tt", "uk", "ur", "uz", "vi", "war", "yi",
        "yo", "zh"
    )

    /** Codes Android uses that the model knows by another name. */
    private val ALIASES = mapOf("he" to "iw", "nb" to "no", "jv" to "jw", "fil" to "tl")

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "language-id").apply { isDaemon = true } }
    private val lock = Any()
    private var session: OrtSession? = null
    /** No ONNX Runtime for this processor: for good. */
    @Volatile private var broken = false
    /** Any other failure (memory, say) is tried again after a while. */
    @Volatile private var retryAt = 0L
    @Volatile private var watching = false

    /**
     * ONNX Runtime isn't in the APK, see [OnnxRuntimeLibrary]. Loaded by hand before its Java part
     * is first used, it is there when that one's small library (in the APK) asks for it by name.
     */
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private fun loadRuntime(models: SpeechModelManager) =
        System.load(models.fileOf(SpeechModel.LANGUAGE_ID, OnnxRuntimeLibrary.NAME).path)

    /** Loads the model ahead, so that the first listening doesn't wait for it. */
    fun warm(context: Context, models: SpeechModelManager) {
        watchMemory(context.applicationContext)
        worker.execute { synchronized(lock) { load(models) } }
    }

    /**
     * How likely each of [codes] ("de", "en") is the language of [audio] (16 kHz, -1..1), among
     * them alone; null if it can't tell. Slow: call off the main thread.
     */
    fun identify(models: SpeechModelManager, audio: FloatArray, codes: List<String>): Map<String, Float>? {
        val wanted = codes.distinct().mapNotNull { code ->
            LABELS.indexOf(ALIASES[code] ?: code).takeIf { it >= 0 }?.let { code to it }
        }
        if (wanted.isEmpty() || audio.isEmpty()) return null
        val count = minOf(audio.size, MAX_SAMPLES)
        val started = SystemClock.uptimeMillis()
        return try {
            synchronized(lock) {
                val model = load(models) ?: return null
                val env = OrtEnvironment.getEnvironment()
                val input = FloatBuffer.wrap(audio, audio.size - count, count).slice()
                OnnxTensor.createTensor(env, input, longArrayOf(1, count.toLong())).use { tensor ->
                    model.run(mapOf(model.inputNames.first() to tensor)).use { out ->
                        // Probabilities over all languages: shared out among the chosen.
                        val probabilities = (out.get(0) as OnnxTensor).floatBuffer
                        val raw = wanted.map { (code, i) -> code to probabilities.get(i) }
                        val sum = raw.sumOf { it.second.toDouble() }
                        if (sum <= 0) null else raw.associate { (code, p) -> code to (p / sum).toFloat() }
                    }
                }
            }.also { Log.d(TAG, "$it in ${SystemClock.uptimeMillis() - started} ms (${count / 16} ms of audio)") }
        } catch (e: Throwable) {
            Log.w(TAG, "Language identification failed", e)
            null
        }
    }

    /** [identify] on a thread of its own; [done] runs on it. */
    fun identifyAsync(models: SpeechModelManager, audio: FloatArray, codes: List<String>, done: (Map<String, Float>?) -> Unit) {
        worker.execute { done(identify(models, audio, codes)) }
    }

    /** Lets the model go, if it is loaded. */
    fun release() {
        worker.execute {
            synchronized(lock) {
                try { session?.close() } catch (_: Exception) {}
                session = null
            }
        }
    }

    private fun load(models: SpeechModelManager): OrtSession? {
        session?.let { return it }
        if (broken || SystemClock.uptimeMillis() < retryAt || !models.isReady(SpeechModel.LANGUAGE_ID)) return null
        return try {
            val started = SystemClock.uptimeMillis()
            loadRuntime(models)
            val env = OrtEnvironment.getEnvironment()
            // Not all the cores: the recognizer and the microphone want theirs.
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 3)
            val path = models.fileOf(SpeechModel.LANGUAGE_ID, "lang-id-ecapa.onnx").path
            OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(threads)
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                env.createSession(path, options)
            }.also {
                session = it
                Log.i(TAG, "Language model loaded in ${SystemClock.uptimeMillis() - started} ms")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Language model could not be loaded", e)
            if (e is LinkageError) broken = true else retryAt = SystemClock.uptimeMillis() + RETRY_AFTER_MS
            null
        }
    }

    private fun watchMemory(app: Context) {
        if (watching) return
        watching = true
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                @Suppress("DEPRECATION")
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) release()
            }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = release()
        })
    }
}
