package de.marcely.notifsyncer.overlay.stt

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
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

    override fun start(request: ListenRequest, callbacks: SpeechCallbacks) {
        stop()
        val t = ++turn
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
            override fun onEndOfSpeech() { if (turn == t) callbacks.onSpeechEnded() }
            override fun onError(error: Int) {
                if (turn != t) return
                release()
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
                val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()
                if (alternatives.isEmpty()) callbacks.onError(SpeechError.NOT_UNDERSTOOD)
                else callbacks.onResults(alternatives)
            }
            override fun onPartialResults(results: Bundle?) {
                if (turn != t || request.yesNo) return
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { callbacks.onPartial(it) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val primary = request.languages.firstOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
        val langCode = primary.replace('_', '-')
        val baseLang = langCode.substringBefore('-')
        val allLangs = (request.languages + listOf(langCode, baseLang)).filter { it.isNotBlank() }.distinct().joinToString(",")
        val silenceMs = if (request.yesNo) 1_500L else 2_500L
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, allLangs)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, !request.yesNo)
            // Several guesses: in noise a yes/no answer is often only the second or third one.
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            // The server models cope with noise far better than the offline ones.
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            if (request.expectedWords.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(request.expectedWords))
            }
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
        try { recognizer?.stopListening() } catch (_: Exception) {}
    }

    override fun stop() {
        turn++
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
