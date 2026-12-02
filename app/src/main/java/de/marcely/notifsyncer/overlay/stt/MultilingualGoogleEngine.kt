package de.marcely.notifsyncer.overlay.stt

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Google's recognizer with several languages (experimental, Android 13 and newer). It can't listen
 * for several at once, so the microphone is ours: Google listens live in the language most likely
 * spoken (the one heard last), so that text shows at once, while [LanguageId] tells from the voice
 * which language it really is. Is it another, Google starts over in that one: it is given what was
 * said so far, faster than it was spoken so that it catches up, and listens on live.
 *
 * Where our own microphone can't be had, [GoogleSpeechEngine] does the listening as usual.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class MultilingualGoogleEngine(
    private val context: Context,
    private val models: SpeechModelManager
) : SpeechEngine {
    private var run: Run? = null
    private var fallback: GoogleSpeechEngine? = null

    override fun start(request: ListenRequest, callbacks: SpeechCallbacks) {
        stop()
        val created = Run(request, callbacks)
        run = created
        if (!created.begin()) useFallback(created)
    }

    override fun finishNow() {
        fallback?.finishNow() ?: run?.stopLive()
    }

    override fun stop() {
        run?.close()
        run = null
        fallback?.stop()
        fallback = null
    }

    private fun useFallback(failed: Run) {
        if (run !== failed) return
        Log.w(TAG, "No microphone of our own: Google listens in one language")
        failed.close()
        run = null
        fallback = GoogleSpeechEngine(context).also { it.start(failed.request, failed.callbacks) }
    }

    /** Google's end of the audio: how much it was given, and the stream. */
    private class Feed(val out: OutputStream, from: Int) {
        @Volatile var sent = from
        @Volatile var closed = false
    }

    /** One listening. Everything not marked otherwise is used on the main thread. */
    private inner class Run(val request: ListenRequest, val callbacks: SpeechCallbacks) {
        private val ui = Handler(Looper.getMainLooper())
        /** One tag per language, in the settings' order. */
        private val tags = request.languages.filter { it.isNotBlank() }.map { it.replace('_', '-') }
            .distinctBy { base(it) }
        private val codes = tags.map { base(it) }

        @Volatile private var dead = false
        @Volatile private var capturing = false
        @Volatile private var captureEnded = false
        /** Everything recorded, 16-bit PCM; only the capture thread writes, up to [size]. */
        private val audio = ByteArray((maxSpeechMs() + SPARE_MS) * BYTES_PER_MS + LEAD_PAD_BYTES)
        // Starts with some silence: a word that begins at the very first sample loses its onset.
        @Volatile private var size = LEAD_PAD_BYTES
        @Volatile private var voiceStart = -1
        @Volatile private var voiceEnd = -1
        @Volatile private var lastVoiceAt = 0L
        /** Pauses in the recording, [start, end) in bytes. */
        private val gaps = ArrayList<IntArray>()
        @Volatile private var openGapStart = -1

        @Volatile private var feed: Feed? = null
        private val feedLock = Object()
        private var readEnd: ParcelFileDescriptor? = null
        private var recognizer: SpeechRecognizer? = null
        /** Changes with every recognizer started, so that a replaced one is not listened to. */
        private var session = 0
        private var listeningIn = ""
        private var offline = false
        private var offlineDropped = false
        private var errorRetries = 0
        private var languageSwapped = false

        private val segments = ArrayList<String>()
        private var partialText = ""
        /** What earlier recognizers of this listening understood; Google stops at pauses. */
        private val parts = ArrayList<String>()
        private val partConfidences = ArrayList<Float>()
        private var continuations = 0
        private var alternatives: List<String> = emptyList()
        private var alternativeResults = 0

        private var identified = false
        private var identifying = false
        private var identifiedUpTo = 0
        private var finalWanted = false
        private var earlyRuns = 0
        private var earlyDecided = false
        private var earlyOdds: Map<String, Float>? = null
        private var finalOdds: Map<String, Float>? = null

        private var pending: String? = null
        private var pendingError: Int? = null
        private var switchedAtEnd = false
        private var firstText: String? = null
        private var firstLanguage = ""
        private var firstConfidence = -1f
        private var firstAlternatives: List<String> = emptyList()

        private val textEnd: Runnable = object : Runnable {
            override fun run() {
                // Google's text can lag behind the voice: while somebody speaks, that is not the end.
                if (lastVoiceAt > 0 && SystemClock.uptimeMillis() - lastVoiceAt < VOICE_RECENT_MS) {
                    ui.postDelayed(this, VOICE_RECENT_MS)
                } else {
                    stopLive()
                }
            }
        }
        /** Google is not waited for forever. */
        private val giveUp = Runnable { ended(null, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, last = true) }
        /** Neither is the detector. */
        private val detectorGiveUp = Runnable {
            identified = true
            settle()
        }

        private fun maxSpeechMs() = if (request.yesNo) 6_000 else 60_000

        /** Windows at the start that hold our own start tone. */
        private var deafWindows = 0

        @SuppressLint("MissingPermission") // checked by VoiceReplyController before listening
        fun begin(): Boolean {
            if (tags.size < 2) return false
            val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuffer, RATE * 2 * 2)
                )
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord failed", e)
                return false
            }
            try {
                if (record.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("not initialized")
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("not recording")
            } catch (e: Exception) {
                Log.w(TAG, "Microphone unavailable", e)
                record.release()
                return false
            }
            deafWindows = request.deafWindows(SystemClock.uptimeMillis(), WINDOW * 1000 / RATE)
            LanguageId.warm(context, models)
            val remembered = request.memory?.lastHeard
            val first = tags.firstOrNull { base(it) == remembered } ?: tags.first()
            capturing = true
            if (!listenIn(first)) {
                capturing = false
                record.release()
                return false
            }
            Thread({ capture(record) }, "multi-stt-mic").start()
            Thread({ feedRecognizer() }, "multi-stt-feed").start()
            ui.post { if (!dead) callbacks.onListening() }
            return true
        }

        fun close() {
            if (dead) return
            dead = true
            capturing = false
            ui.removeCallbacksAndMessages(null)
            dropRecognizer()
            synchronized(feedLock) { feedLock.notifyAll() }
        }

        private fun dropRecognizer() {
            session++
            readEnd?.let(::closeQuietly)
            readEnd = null
            feed?.let { closeQuietly(it.out) }
            feed = null
            recognizer?.let {
                it.setRecognitionListener(null)
                try { it.destroy() } catch (_: Exception) {}
            }
            recognizer = null
        }

        // ---- Microphone (its own thread) -------------------------------------------------------

        private fun capture(record: AudioRecord) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var vad: Vad? = null
            try {
                val detector = Vad(
                    null,
                    VadModelConfig(
                        sileroVadModelConfig = SileroVadModelConfig(model = models.vadModelPath, windowSize = WINDOW),
                        sampleRate = RATE, numThreads = 1
                    )
                )
                vad = detector
                val endpointer = Endpointer(
                    Endpointer.Config(
                        noSpeechTimeout = windows(if (request.yesNo) 7_000 else 9_000),
                        endSilence = windows(if (request.yesNo) 750 else 1_800),
                        speculateAfter = windows(300), maxSpeech = windows(maxSpeechMs()),
                        preRoll = 0, tailPad = 0,
                        segmentAfter = Int.MAX_VALUE, segmentMax = Int.MAX_VALUE
                    )
                )
                val frame = ShortArray(WINDOW)
                val samples = FloatArray(WINDOW)
                var gapStart = -1
                var allZero = true
                while (capturing && !dead) {
                    var filled = 0
                    while (filled < WINDOW) {
                        val n = record.read(frame, filled, WINDOW - filled)
                        if (n < 0) throw IllegalStateException("AudioRecord.read returned $n")
                        filled += n
                    }
                    val at = size
                    if (at + WINDOW * 2 > audio.size) break
                    val deaf = endpointer.windows < deafWindows
                    var sumSq = 0.0
                    for (i in 0 until WINDOW) {
                        if (frame[i].toInt() != 0) allZero = false
                        val v = if (deaf) 0 else frame[i].toInt()
                        audio[at + 2 * i] = v.toByte()
                        audio[at + 2 * i + 1] = (v shr 8).toByte()
                        samples[i] = v / 32768f
                        sumSq += samples[i] * samples[i]
                    }
                    size = at + WINDOW * 2
                    synchronized(feedLock) { feedLock.notifyAll() }

                    val event = endpointer.feed(if (deaf) 0f else detector.compute(samples))
                    // Android delivers pure zeros when the app may not record (background).
                    if (allZero && endpointer.windows == windows(800)) {
                        ui.post { useFallback(this) }
                        break
                    }
                    voiceStart = if (endpointer.speechStart < 0) -1 else LEAD_PAD_BYTES + endpointer.speechStart * WINDOW * 2
                    voiceEnd = if (endpointer.speechEnd < 0) -1 else LEAD_PAD_BYTES + endpointer.speechEnd * WINDOW * 2
                    if (endpointer.speaking) {
                        lastVoiceAt = SystemClock.uptimeMillis()
                        if (gapStart >= 0) {
                            if (at - gapStart >= MIN_GAP_BYTES) synchronized(gaps) { gaps += intArrayOf(gapStart, at) }
                            gapStart = -1
                            openGapStart = -1
                        }
                    } else if (endpointer.speechStart >= 0 && gapStart < 0) {
                        gapStart = at
                        openGapStart = at
                    }
                    if (endpointer.windows % 3 == 0) {
                        val level = (sqrt(sumSq / WINDOW).toFloat() * 9f).coerceIn(0f, 1f)
                        ui.post { if (!dead && capturing) callbacks.onLevel(level) }
                    }
                    // Enough of the voice to have a first look at the language.
                    val start = voiceStart
                    if (endpointer.confirmed && endpointer.speaking && start >= 0 && size - start >= LID_AFTER_BYTES &&
                        endpointer.windows % 8 == 0
                    ) {
                        ui.post { if (!dead && capturing) identify(final = false) }
                    }
                    if (event == Endpointer.Event.SpeechEnded || event == Endpointer.Event.NoSpeech) break
                }
                ui.post { if (!dead) stopLive() }
            } catch (e: Exception) {
                Log.e(TAG, "Recording failed", e)
                ui.post { useFallback(this) }
            } finally {
                try { record.stop() } catch (_: Exception) {}
                record.release()
                try { vad?.release() } catch (_: Exception) {}
                captureEnded = true
                synchronized(feedLock) { feedLock.notifyAll() }
            }
        }

        /**
         * Gives Google what it hasn't had yet: as it comes when live, and four times faster than
         * spoken when catching up (all at once overflows its buffer). Its own thread.
         */
        private fun feedRecognizer() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            while (!dead) {
                val f = feed
                var behind = false
                if (f != null && !f.closed) {
                    val ended = captureEnded
                    val available = size - f.sent
                    try {
                        if (available > 0) {
                            val n = min(available, FEED_STEP_BYTES)
                            f.out.write(audio, f.sent, n)
                            f.sent += n
                            behind = available > n
                        } else if (ended) {
                            // Silence after the last sample too, or the end of the last word is cut off.
                            f.closed = true
                            f.out.write(TRAIL_SILENCE)
                            closeQuietly(f.out)
                        }
                    } catch (_: IOException) {
                        f.closed = true
                    }
                }
                try {
                    if (behind) Thread.sleep(FEED_EVERY_MS)
                    else synchronized(feedLock) { feedLock.wait(FEED_IDLE_MS) }
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        /** Speech is over: the microphone goes; Google gets the end of the audio once it has it all. */
        fun stopLive() {
            if (dead || !capturing) return
            capturing = false
            ui.removeCallbacks(textEnd)
            synchronized(feedLock) { feedLock.notifyAll() }
            if (voiceStart < 0 && understood().isBlank()) {
                fail(SpeechError.NOT_UNDERSTOOD)
                return
            }
            callbacks.onSpeechEnded()
            identify(final = true)
            waitAtMost()
        }

        private fun waitAtMost() {
            ui.removeCallbacks(giveUp)
            // Plus the time Google still needs to be given what it has missed.
            val catchUp = max(0, size - (feed?.sent ?: 0)) / BYTES_PER_MS / 4L
            ui.postDelayed(giveUp, PASS_TIMEOUT_MS + catchUp)
        }

        // ---- Recognizer ------------------------------------------------------------------------

        /**
         * Google (again) in [language], given what was said from byte [from] on and then the rest
         * live. [keep]: what was understood before stays (it goes on after a pause); otherwise it
         * is dropped (another language starts over).
         */
        private fun listenIn(language: String, retry: Boolean = true, from: Int = 0, keep: Boolean = false): Boolean {
            dropRecognizer()
            val mine = session
            if (!keep) {
                parts.clear()
                partConfidences.clear()
                alternatives = emptyList()
                alternativeResults = 0
            }
            segments.clear()
            partialText = ""
            pending = null
            listeningIn = language
            val startedAt = SystemClock.uptimeMillis()
            val speech: SpeechRecognizer
            val ends: Array<ParcelFileDescriptor>
            try {
                // The phone's default recognizer: the one known to take audio handed to it.
                speech = SpeechRecognizer.createSpeechRecognizer(context)
                ends = ParcelFileDescriptor.createPipe()
            } catch (e: Exception) {
                Log.w(TAG, "Recognizer could not be set up", e)
                return false
            }
            val read = ends[0]
            val write = ends[1]
            speech.setRecognitionListener(object : RecognitionListener {
                private fun current() = !dead && mine == session
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                // A pause Google hears is not the end; that is ours to tell.
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {
                    if (!current()) return
                    partialText = best(partialResults)?.first.orEmpty()
                    shown()
                }
                override fun onSegmentResults(segmentResults: Bundle) {
                    if (!current()) return
                    best(segmentResults)?.let {
                        segments += it.first
                        noteAlternatives(segmentResults)
                    }
                    partialText = ""
                    shown()
                }
                override fun onEndOfSegmentedSession() {
                    if (current()) ended(null)
                }
                override fun onResults(results: Bundle?) {
                    if (current()) ended(results)
                }
                override fun onError(error: Int) {
                    if (!current()) return
                    Log.d(TAG, "Recognizer error $error in $language")
                    fun again(delay: Long, action: () -> Boolean) {
                        ui.postDelayed({ if (current() && !action()) ended(null, error, last = true) }, delay)
                    }
                    // Right after a change of language, the cancelling of the one before is
                    // reported as this one's error: once more, a moment later.
                    val atStart = SystemClock.uptimeMillis() - startedAt < RESTART_WITHIN_MS &&
                        segments.isEmpty() && partialText.isBlank()
                    if (retry && atStart) {
                        again(RESTART_AFTER_MS) { listenIn(language, retry = false, from = from, keep = true) }
                        return
                    }
                    // Busy, or the network gone for a moment: what was understood is kept.
                    val network = error in NETWORK_ERRORS
                    if ((network || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) && errorRetries < MAX_ERROR_RETRIES) {
                        errorRetries++
                        if (network) offline = true
                        keepPart(join(segments + partialText), -1f)
                        segments.clear()
                        partialText = ""
                        val resume = max(0, (feed?.sent ?: from) - REWIND_BYTES)
                        again(ERROR_RETRY_MS) { listenIn(language, retry = false, from = resume, keep = true) }
                        return
                    }
                    val missing = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                    // The phone's own model lacks the language: online again, once.
                    if (missing && offline && !offlineDropped) {
                        offlineDropped = true
                        offline = false
                        again(0) { listenIn(language, retry = false, from = from, keep = true) }
                        return
                    }
                    if (missing && !languageSwapped) {
                        languageSwapped = true
                        val other = tags.first { it != language }
                        again(0) { listenIn(other) }
                        return
                    }
                    ended(null, error)
                }
            })
            try {
                val intent = GoogleSpeechEngine.recognizerIntent(request, language, offline, partial = true)
                    // No silence lengths here: with them Google listens in a continuous mode that
                    // ends with an empty result.
                    .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                    // With audio handed over, results come in segments, until the audio ends.
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                speech.startListening(intent)
            } catch (e: Exception) {
                Log.w(TAG, "startListening failed", e)
                try { speech.destroy() } catch (_: Exception) {}
                closeQuietly(read)
                closeQuietly(write)
                return false
            }
            recognizer = speech
            readEnd = read
            // Google has its own end of the pipe by then; ours must go, or writing doesn't fail
            // once Google has closed its own.
            ui.postDelayed({
                if (readEnd === read) {
                    closeQuietly(read)
                    readEnd = null
                }
            }, HAND_OVER_MS)
            feed = Feed(ParcelFileDescriptor.AutoCloseOutputStream(write), from)
            synchronized(feedLock) { feedLock.notifyAll() }
            Log.d(TAG, "Listening in $language from ${from / BYTES_PER_MS} ms")
            return true
        }

        private fun shown() {
            val text = understood()
            if (text.isBlank()) return
            if (!request.yesNo) callbacks.onPartial(text)
            if (capturing) {
                ui.removeCallbacks(textEnd)
                ui.postDelayed(textEnd, if (request.yesNo) 1_300L else 2_200L)
            }
        }

        private fun understood() = join(parts + segments + partialText)

        private fun join(pieces: List<String>) = joinPieces(pieces, base(listeningIn) in SPACELESS)

        private fun keepPart(text: String, confidence: Float) {
            if (text.isBlank()) return
            parts += text
            partConfidences += confidence
        }

        /** The other guesses are kept while there is only one result. */
        private fun noteAlternatives(bundle: Bundle?) {
            val list = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: return
            alternatives = if (alternativeResults == 0) list else emptyList()
            alternativeResults++
        }

        /**
         * Google is done with the audio it was given: at a pause in it, or at its end. At a pause,
         * with more said or to come, it goes on from there; at the end, all of it is the result.
         */
        private fun ended(results: Bundle?, error: Int? = null, last: Boolean = false) {
            if (dead) return
            val final = best(results)
            val text = final?.first ?: join(segments + partialText)
            if (final != null) noteAlternatives(results)
            val confidence = final?.second ?: -1f
            val pause = error == null || error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            val from = feed?.sent ?: size
            segments.clear()
            partialText = ""
            if (!last && pause && (capturing || from < size) && continuations < MAX_CONTINUATIONS) {
                continuations++
                keepPart(text, confidence)
                // What was given but not yet read goes with the recognizer: from a little before.
                val resume = resumePoint(from) ?: max(0, from - REWIND_BYTES)
                if (listenIn(listeningIn, from = resume, keep = true)) {
                    if (!capturing) waitAtMost()
                    return
                }
            } else {
                keepPart(text, confidence)
            }
            // Nothing left to hear from this recognizer.
            dropRecognizer()
            pending = join(parts)
            pendingError = error
            if (capturing) stopLive()
            settle()
        }

        /** The latest pause before [from], where nothing is cut in two nor heard twice. */
        private fun resumePoint(from: Int): Int? {
            val open = openGapStart
            if (open in 0..from && size - open >= MIN_GAP_BYTES) return open
            synchronized(gaps) {
                val gap = gaps.lastOrNull { it[0] <= from } ?: return null
                return max(gap[0], gap[1] - VOICE_PAD_BYTES / 2) and 1.inv()
            }
        }

        // ---- Language --------------------------------------------------------------------------

        private fun voiceMs() = if (voiceStart >= 0 && voiceEnd > voiceStart) (voiceEnd - voiceStart) / BYTES_PER_MS else 0

        /**
         * The detector on what was said. Early, while speaking: Google starts over only if it is
         * very sure. [final]ly, on all of it: its odds are weighed against Google's certainty.
         */
        private fun identify(final: Boolean) {
            if (identified) {
                if (final) settle()
                return
            }
            if (final) {
                ui.removeCallbacks(detectorGiveUp)
                ui.postDelayed(detectorGiveUp, DETECTOR_TIMEOUT_MS)
            }
            if (identifying) {
                if (final) finalWanted = true
                return
            }
            if (!final) {
                // Once, and once more with more of the voice if that settled nothing.
                if (earlyDecided || earlyRuns >= 2) return
                if (earlyRuns == 1 && size - voiceStart < LID_SECOND_BYTES) return
            }
            val start = voiceStart
            val to = (if (final && voiceEnd >= 0) min(size, voiceEnd + VOICE_PAD_BYTES) else size) and 1.inv()
            val nothingNew = final && identifiedUpTo > 0 && to - identifiedUpTo < LID_AGAIN_BYTES
            if (start < 0 || to - start < LID_MIN_BYTES || nothingNew) {
                if (final) {
                    if (nothingNew) finalOdds = earlyOdds
                    identified = true
                    settle()
                }
                return
            }
            identifying = true
            val samples = samples(max(0, start - VOICE_PAD_BYTES), to)
            val heardMs = (to - start) / BYTES_PER_MS
            LanguageId.identifyAsync(models, samples, codes) { odds ->
                ui.post {
                    if (dead || identified) return@post
                    identifying = false
                    identifiedUpTo = to
                    if (final) {
                        finalOdds = odds
                    } else {
                        earlyRuns++
                        earlyOdds = odds
                        earlyDecided = odds?.values?.any { it >= LanguageRules.needed(LanguageRules.EARLY_SWITCH, heardMs) } == true
                        val atLeast = if (understood().isBlank()) LanguageRules.EARLY_SWITCH else LanguageRules.EARLY_SWITCH_HARD
                        val bar = LanguageRules.needed(atLeast, heardMs)
                        val sure = odds?.filter { it.key != base(listeningIn) && it.value >= bar }?.maxByOrNull { it.value }?.key
                        val tag = tags.firstOrNull { base(it) == sure }
                        if (tag != null && capturing) {
                            val before = listeningIn
                            if (!request.yesNo) callbacks.onPartial("")
                            if (!listenIn(tag) && !listenIn(before)) {
                                fail(SpeechError.FAILED)
                                return@post
                            }
                        }
                    }
                    when {
                        finalWanted -> {
                            finalWanted = false
                            identify(final = true)
                        }
                        final -> {
                            identified = true
                            settle()
                        }
                        !capturing -> identify(final = true)
                    }
                }
            }
        }

        private fun samples(from: Int, to: Int): FloatArray = FloatArray((to - from) / 2) {
            val at = from + 2 * it
            ((audio[at].toInt() and 0xFF) or (audio[at + 1].toInt() shl 8)).toShort() / 32768f
        }

        /** How sure Google is of what it understood, weighed by length; -1 if it didn't say. */
        private fun confidence(): Float {
            var sum = 0.0
            var weight = 0.0
            for (i in partConfidences.indices) {
                if (partConfidences[i] < 0f) continue
                val w = parts.getOrNull(i)?.length?.coerceAtLeast(1)?.toDouble() ?: 1.0
                sum += partConfidences[i] * w
                weight += w
            }
            return if (weight > 0) (sum / weight).toFloat() else -1f
        }

        private fun answers(texts: List<String>) = request.yesNo && texts.any { it.isNotBlank() && request.isAnswer(it) }

        /**
         * The result is taken once Google gave it and the detector had its say. Should the
         * detector be fairly sure of another language and Google unsure of its text (or have none,
         * or none that answers a yes/no question), Google hears it all once more in that one.
         */
        private fun settle() {
            if (dead || capturing || !identified) return
            var text = pending ?: return
            var language = listeningIn
            val confidence = confidence()
            val voice = voiceMs()
            val now = base(listeningIn)
            val answered = answers(listOf(text) + alternatives)
            if (!switchedAtEnd && !answered && voiceStart >= 0) {
                // On under a second of voice the detector may not overrule Google's text.
                val trusted = voice >= LanguageRules.TRUST_MS || text.isBlank()
                val pick = finalOdds?.takeIf { trusted }
                    ?.filter { it.key != now && it.value >= LanguageRules.needed(LanguageRules.FINAL_SWITCH, voice) }
                    ?.maxByOrNull { it.value }
                val unsure = text.isBlank() || request.yesNo || (pick != null && (
                    confidence in 0f..GOOGLE_UNSURE ||
                        (confidence < 0f && pick.value >= LanguageRules.needed(LanguageRules.FINAL_SWITCH_UNKNOWN, voice))
                    ))
                if (unsure) {
                    val likeliest = pick?.key ?: finalOdds?.filter { it.key != now }?.maxByOrNull { it.value }?.key
                    val other = tags.firstOrNull { base(it) == likeliest } ?: tags.first { base(it) != now }
                    switchedAtEnd = true
                    firstText = text
                    firstLanguage = listeningIn
                    firstConfidence = confidence
                    firstAlternatives = alternatives
                    if (!request.yesNo) callbacks.onPartial("")
                    if (listenIn(other)) {
                        waitAtMost()
                        return
                    }
                    listeningIn = firstLanguage
                    switchedAtEnd = false
                    text = firstText.orEmpty()
                    firstText = null
                }
            }
            var guesses = alternatives
            val first = firstText
            if (first != null) {
                if (request.yesNo) {
                    // Both readings count; a "yes" in one that is a "no" in the other won't send.
                    if (!answered) language = firstLanguage
                    guesses = guesses + first + firstAlternatives
                } else if (text.isBlank() || (confidence >= 0f && firstConfidence > confidence)) {
                    text = first
                    language = firstLanguage
                    guesses = firstAlternatives
                }
            }
            val all = (listOf(text) + guesses).map { it.trim() }.filter { it.isNotBlank() }.distinct()
            if (all.isEmpty()) {
                val error = pendingError
                val unheard = error == null || error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                fail(
                    when {
                        unheard -> SpeechError.NOT_UNDERSTOOD
                        error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechError.MIC_BLOCKED
                        error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                            error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SpeechError.LANGUAGE_UNAVAILABLE
                        else -> SpeechError.FAILED
                    }
                )
                return
            }
            if (voice >= LanguageRules.TRUST_MS || answers(all)) request.memory?.lastHeard = base(language)
            close()
            callbacks.onResults(all)
        }

        private fun fail(error: SpeechError) {
            close()
            callbacks.onError(error)
        }
    }

    companion object {
        private const val TAG = "MultilingualStt"
        private const val RATE = 16_000
        private const val BYTES_PER_MS = RATE * 2 / 1000
        private const val WINDOW = 512
        private const val LEAD_PAD_BYTES = 300 * BYTES_PER_MS
        private val TRAIL_SILENCE = ByteArray(300 * BYTES_PER_MS)
        private const val SPARE_MS = 5_000
        private const val MIN_GAP_BYTES = 250 * BYTES_PER_MS
        private const val VOICE_PAD_BYTES = 200 * BYTES_PER_MS
        private const val REWIND_BYTES = 300 * BYTES_PER_MS
        /** Voice needed for the first look at the language, and for the second. */
        private const val LID_AFTER_BYTES = 1_200 * BYTES_PER_MS
        private const val LID_SECOND_BYTES = 2_500 * BYTES_PER_MS
        private const val LID_MIN_BYTES = 400 * BYTES_PER_MS
        private const val LID_AGAIN_BYTES = 500 * BYTES_PER_MS
        /** 100 ms of audio per 25 ms when catching up. */
        private const val FEED_STEP_BYTES = 100 * BYTES_PER_MS
        private const val FEED_EVERY_MS = 25L
        private const val FEED_IDLE_MS = 200L
        private const val HAND_OVER_MS = 3_000L
        private const val PASS_TIMEOUT_MS = 4_000L
        private const val DETECTOR_TIMEOUT_MS = 8_000L
        private const val VOICE_RECENT_MS = 500L
        private const val RESTART_WITHIN_MS = 800L
        private const val RESTART_AFTER_MS = 150L
        private const val ERROR_RETRY_MS = 300L
        private const val MAX_ERROR_RETRIES = 2
        private const val MAX_CONTINUATIONS = 30
        private const val GOOGLE_UNSURE = 0.6f
        private const val MAX_OVERLAP_WORDS = 4
        private val SPACELESS = setOf("ja", "zh", "th", "lo", "km", "my")
        /** Network timeout, network, server, server disconnected. */
        private val NETWORK_ERRORS = setOf(1, 2, 4, 11)

        private fun windows(ms: Int) = ms * (RATE / 1000) / WINDOW

        private fun base(tag: String) = Locale.forLanguageTag(tag).language

        /** The surest guess and how sure it is (-1 if the recognizer doesn't say). */
        private fun best(bundle: Bundle?): Pair<String, Float>? {
            val guesses = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return null
            val scores = bundle.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            val text = GoogleSpeechEngine.surestFirst(guesses, scores).firstOrNull() ?: return null
            if (scores == null || scores.size != guesses.size || scores.all { it <= 0f }) return text to -1f
            return text to scores[guesses.indexOfFirst { it.trim() == text }.coerceAtLeast(0)]
        }

        /** [pieces] as one text, without a phrase heard again at the seam of two recognizers. */
        fun joinPieces(pieces: List<String>, spaceless: Boolean): String {
            val used = pieces.map { it.trim() }.filter { it.isNotEmpty() }
            if (spaceless) return used.joinToString("")
            val joined = ArrayList<String>()
            fun key(word: String) = word.lowercase().filter { it.isLetterOrDigit() }
            for (piece in used) {
                val words = piece.split(' ').filter { it.isNotEmpty() }
                // Two words at least, or "very" "very good" would lose one.
                val overlap = (min(MAX_OVERLAP_WORDS, min(joined.size, words.size)) downTo 2).firstOrNull { n ->
                    (0 until n).all { key(joined[joined.size - n + it]) == key(words[it]) }
                } ?: 0
                joined += words.drop(overlap)
            }
            return joined.joinToString(" ")
        }

        private fun closeQuietly(c: Closeable) {
            try { c.close() } catch (_: IOException) {}
        }
    }
}
