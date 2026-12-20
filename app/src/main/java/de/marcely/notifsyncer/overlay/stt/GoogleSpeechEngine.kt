package de.marcely.notifsyncer.overlay.stt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.Locale

/**
 * Android's speech recognizer service. Bound to Google's own service when it is installed:
 * headunits often make a much weaker vendor engine the default.
 */
class GoogleSpeechEngine(private val context: Context) : SpeechEngine {
    private var recognizer: SpeechRecognizer? = null
    /** Bumped per turn so late callbacks of an earlier turn are ignored. */
    private var turn = 0
    private val main = Handler(Looper.getMainLooper())
    private var callbacks: SpeechCallbacks? = null

    override fun start(request: ListenRequest, callbacks: SpeechCallbacks) {
        stop()
        listen(request, callbacks, offline = false, retries = 1)
    }

    private fun listen(request: ListenRequest, callbacks: SpeechCallbacks, offline: Boolean, retries: Int) {
        val t = ++turn
        this.callbacks = callbacks
        // Something was understood already: starting over would lose it.
        var heardSome = false
        val created = try {
            val component = googleRecognizerComponent(context)
            if (component != null) SpeechRecognizer.createSpeechRecognizer(context, component)
            else SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create the speech recognizer", e)
            callbacks.onError(SpeechError.FAILED, e.message)
            return
        }
        recognizer = created

        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { if (turn == t) callbacks.onListening() }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                if (turn == t) callbacks.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                if (turn != t) return
                callbacks.onSpeechEnded()
                watchForResult(t, callbacks)
            }
            override fun onError(error: Int) {
                if (turn != t) return
                release()
                main.removeCallbacksAndMessages(null)
                // A tunnel or a dead spot: once more, with the phone's own model if it was the
                // network. If that doesn't have the language, back online.
                val network = error in NETWORK_ERRORS
                val offlineMissing = offline && (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
                val worthAnother = network || offlineMissing || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                if (retries > 0 && !heardSome && worthAnother) {
                    Log.i(TAG, "Recognizer error $error, trying again")
                    val again = ++turn
                    main.postDelayed({
                        // Going offline leaves one more try, to get back online if need be.
                        if (turn == again) listen(request, callbacks, offline = network, retries = if (network && !offline) 1 else 0)
                    }, RETRY_MS)
                    return
                }
                callbacks.onError(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SpeechError.NOT_UNDERSTOOD
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> SpeechError.LANGUAGE_UNAVAILABLE
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> SpeechError.MIC_BLOCKED
                        else -> SpeechError.FAILED
                    },
                    "error $error"
                )
            }
            override fun onResults(results: Bundle?) {
                if (turn != t) return
                release()
                main.removeCallbacksAndMessages(null)
                val alternatives = surestFirst(
                    results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty(),
                    results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                )
                if (alternatives.isEmpty()) callbacks.onError(SpeechError.NOT_UNDERSTOOD)
                else callbacks.onResults(alternatives)
            }
            override fun onPartialResults(results: Bundle?) {
                if (turn != t) return
                if (request.yesNo) {
                    // An answer is clear as soon as it is said: no need to wait for the recognizer
                    // to decide the speaker is done (which takes a second or more).
                    val guesses = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        .map { it.trim() }.filter { it.isNotBlank() }
                    if (guesses.any(request.isAnswer)) {
                        turn++
                        release()
                        main.removeCallbacksAndMessages(null)
                        callbacks.onResults(guesses)
                    }
                    return
                }
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        heardSome = true
                        callbacks.onPartial(it)
                    }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val primary = request.languages.firstOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
        val silenceMs = if (request.yesNo) 900L else 2_500L
        val intent = recognizerIntent(request, primary.replace('_', '-'), offline, partial = true).apply {
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
        }

        try {
            created.startListening(intent)
        } catch (e: Exception) {
            Log.e(TAG, "startListening failed", e)
            release()
            callbacks.onError(SpeechError.FAILED, e.message)
        }
    }

    override fun finishNow() {
        // Ends recording; the recognizer then delivers its result as usual.
        val current = recognizer ?: return
        try { current.stopListening() } catch (_: Exception) {}
        callbacks?.let { watchForResult(turn, it) }
    }

    /** Some recognizers never answer after the end of speech: not waited for forever. */
    private fun watchForResult(t: Int, callbacks: SpeechCallbacks) {
        main.removeCallbacksAndMessages(null)
        main.postDelayed({
            if (turn != t) return@postDelayed
            turn++
            release()
            callbacks.onError(SpeechError.NOT_UNDERSTOOD, "no result")
        }, RESULT_TIMEOUT_MS)
    }

    override fun stop() {
        turn++
        callbacks = null
        main.removeCallbacksAndMessages(null)
        release()
    }

    private fun release() {
        val current = recognizer ?: return
        recognizer = null
        try { current.destroy() } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "GoogleSpeechEngine"
        private const val GOOGLE_APP = "com.google.android.googlequicksearchbox"
        private const val RETRY_MS = 250L
        private const val RESULT_TIMEOUT_MS = 8_000L
        /** Another guess goes first only if the recognizer is this much surer of it. */
        private const val CONFIDENCE_MARGIN = 0.25f
        /** Network timeout, network, server and (named from API 31 on) server disconnected. */
        private val NETWORK_ERRORS = setOf(
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_SERVER, 11
        )

        fun recognizerIntent(request: ListenRequest, language: String, offline: Boolean, partial: Boolean): Intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    if (request.yesNo) RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH else RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, partial)
                // Several guesses: in noise a yes/no answer is often only the second or third one.
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                // The server models cope with noise far better than the offline ones.
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    // A message is sent as said, not starred out, and gets its punctuation.
                    putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false)
                    if (!request.yesNo) {
                        putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                        putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true)
                    }
                    if (request.expectedWords.isNotEmpty()) {
                        putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(request.expectedWords))
                    }
                }
            }

        /**
         * The recognizer's guesses, trimmed, in its own order, except that one it is clearly
         * surer of than its first goes first. Scores that are all zero mean "not said".
         */
        fun surestFirst(guesses: List<String>, scores: FloatArray?): List<String> {
            val all = guesses.map { it.trim() }.toMutableList()
            if (scores != null && scores.size == all.size && scores.any { it > 0f }) {
                val best = scores.indices.maxByOrNull { scores[it] } ?: 0
                if (scores[best] - scores[0] >= CONFIDENCE_MARGIN) all.add(0, all.removeAt(best))
            }
            return all.filter { it.isNotBlank() }
        }

        fun isAvailable(context: Context): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

        /** Google's recognizer service from the Google app, if installed. */
        fun googleRecognizerComponent(context: Context): ComponentName? = try {
            context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .firstOrNull { it.serviceInfo?.packageName == GOOGLE_APP }
                ?.serviceInfo
                ?.let { ComponentName(it.packageName, it.name) }
        } catch (_: Exception) {
            null
        }
    }
}
