package de.marcely.notifsyncer.overlay.stt

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * On-device recognition with Whisper or Parakeet (sherpa-onnx):
 *
 * 1. The microphone is recorded raw (no gain tricks: both models were trained on real, noisy
 *    recordings and cope with it better than with processed audio).
 * 2. Silero VAD, a small neural voice detector that tells speech from road noise far better than
 *    a level threshold, decides when you started and stopped talking.
 * 3. The whole utterance (with a little audio before it) is transcribed at once. While dictating,
 *    a preliminary transcription runs every few seconds so text shows up during long messages.
 */
class LocalSpeechEngine(
    private val models: SpeechModelManager,
    private val model: SpeechModel
) : SpeechEngine {
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var turn = 0
    @Volatile private var finishRequested = false
    private var thread: Thread? = null

    override fun start(request: ListenRequest, callbacks: SpeechCallbacks) {
        stop()
        val t = ++turn
        finishRequested = false
        val language = whisperLanguage(request.languages)
        // Load the model while the user speaks (takes a few seconds the first time).
        worker.execute { runCatching { models.obtainRecognizer(model, language) }.onFailure { Log.e(TAG, "Model load failed", it) } }
        thread = Thread({ record(t, request, language, callbacks) }, "local-stt-mic").apply { start() }
    }

    override fun finishNow() {
        finishRequested = true
    }

    override fun stop() {
        turn++
        finishRequested = false
        thread?.let { th -> try { th.join(500) } catch (_: Exception) {} }
        thread = null
    }

    private fun post(t: Int, block: () -> Unit) = main.post { if (turn == t) block() }

    @SuppressLint("MissingPermission") // checked by VoiceReplyController before listening
    private fun record(t: Int, request: ListenRequest, language: String, callbacks: SpeechCallbacks) {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, WINDOW * 2) * 8
            )
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord failed", e)
            null
        }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            rec?.release()
            post(t) { callbacks.onError(SpeechError.FAILED, "Microphone unavailable") }
            return
        }

        val vad = try {
            Vad(
                null,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        model = models.vadModelPath,
                        threshold = 0.5f,
                        minSilenceDuration = 0.25f,
                        minSpeechDuration = 0.15f,
                        windowSize = WINDOW,
                        maxSpeechDuration = 30f
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "VAD failed to load", e)
            rec.release()
            post(t) { callbacks.onError(SpeechError.FAILED, "Voice detector failed to load") }
            return
        }

        // Timings in windows of 32 ms.
        val windowsPerSec = SAMPLE_RATE / WINDOW.toFloat()
        val noSpeechTimeout = ((if (request.yesNo) 7f else 9f) * windowsPerSec).toInt()
        val endSilence = ((if (request.yesNo) 0.9f else 2.0f) * windowsPerSec).toInt()
        val maxSpeech = ((if (request.yesNo) 6f else 45f) * windowsPerSec).toInt()
        val preRoll = (0.4f * windowsPerSec).toInt()
        val partialEvery = (3f * windowsPerSec).toInt()

        val audio = FloatArrayBuilder(SAMPLE_RATE * 10)
        val frame = ShortArray(WINDOW)
        val samples = FloatArray(WINDOW)
        var windows = 0
        var speechStart = -1
        var lastSpeech = -1
        var lastPartialAt = 0
        var silentWindows = 0
        var outcome = Outcome.NOTHING
        val partialBusy = AtomicBoolean(false)

        try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                post(t) { callbacks.onError(SpeechError.MIC_BLOCKED) }
                return
            }
            post(t) { callbacks.onListening() }

            while (turn == t) {
                var filled = 0
                while (filled < WINDOW) {
                    val n = rec.read(frame, filled, WINDOW - filled)
                    if (n < 0) throw IllegalStateException("AudioRecord.read returned $n")
                    filled += n
                }
                var sumSq = 0.0
                var allZero = true
                for (i in 0 until WINDOW) {
                    val v = frame[i]
                    if (v.toInt() != 0) allZero = false
                    val f = v / 32768f
                    samples[i] = f
                    sumSq += f * f
                }
                windows++
                audio.append(samples)

                // Android delivers pure zeros when the app may not record (background).
                if (allZero) silentWindows++
                if (windows == (0.8f * windowsPerSec).toInt() && silentWindows >= windows) {
                    outcome = Outcome.BLOCKED
                    break
                }

                if (windows % 3 == 0) {
                    val level = (sqrt(sumSq / WINDOW).toFloat() * 9f).coerceIn(0f, 1f)
                    post(t) { callbacks.onLevel(level) }
                }

                vad.acceptWaveform(samples)
                while (!vad.empty()) vad.pop() // only its speech/no-speech state is used
                if (vad.isSpeechDetected()) {
                    if (speechStart < 0) speechStart = windows
                    lastSpeech = windows
                }

                if (finishRequested) {
                    outcome = if (speechStart >= 0) Outcome.SPEECH else Outcome.NOTHING
                    break
                }
                if (speechStart < 0) {
                    if (windows >= noSpeechTimeout) break
                    continue
                }
                if (windows - lastSpeech >= endSilence || windows - speechStart >= maxSpeech) {
                    outcome = Outcome.SPEECH
                    break
                }

                // A preliminary transcription now and then while dictating.
                if (!request.yesNo && windows - lastPartialAt >= partialEvery && partialBusy.compareAndSet(false, true)) {
                    lastPartialAt = windows
                    val snapshot = audio.copyFrom(((speechStart - preRoll).coerceAtLeast(0)) * WINDOW)
                    worker.execute {
                        try {
                            if (turn == t) {
                                val text = transcribe(snapshot, language)
                                if (text.isNotBlank()) post(t) { callbacks.onPartial(text) }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Preliminary transcription failed", e)
                        } finally {
                            partialBusy.set(false)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Recording failed", e)
            outcome = Outcome.ERROR
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
            try { vad.release() } catch (_: Exception) {}
        }

        if (turn != t) return
        when (outcome) {
            Outcome.BLOCKED -> post(t) { callbacks.onError(SpeechError.MIC_BLOCKED) }
            Outcome.ERROR -> post(t) { callbacks.onError(SpeechError.FAILED, "Recording failed") }
            Outcome.NOTHING -> post(t) { callbacks.onError(SpeechError.NOT_UNDERSTOOD) }
            Outcome.SPEECH -> {
                post(t) { callbacks.onSpeechEnded() }
                val utterance = audio.copyRange(
                    ((speechStart - preRoll).coerceAtLeast(0)) * WINDOW,
                    ((lastSpeech + (0.3f * windowsPerSec).toInt()).coerceAtMost(windows)) * WINDOW
                )
                worker.execute {
                    if (turn != t) return@execute
                    val text = try {
                        transcribe(utterance, language)
                    } catch (e: Exception) {
                        Log.e(TAG, "Transcription failed", e)
                        post(t) { callbacks.onError(SpeechError.FAILED, e.message) }
                        return@execute
                    }
                    post(t) {
                        if (text.isBlank()) callbacks.onError(SpeechError.NOT_UNDERSTOOD)
                        else callbacks.onResults(listOf(text))
                    }
                }
            }
        }
    }

    /** Runs on [worker]. */
    private fun transcribe(audio: FloatArray, language: String): String {
        if (audio.isEmpty()) return ""
        val recognizer = models.obtainRecognizer(model, language)
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(normalize(audio), SAMPLE_RATE)
            recognizer.decode(stream)
            return cleanUp(recognizer.getResult(stream).text)
        } finally {
            stream.release()
        }
    }

    private enum class Outcome { NOTHING, SPEECH, BLOCKED, ERROR }

    companion object {
        private const val TAG = "LocalSpeechEngine"
        const val SAMPLE_RATE = 16_000
        /** Silero VAD's window: 32 ms. */
        private const val WINDOW = 512

        /** Model loading and decoding run one after another on this thread, shared by all cards. */
        private val worker = Executors.newSingleThreadExecutor { r ->
            Thread(r, "local-stt").apply { isDaemon = true }
        }

        /** Languages Whisper knows (ISO 639-1); anything else is left to its own detection. */
        val whisperLanguages = setOf(
            "en", "de", "fr", "es", "it", "nl", "pt", "pl", "tr", "ru", "uk", "cs", "sk", "sl", "hr", "sr",
            "bs", "bg", "ro", "hu", "el", "sv", "da", "no", "nn", "fi", "et", "lv", "lt", "is", "ga", "cy",
            "sq", "mk", "ca", "eu", "gl", "ar", "he", "fa", "ur", "hi", "bn", "ta", "te", "ml", "kn", "mr",
            "gu", "pa", "ja", "ko", "zh", "vi", "th", "id", "ms", "tl", "sw", "af", "az", "kk", "uz", "hy",
            "ka", "mn", "ne", "si", "km", "lo", "my", "yo", "so", "am", "lb", "mt", "be", "tg", "ps", "sd"
        )

        /** The 25 languages Parakeet TDT v3 recognizes (ISO 639-1); it detects which one by itself. */
        val parakeetLanguages = setOf(
            "bg", "cs", "da", "de", "el", "en", "es", "et", "fi", "fr", "hr", "hu", "it", "lt", "lv",
            "mt", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "uk"
        )

        /** "de-DE" / "de_DE" -> "de". */
        fun baseLanguage(tag: String): String = tag.substringBefore('-').substringBefore('_').lowercase()

        /**
         * The language Whisper should expect, or "" to let it detect the language.
         *
         * With one language (or none: the device's), it is fixed rather than detected, since
         * detection on a few noisy words often guesses wrong. With several, it is detected:
         * otherwise speaking the second language gets transcribed as, or translated into, the
         * first. (Not per turn: each language switch reloads the model, which takes seconds.)
         */
        fun whisperLanguage(languages: List<String>): String {
            val chosen = languages.filter { it.isNotBlank() }
                .map { baseLanguage(it) }
                .filter { it in whisperLanguages }
                .distinct()
            if (chosen.size > 1) return ""
            val primary = chosen.firstOrNull() ?: baseLanguage(java.util.Locale.getDefault().toLanguageTag())
            return if (primary in whisperLanguages) primary else ""
        }

        /**
         * Brings quiet recordings (weak headunit microphones) to a normal level. The gain is
         * capped so pure noise isn't blown up.
         */
        private fun normalize(audio: FloatArray): FloatArray {
            var peak = 0f
            for (v in audio) peak = maxOf(peak, abs(v))
            if (peak <= 0f) return audio
            val gain = (0.7f / peak).coerceIn(1f, 8f)
            if (gain == 1f) return audio
            return FloatArray(audio.size) { audio[it] * gain }
        }

        /** Phrases Whisper invents for silence or noise (learned from subtitles). */
        private val hallucinations = listOf(
            "untertitel im auftrag", "untertitelung", "amara.org", "thank you for watching", "thanks for watching",
            "subtitles by", "vielen dank für's zuschauen", "vielen dank fürs zuschauen", "sous-titres réalisés",
            "sottotitoli creati", "please subscribe"
        )

        private fun cleanUp(raw: String): String {
            // Bracketed tags such as [BLANK_AUDIO], (music), *Musik*, and stray note symbols.
            var text = raw.replace(Regex("\\[[^\\]]*]|\\([^)]*\\)|\\*[^*]*\\*|[♪♫]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val lower = text.lowercase()
            // Only when that's (nearly) all of it, so a real message mentioning it survives.
            if (hallucinations.any { lower.contains(it) && lower.length < it.length + 25 }) text = ""
            if (text.all { !it.isLetterOrDigit() }) text = ""
            return text
        }
    }
}

/** Growable float buffer for the recording. Written by the recording thread only. */
private class FloatArrayBuilder(initialCapacity: Int) {
    private var data = FloatArray(initialCapacity)
    var size = 0
        private set

    fun append(values: FloatArray) {
        if (size + values.size > data.size) data = data.copyOf(maxOf(data.size * 2, size + values.size))
        System.arraycopy(values, 0, data, size, values.size)
        size += values.size
    }

    fun copyFrom(start: Int): FloatArray = copyRange(start, size)

    fun copyRange(start: Int, end: Int): FloatArray {
        val s = start.coerceIn(0, size)
        val e = end.coerceIn(s, size)
        return data.copyOfRange(s, e)
    }
}
