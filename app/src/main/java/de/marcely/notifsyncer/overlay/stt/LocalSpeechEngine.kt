package de.marcely.notifsyncer.overlay.stt

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * On-device recognition with Whisper or Parakeet (sherpa-onnx):
 *
 * 1. The microphone is recorded raw (no gain tricks: both models were trained on real, noisy
 *    recordings and cope with it better than with processed audio).
 * 2. Silero VAD, a small neural voice detector that tells speech from road noise far better than
 *    a level threshold, rates every 32 ms; [Endpointer] decides from that when you started and
 *    stopped talking.
 * 3. The utterance (with a little audio before it) is transcribed, already during the pause that
 *    probably ends it. Long dictation is transcribed piece by piece, cut at pauses, with a
 *    preliminary text in between.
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
        // Load the model while the user speaks (takes a few seconds the first time).
        preload(models, model, request.languages)
        thread = Thread({ record(t, request, callbacks) }, "local-stt-mic").apply { start() }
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

    /** What one turn has transcribed so far. */
    private class Transcript {
        /** Finished pieces of a long dictation. Only touched on [worker]. */
        val pieces = ArrayList<String>()
        /** The last pause's transcription and the range it covers. Only touched on [worker]. */
        var guessRange: IntRange? = null
        var guess = emptyList<String>()
        /** The language the detector last settled on. Only touched on [worker]. */
        var language: String? = null
        /** Where the voice ended as of now: a guess for an earlier end is not worth working out. */
        @Volatile var speechEnd = -1
        /** A preliminary transcription is queued or running. */
        val busy = AtomicBoolean(false)
        /** How long the last transcription took, in ms. */
        @Volatile var lastDecodeMs = 0L
        @Volatile var failed: String? = null

        fun with(text: String) = (pieces + text).filter { it.isNotBlank() }.joinToString(" ")
    }

    @SuppressLint("MissingPermission") // checked by VoiceReplyController before listening
    private fun record(t: Int, request: ListenRequest, callbacks: SpeechCallbacks) {
        // Behind the recognizer for the processor, the microphone would lose audio.
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, SAMPLE_RATE * 2 * 2) // 2 s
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

        // Recording starts before the voice detector is loaded, so that nothing said meanwhile is
        // lost: it waits in the buffer.
        try {
            rec.startRecording()
        } catch (e: Exception) {
            Log.e(TAG, "startRecording failed", e)
        }
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            rec.release()
            post(t) { callbacks.onError(SpeechError.MIC_BLOCKED) }
            return
        }

        // Counted from now, as the microphone opens: what is read later was recorded from here on.
        // The microphone also hears our own start tone: blanked, so it is neither voice nor level.
        val deafWindows = request.deafWindows(SystemClock.uptimeMillis(), WINDOW_MS)

        val vad = try {
            Vad(
                null,
                VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(model = models.vadModelPath, windowSize = WINDOW),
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

        val endpointer = Endpointer(endpointerConfig(request.yesNo))
        val transcript = Transcript()
        val audio = FloatArrayBuilder(SAMPLE_RATE * 10)
        val frame = ShortArray(WINDOW)
        val samples = FloatArray(WINDOW)
        var lastPartialAt = 0
        var allZero = true
        var outcome = Outcome.NOTHING

        try {
            post(t) { callbacks.onListening() }

            while (turn == t) {
                var filled = 0
                while (filled < WINDOW) {
                    val n = rec.read(frame, filled, WINDOW - filled)
                    if (n < 0) throw IllegalStateException("AudioRecord.read returned $n")
                    filled += n
                }
                val deaf = endpointer.windows < deafWindows
                var sumSq = 0.0
                for (i in 0 until WINDOW) {
                    val v = frame[i]
                    if (v.toInt() != 0) allZero = false
                    val f = if (deaf) 0f else v / 32768f
                    samples[i] = f
                    sumSq += f * f
                }
                audio.append(samples)

                val event = endpointer.feed(if (deaf) 0f else vad.compute(samples))
                val windows = endpointer.windows
                transcript.speechEnd = endpointer.speechEnd

                // Android delivers pure zeros when the app may not record (background).
                if (allZero && windows == BLOCKED_AFTER) {
                    outcome = Outcome.BLOCKED
                    break
                }
                if (windows % 3 == 0) {
                    val level = (sqrt(sumSq / WINDOW).toFloat() * 9f).coerceIn(0f, 1f)
                    post(t) { callbacks.onLevel(level) }
                }

                when (event) {
                    Endpointer.Event.NoSpeech -> break
                    Endpointer.Event.SpeechEnded -> {
                        outcome = Outcome.SPEECH
                        break
                    }
                    is Endpointer.Event.Segment -> {
                        val piece = audio.windows(event.from, event.to)
                        lastPartialAt = windows
                        worker.execute {
                            if (turn != t) return@execute
                            try {
                                val text = transcribe(piece, request, transcript).first()
                                transcript.pieces += text
                                val soFar = transcript.with("")
                                if (!request.yesNo && soFar.isNotBlank()) post(t) { callbacks.onPartial(soFar) }
                            } catch (e: Exception) {
                                Log.e(TAG, "Transcription failed", e)
                                transcript.failed = e.message
                            }
                        }
                    }
                    is Endpointer.Event.Speculate -> {
                        val range = event.from until event.to
                        val piece = audio.windows(event.from, event.to)
                        val end = endpointer.speechEnd
                        worker.execute {
                            // Speaking went on meanwhile: this won't be the final piece.
                            if (turn != t || transcript.speechEnd != end) return@execute
                            try {
                                val text = transcribe(piece, request, transcript)
                                transcript.guess = text
                                transcript.guessRange = range
                                val soFar = transcript.with(text.first())
                                if (!request.yesNo && soFar.isNotBlank()) post(t) { callbacks.onPartial(soFar) }
                            } catch (e: Exception) {
                                Log.w(TAG, "Early transcription failed", e)
                            }
                        }
                    }
                    Endpointer.Event.None -> {
                        // A preliminary text now and then while talking on without a pause. The
                        // slower the device, the rarer: a running one delays the final result.
                        val every = maxOf(PARTIAL_EVERY, (transcript.lastDecodeMs * 3 / WINDOW_MS).toInt())
                        val tail = endpointer.tail()
                        if (!request.yesNo && tail != null && endpointer.confirmed && endpointer.speaking &&
                            windows - lastPartialAt >= every && transcript.busy.compareAndSet(false, true)
                        ) {
                            lastPartialAt = windows
                            val piece = audio.windows(tail.first, tail.last + 1)
                            worker.execute {
                                try {
                                    if (turn == t) {
                                        val soFar = transcript.with(transcribe(piece, request, transcript, preview = true).first())
                                        if (soFar.isNotBlank()) post(t) { callbacks.onPartial(soFar) }
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Preliminary transcription failed", e)
                                } finally {
                                    transcript.busy.set(false)
                                }
                            }
                        }
                    }
                }
                // "Done". After the event above, so that a piece just cut off is not lost.
                if (finishRequested) {
                    outcome = if (endpointer.speechStart >= 0) Outcome.SPEECH else Outcome.NOTHING
                    break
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
                val range = endpointer.tail()
                val tail = range?.let { audio.windows(it.first, it.last + 1) }
                val endedAt = SystemClock.uptimeMillis()
                worker.execute {
                    if (turn != t) return@execute
                    val texts = try {
                        val last = when {
                            tail == null -> listOf("")
                            // Already worked out during the pause that ended it.
                            transcript.guessRange == range -> transcript.guess
                            else -> transcribe(tail, request, transcript)
                        }
                        last.map { transcript.with(it) }.filter { it.isNotBlank() }
                    } catch (e: Exception) {
                        Log.e(TAG, "Transcription failed", e)
                        post(t) { callbacks.onError(SpeechError.FAILED, e.message) }
                        return@execute
                    }
                    Log.i(TAG, "Result ${SystemClock.uptimeMillis() - endedAt} ms after the end of speech")
                    val failure = transcript.failed
                    post(t) {
                        when {
                            // A piece is missing: better said than sent with a hole in it.
                            failure != null -> callbacks.onError(SpeechError.FAILED, failure)
                            texts.isEmpty() -> callbacks.onError(SpeechError.NOT_UNDERSTOOD)
                            else -> callbacks.onResults(texts)
                        }
                    }
                }
            }
        }
    }

    /**
     * Runs on [worker]. The text, and for a yes/no question that it doesn't answer, what other
     * chosen languages make of the same audio. [preview]: a preliminary text, done cheaply.
     */
    private fun transcribe(audio: FloatArray, request: ListenRequest, transcript: Transcript, preview: Boolean = false): List<String> {
        if (audio.isEmpty()) return listOf("")
        val started = SystemClock.uptimeMillis()
        val prepared = SpeechText.prepareAudio(audio, PADDING)
        val chosen = chosenLanguages(request.languages)
        val configured = whisperLanguage(request.languages)
        val whisper = model != SpeechModel.PARAKEET_V3
        val several = whisper && configured.isEmpty() && chosen.size > 1
        val tooShort = audio.size < SHORT_SAMPLES
        val expected = chosen.ifEmpty { listOf(baseLanguage(java.util.Locale.getDefault().toLanguageTag())) }

        fun decode(options: Map<String, String>): Pair<String, String> {
            val result = models.decode(model, configured, prepared, SAMPLE_RATE, options)
            val text = SpeechText.cleanUp(result.text)
            return (if (SpeechText.isForeignScript(text, expected)) "" else text) to result.language
        }

        val texts = if (several && request.detectLanguage) {
            val remembered = request.memory?.lastHeard?.takeIf { it in chosen } ?: chosen.first()
            // What lies around the voice (lead-in and the pause after it) tells nothing.
            val voiceMs = (audio.size / (SAMPLE_RATE / 1000) - AROUND_VOICE_MS).coerceAtLeast(0)
            val odds = if (preview || voiceMs < LanguageRules.TRUST_MS) null else LanguageId.identify(models, audio, chosen)
            val language = when {
                preview -> transcript.language ?: remembered
                odds != null -> LanguageRules.choose(odds, remembered, voiceMs)
                voiceMs < LanguageRules.TRUST_MS -> remembered
                else -> null // the detector failed: Whisper's own choice
            }
            val first = decode(
                if (language != null) mapOf("language" to language)
                else mapOf("language_candidates" to chosen.joinToString(","))
            )
            val used = language ?: first.second
            if (!preview) {
                transcript.language = used
                if (odds != null && used in chosen) request.memory?.lastHeard = used
            }
            val all = mutableListOf(first.first)
            if (request.yesNo && !request.isAnswer(first.first)) {
                for (other in chosen.filter { it != used }.take(MAX_OTHER_LANGUAGES)) {
                    val text = decode(mapOf("language" to other)).first
                    all += text
                    if (request.isAnswer(text)) {
                        request.memory?.lastHeard = other
                        break
                    }
                }
            }
            all.filter { it.isNotBlank() }.ifEmpty { listOf("") }
        } else {
            // With several languages, Whisper detects which one, choosing only among them. On a
            // word or two detection is guesswork, so there the language heard last is expected.
            val options = when {
                !several -> emptyMap()
                tooShort -> mapOf("language" to (lastHeard?.takeIf { it in chosen } ?: chosen.first()))
                else -> mapOf("language_candidates" to chosen.joinToString(","))
            }
            val (text, language) = decode(options)
            if (several && !tooShort && language in chosen) lastHeard = language
            listOf(text)
        }
        transcript.lastDecodeMs = SystemClock.uptimeMillis() - started
        return texts
    }

    private enum class Outcome { NOTHING, SPEECH, BLOCKED, ERROR }

    companion object {
        private const val TAG = "LocalSpeechEngine"
        const val SAMPLE_RATE = 16_000
        /** Silero VAD's window: 32 ms. */
        private const val WINDOW = 512
        private const val WINDOW_MS = WINDOW * 1000 / SAMPLE_RATE
        private const val BLOCKED_AFTER = 800 / WINDOW_MS
        private const val PARTIAL_EVERY = 3000 / WINDOW_MS
        /** Silence put before and after the audio given to a model: 0.3 s. */
        private const val PADDING = SAMPLE_RATE * 3 / 10
        /** Less audio than this (1.6 s, of which some is lead-in) is too little to tell the language. */
        private const val SHORT_SAMPLES = SAMPLE_RATE * 16 / 10

        /** Lead-in and trailing audio of an utterance, which is not voice. */
        private const val AROUND_VOICE_MS = 700
        private const val MAX_OTHER_LANGUAGES = 2

        private fun windows(ms: Int) = ms / WINDOW_MS

        private fun endpointerConfig(yesNo: Boolean) = Endpointer.Config(
            noSpeechTimeout = windows(if (yesNo) 7_000 else 9_000),
            // Dictating, people stop to think; an answer is one or two words.
            endSilence = windows(if (yesNo) 750 else 1_800),
            speculateAfter = windows(if (yesNo) 300 else 500),
            maxSpeech = windows(if (yesNo) 6_000 else 90_000),
            preRoll = windows(400),
            tailPad = windows(300),
            segmentAfter = if (yesNo) Int.MAX_VALUE else windows(12_000),
            segmentMax = windows(27_000)
        )

        /** Model loading and decoding run one after another on this thread, shared by all cards. */
        private val worker = Executors.newSingleThreadExecutor { r ->
            Thread(r, "local-stt").apply { isDaemon = true }
        }

        /** The chosen language Whisper last detected. */
        @Volatile private var lastHeard: String? = null

        /** Loads the model ahead, e.g. while a question is still being read out. */
        fun preload(models: SpeechModelManager, model: SpeechModel, languages: List<String>) {
            val language = whisperLanguage(languages)
            worker.execute { runCatching { models.obtainRecognizer(model, language) }.onFailure { Log.e(TAG, "Model load failed", it) } }
        }

        /** Languages Whisper knows (ISO 639-1); anything else is left to its own detection. */
        val whisperLanguages = setOf(
            "en", "de", "fr", "es", "it", "nl", "pt", "pl", "tr", "ru", "uk", "cs", "sk", "sl", "hr", "sr",
            "bs", "bg", "ro", "hu", "el", "sv", "da", "no", "nn", "fi", "et", "lv", "lt", "is", "cy",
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

        private fun chosenLanguages(languages: List<String>): List<String> =
            languages.filter { it.isNotBlank() }.map { baseLanguage(it) }.filter { it in whisperLanguages }.distinct()

        /**
         * The language Whisper should expect, or "" to let it detect the language.
         *
         * With one language (or none: the device's), it is fixed rather than detected, since
         * detection on a few noisy words often guesses wrong. With several, it is detected:
         * otherwise speaking the second language gets transcribed as, or translated into, the
         * first.
         */
        fun whisperLanguage(languages: List<String>): String {
            val chosen = chosenLanguages(languages)
            if (chosen.size > 1) return ""
            val primary = chosen.firstOrNull() ?: baseLanguage(java.util.Locale.getDefault().toLanguageTag())
            return if (primary in whisperLanguages) primary else ""
        }
    }
}

/** Growable float buffer for the recording. Written by the recording thread only. */
private class FloatArrayBuilder(initialCapacity: Int) {
    private var data = FloatArray(initialCapacity)
    private var size = 0

    fun append(values: FloatArray) {
        if (size + values.size > data.size) data = data.copyOf(maxOf(data.size * 2, size + values.size))
        System.arraycopy(values, 0, data, size, values.size)
        size += values.size
    }

    /** A copy of the windows [from] until [to]. */
    fun windows(from: Int, to: Int): FloatArray {
        val s = (from * 512).coerceIn(0, size)
        val e = (to * 512).coerceIn(s, size)
        return data.copyOfRange(s, e)
    }
}
