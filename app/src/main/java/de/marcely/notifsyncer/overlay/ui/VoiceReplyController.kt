package de.marcely.notifsyncer.overlay.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import java.util.Locale

/**
 * Hands-free reply flow modeled on Android Auto:
 *
 * 1. (after a message was read aloud) "Do you want to reply?" — answered by voice
 * 2. dictation of the message
 * 3. "Send to <recipient>: <message>?" — answered by voice ("yes" / "no" / "change")
 *
 * Every step can also be driven by the buttons of the listening sheet. All recognizer work runs
 * on the main thread; TTS callbacks are posted there.
 */
class VoiceReplyController(
    private val context: Context,
    private val tts: OverlayTts,
    private val ownerKey: String
) {
    enum class Phase { IDLE, ASKING_REPLY, DICTATING, CONFIRMING }

    var phase by mutableStateOf(Phase.IDLE)
        private set
    /** The dictated message (live while dictating). */
    var transcript by mutableStateOf("")
        private set
    /** True while the recognizer actually listens (the mic is open). */
    var micActive by mutableStateOf(false)
        private set
    /** Input level 0..1 for the mic animation. */
    var level by mutableFloatStateOf(0f)
        private set

    val isActive: Boolean get() = phase != Phase.IDLE

    var languages: Set<String> = emptySet()
    var recipient: String = ""
    var onSend: (String) -> Unit = {}
    /** The flow ended; [sent] tells whether a reply went out. */
    var onFinished: (sent: Boolean) -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    /** Bumped on every step so callbacks of an earlier step (TTS, recognizer) are ignored. */
    private var session = 0
    private val focusHolder = "recognizer@" + System.identityHashCode(this)

    /** After a message was read aloud completely: ask whether to reply. */
    fun offerReply() {
        if (!canListen(showHints = false)) {
            finish(sent = false)
            return
        }
        val s = enter(Phase.ASKING_REPLY)
        speak(OverlayVoiceTranslations.getReplyPrompt(tts.getOrCreate(), languages)) {
            if (session == s) listen(yesNo = true, s = s)
        }
    }

    /** Starts dictating a reply right away (Reply button), or after a short spoken prompt. */
    fun startDictation(withPrompt: Boolean = false) {
        if (!canListen(showHints = true)) {
            finish(sent = false)
            return
        }
        tts.stop()
        val s = enter(Phase.DICTATING)
        transcript = ""
        if (withPrompt) {
            speak(OverlayVoiceTranslations.getDictatePrompt(tts.getOrCreate(), languages)) {
                if (session == s) listen(yesNo = false, s = s)
            }
        } else {
            listen(yesNo = false, s = s)
        }
    }

    /** "Done" while dictating: stop listening and go to the confirmation. */
    fun finishDictation() {
        if (phase != Phase.DICTATING) return
        if (transcript.isBlank()) cancel() else confirm(transcript)
    }

    fun send() {
        val text = transcript
        if (text.isBlank()) return
        stopRecognizer()
        enter(Phase.IDLE)
        transcript = ""
        onSend(text)
        speak(OverlayVoiceTranslations.getOkSentText(tts.getOrCreate(), languages))
        onFinished(true)
    }

    fun retry() = startDictation(withPrompt = true)

    /** Ends the flow without sending. [spoken] announces it ("Canceled"). */
    fun cancel(spoken: Boolean = true) {
        if (!isActive) return
        val announce = spoken && phase != Phase.ASKING_REPLY
        stopRecognizer()
        enter(Phase.IDLE)
        transcript = ""
        if (announce) speak(OverlayVoiceTranslations.getNothingSentText(tts.getOrCreate(), languages))
        onFinished(false)
    }

    fun dispose() {
        session++
        stopRecognizer()
        phase = Phase.IDLE
    }

    private fun confirm(text: String) {
        stopRecognizer()
        val s = enter(Phase.CONFIRMING)
        transcript = text
        val prompt = OverlayVoiceTranslations.getConfirmPrompt(recipient, text, tts.getOrCreate(), languages)
        speak(prompt) { if (session == s) listen(yesNo = true, s = s) }
    }

    private fun finish(sent: Boolean) {
        stopRecognizer()
        val wasActive = isActive
        enter(Phase.IDLE)
        transcript = ""
        if (wasActive || !sent) onFinished(sent)
    }

    private fun enter(newPhase: Phase): Int {
        session++
        phase = newPhase
        return session
    }

    private fun speak(text: String, then: (() -> Unit)? = null) {
        tts.speak(ownerKey, text, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null) {
            if (then != null) main.post(then)
        }
    }

    private fun canListen(showHints: Boolean): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (showHints) Toast.makeText(context, "Please grant Microphone permission for voice replies", Toast.LENGTH_LONG).show()
            return false
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            if (showHints) Toast.makeText(context, "Speech recognition not available on this device", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun handleResult(s: Int, text: String?) {
        if (session != s) return
        val spoken = text?.trim().orEmpty()
        when (phase) {
            Phase.ASKING_REPLY -> when (OverlayVoiceTranslations.classifyAnswer(spoken)) {
                OverlayVoiceTranslations.Answer.YES, OverlayVoiceTranslations.Answer.RETRY -> startDictation(withPrompt = true)
                else -> finish(sent = false)
            }
            Phase.DICTATING -> {
                val message = spoken.ifBlank { transcript }
                if (message.isBlank()) cancel() else confirm(replaceSpokenEmojis(message))
            }
            Phase.CONFIRMING -> when (OverlayVoiceTranslations.classifyAnswer(spoken)) {
                OverlayVoiceTranslations.Answer.YES -> send()
                OverlayVoiceTranslations.Answer.NO -> cancel()
                OverlayVoiceTranslations.Answer.RETRY -> retry()
                // Not understood: keep the confirmation on screen for the buttons.
                OverlayVoiceTranslations.Answer.UNKNOWN -> stopRecognizer()
            }
            Phase.IDLE -> stopRecognizer()
        }
    }

    private fun handleError(s: Int, error: Int) {
        if (session != s) return
        stopRecognizer()
        if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
            Toast.makeText(context, "Language pack not installed. Please download it in Google App -> Voice -> Languages.", Toast.LENGTH_LONG).show()
        } else if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && phase == Phase.DICTATING) {
            Toast.makeText(context, "Voice recognition error ($error).", Toast.LENGTH_SHORT).show()
        }
        when (phase) {
            // No answer to "Do you want to reply?" means no.
            Phase.ASKING_REPLY -> finish(sent = false)
            Phase.DICTATING -> if (transcript.isNotBlank()) confirm(transcript) else cancel()
            // Keep the confirmation on screen for the buttons.
            Phase.CONFIRMING, Phase.IDLE -> {}
        }
    }

    private fun listen(yesNo: Boolean, s: Int) {
        stopRecognizer()
        val created = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (e: Exception) {
            e.printStackTrace()
            finish(sent = false)
            return
        }
        created.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (session == s) micActive = true
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                if (session == s) level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                if (session == s) micActive = false
            }
            override fun onError(error: Int) = handleError(s, error)
            override fun onResults(results: Bundle?) {
                handleResult(s, results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull())
            }
            override fun onPartialResults(results: Bundle?) {
                if (session != s || phase != Phase.DICTATING) return
                results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { transcript = replaceSpokenEmojis(it) }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val primaryLang = languages.firstOrNull()?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
        val langCode = primaryLang.replace('_', '-')
        val altLangCode = primaryLang.replace('-', '_')
        val baseLang = primaryLang.substringBefore('-').substringBefore('_')
        val allLangs = (languages + listOf(langCode, altLangCode, baseLang)).filter { it.isNotBlank() }.distinct().joinToString(",")
        val silenceMs = if (yesNo) 1_500L else 10_000L
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, allLangs)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, !yesNo)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, silenceMs)
        }

        recognizer = created
        // Pause other audio so the recognizer doesn't hear it.
        OverlayAudioFocus.acquire(context, focusHolder, OverlayAudioFocus.Mode.EXCLUSIVE)
        playSound(SoundType.BLINK)
        try {
            created.startListening(intent)
        } catch (e: Exception) {
            e.printStackTrace()
            handleError(s, SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun stopRecognizer() {
        val current = recognizer ?: return
        recognizer = null
        micActive = false
        level = 0f
        try { current.destroy() } catch (_: Exception) {}
        playSound(SoundType.INVERTED_BLINK)
        OverlayAudioFocus.release(context, focusHolder)
    }
}
