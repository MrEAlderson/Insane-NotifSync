package de.marcely.notifsyncer.overlay.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.SpeechSegment
import de.marcely.notifsyncer.overlay.stt.GoogleSpeechEngine
import de.marcely.notifsyncer.overlay.stt.LanguageId
import de.marcely.notifsyncer.overlay.stt.LanguageMemory
import de.marcely.notifsyncer.overlay.stt.ListenRequest
import de.marcely.notifsyncer.overlay.stt.LocalSpeechEngine
import de.marcely.notifsyncer.overlay.stt.MultilingualGoogleEngine
import de.marcely.notifsyncer.overlay.stt.SpeechCallbacks
import de.marcely.notifsyncer.overlay.stt.SpeechEngine
import de.marcely.notifsyncer.overlay.stt.SpeechError
import de.marcely.notifsyncer.overlay.stt.SpeechModel

/**
 * Hands-free reply flow modeled on Android Auto:
 *
 * 1. (after a message was read aloud) "Do you want to reply?" — answered by voice
 * 2. dictation of the message
 * 3. "Send to <recipient>: <message>?" — answered by voice ("yes" / "no" / "change")
 *
 * The recognizer is chosen in the settings (see [SpeechEngine]): Google's service, or Whisper /
 * Parakeet on the device. All of the recognizer's guesses are considered for yes/no answers, and
 * a step that wasn't understood is asked again once instead of giving up.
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
    /** Speech ended and the text is being worked out (on-device recognizers take a moment). */
    var isTranscribing by mutableStateOf(false)
        private set

    val isActive: Boolean get() = phase != Phase.IDLE

    var languages: List<String> = emptyList()
    var recipient: String = ""
    /** Sends the text; false if that didn't work. */
    var onSend: (String) -> Boolean = { false }
    /** The flow ended; [sent] tells whether a reply went out. */
    var onFinished: (sent: Boolean) -> Unit = {}
    /**
     * Dictating a search (experimental car media) rather than a message: what was said goes to
     * [onSend] right away, without the "send it?" question, emoji words or "sent" announcements.
     */
    var searchMode = false

    private val main = Handler(Looper.getMainLooper())
    private var engine: SpeechEngine? = null
    /** The current [engine] holds the microphone foreground service. */
    private var holdsMicForeground = false
    /** Bumped on every step so callbacks of an earlier step (TTS, recognizer) are ignored. */
    private var session = 0
    /** One more try per step when nothing was understood. */
    private var retriesLeft = 2
    private val focusHolder = "recognizer@" + System.identityHashCode(this)
    private val toneHolder = "voice@" + System.identityHashCode(this)

    companion object {
        private const val TAG = "VoiceReply"
        /** The length of [SoundType.BLINK], which sounds as the microphone opens. */
        private const val START_TONE_MS = 200
        /** A sound is heard a little after it is played. */
        private const val TONE_LATENCY_MS = 60
        /** And a little later still if [ToneHelper] plays it. */
        private const val TONE_HELPER_LATENCY_MS = 60

        /** The "model not downloaded, using Google" hint is shown once per app start. */
        @Volatile
        private var missingModelHintShown = false

        /** Same for "Parakeet doesn't support this language, using Google". */
        @Volatile
        private var unsupportedLanguageHintShown = false
    }

    /** After a message was read aloud completely: ask whether to reply. */
    fun offerReply() {
        if (!canListen(showHints = false)) {
            finish(sent = false)
            return
        }
        val s = enter(Phase.ASKING_REPLY)
        preloadModel()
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
            preloadModel()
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
        val current = engine
        if (current != null && micActive) {
            // Let the recognizer finish what was said so far; its result leads to the confirmation.
            current.finishNow()
            return
        }
        if (transcript.isBlank()) cancel() else confirmOrSend(transcript)
    }

    fun send() {
        val text = transcript
        if (text.isBlank()) return
        stopRecognizer()
        if (!onSend(text)) {
            // Say so rather than "Sent", and keep the message on screen: its buttons can try again.
            enter(Phase.CONFIRMING)
            transcript = text
            speak(OverlayVoiceTranslations.getNotSentText(tts.getOrCreate(), languages))
            return
        }
        enter(Phase.IDLE)
        transcript = ""
        if (!searchMode) speak(OverlayVoiceTranslations.getOkSentText(tts.getOrCreate(), languages))
        onFinished(true)
    }

    fun retry() = startDictation(withPrompt = true)

    /** Ends the flow without sending. [spoken] announces it ("Canceled"). */
    fun cancel(spoken: Boolean = true) {
        if (!isActive) return
        val announce = spoken && phase != Phase.ASKING_REPLY && !searchMode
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
        ToneHelper.release(context, toneHolder)
    }

    /** Asks "send it?", or in [searchMode] hands the text on right away. */
    private fun confirmOrSend(text: String) {
        if (!searchMode) {
            confirm(text)
            return
        }
        transcript = text
        send()
    }

    private fun confirm(text: String) {
        stopRecognizer()
        val s = enter(Phase.CONFIRMING)
        transcript = text
        val prompt = OverlayVoiceTranslations.getConfirmSpeech(recipient, text, tts.plan(languages), languages)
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
        // A recognizer of the previous step must not keep the mic (and audio focus) open while the
        // next step speaks. Silent: the next step either plays its own sound or none at all.
        stopRecognizer(playSound = false)
        phase = newPhase
        // Ready by the time the question has been read out.
        if (newPhase == Phase.IDLE) ToneHelper.release(context, toneHolder)
        else if (app.settingsManager.overlaySoundEnabled) ToneHelper.hold(context, toneHolder)
        retriesLeft = 2
        return session
    }

    /** Speaks one of our own prompts. */
    private fun speak(text: String, then: (() -> Unit)? = null) =
        speak(listOf(SpeechSegment(text, tts.plan(languages).ownLanguage)), then)

    private fun speak(segments: List<SpeechSegment>, then: (() -> Unit)? = null) {
        tts.speak(ownerKey, segments, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null) {
            if (then != null) main.post(then)
        }
    }

    /** Nothing understood: say so and listen again once. Returns false if the retry is used up. */
    private fun askAgain(s: Int, yesNo: Boolean): Boolean {
        if (retriesLeft <= 0) return false
        retriesLeft--
        stopRecognizer()
        speak(OverlayVoiceTranslations.getDidntCatchText(tts.getOrCreate(), languages)) {
            if (session == s) listen(yesNo = yesNo, s = s)
        }
        return true
    }

    private val app: MessengerApp get() = context.applicationContext as MessengerApp

    /** The on-device model to use, or null for Google's recognizer. */
    private fun localModel(showHints: Boolean): SpeechModel? {
        val settings = app.settingsManager
        val model = SpeechModel.forEngine(settings.overlaySpeechEngine, settings.overlayWhisperModel) ?: return null
        if (settings.overlaySpeechEngine == SpeechEngineType.PARAKEET) {
            // Parakeet only knows 25 European languages and can't be told which one to expect: for
            // any other primary language it would produce nonsense, so Google does that one.
            val primary = languages.firstOrNull { it.isNotBlank() } ?: java.util.Locale.getDefault().toLanguageTag()
            if (LocalSpeechEngine.baseLanguage(primary) !in LocalSpeechEngine.parakeetLanguages) {
                if (showHints && !unsupportedLanguageHintShown) {
                    unsupportedLanguageHintShown = true
                    Toast.makeText(context, R.string.mic_parakeet_language, Toast.LENGTH_LONG).show()
                }
                return null
            }
        }
        if (app.speechModelManager.isUsable(model)) return model
        if (showHints && !missingModelHintShown) {
            missingModelHintShown = true
            val name = if (settings.overlaySpeechEngine == SpeechEngineType.PARAKEET) "Parakeet" else "Whisper"
            Toast.makeText(context, context.getString(R.string.mic_model_missing, name), Toast.LENGTH_LONG).show()
        }
        return null
    }

    /** Loads on-device models while the question is still being read out. */
    private fun preloadModel() {
        if (detectsLanguage()) LanguageId.warm(context, app.speechModelManager)
        val model = localModel(showHints = false) ?: return
        LocalSpeechEngine.preload(app.speechModelManager, model, languages)
    }

    /** The experimental language detection applies: switched on, downloaded, and languages to tell apart. */
    private fun detectsLanguage(): Boolean =
        app.settingsManager.experimentalLanguageDetection &&
            languages.filter { it.isNotBlank() }.map { LocalSpeechEngine.baseLanguage(it) }.distinct().size > 1 &&
            app.speechModelManager.isUsable(SpeechModel.LANGUAGE_ID)

    private val languageMemory = object : LanguageMemory {
        override var lastHeard: String
            get() = app.settingsManager.overlayLastHeardLanguage
            set(value) { app.settingsManager.overlayLastHeardLanguage = value }
    }

    private fun canListen(showHints: Boolean): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (showHints) Toast.makeText(context, R.string.mic_no_permission, Toast.LENGTH_LONG).show()
            return false
        }
        if (localModel(showHints) == null && !GoogleSpeechEngine.isAvailable(context)) {
            if (showHints) Toast.makeText(context, R.string.mic_no_recognition, Toast.LENGTH_LONG).show()
            return false
        }
        return true
    }

    private fun handleResult(s: Int, alternatives: List<String>) {
        if (session != s) return
        val best = alternatives.firstOrNull()?.trim().orEmpty()
        when (phase) {
            Phase.ASKING_REPLY -> when (OverlayVoiceTranslations.classifyAnswers(alternatives)) {
                OverlayVoiceTranslations.Answer.YES, OverlayVoiceTranslations.Answer.RETRY -> startDictation(withPrompt = true)
                OverlayVoiceTranslations.Answer.NO -> finish(sent = false)
                OverlayVoiceTranslations.Answer.UNKNOWN -> if (!askAgain(s, yesNo = true)) finish(sent = false)
            }
            Phase.DICTATING -> {
                val message = best.ifBlank { transcript }
                when {
                    OverlayVoiceTranslations.isCancelCommand(message) -> cancel()
                    message.isNotBlank() -> confirmOrSend(if (searchMode) message else replaceSpokenEmojis(message, languages))
                    !askAgain(s, yesNo = false) -> cancel()
                }
            }
            Phase.CONFIRMING -> when (OverlayVoiceTranslations.classifyAnswers(alternatives)) {
                OverlayVoiceTranslations.Answer.YES -> send()
                OverlayVoiceTranslations.Answer.NO -> cancel()
                OverlayVoiceTranslations.Answer.RETRY -> retry()
                // Not understood: ask once more, then leave it to the buttons.
                OverlayVoiceTranslations.Answer.UNKNOWN -> if (!askAgain(s, yesNo = true)) stopRecognizer()
            }
            Phase.IDLE -> stopRecognizer()
        }
    }

    private fun handleError(s: Int, error: SpeechError, detail: String?) {
        if (session != s) return
        stopRecognizer()
        Log.w(TAG, "Recognition error $error ($detail) in $phase")

        when (error) {
            SpeechError.LANGUAGE_UNAVAILABLE -> Toast.makeText(context, R.string.mic_no_language_pack, Toast.LENGTH_LONG).show()
            SpeechError.MIC_BLOCKED -> Toast.makeText(context, R.string.mic_blocked, Toast.LENGTH_LONG).show()
            SpeechError.FAILED -> if (phase == Phase.DICTATING) Toast.makeText(context, detail?.let { context.getString(R.string.mic_error_detail, it) } ?: context.getString(R.string.mic_error), Toast.LENGTH_SHORT).show()
            SpeechError.NOT_UNDERSTOOD -> {}
        }

        val notUnderstood = error == SpeechError.NOT_UNDERSTOOD
        when (phase) {
            Phase.ASKING_REPLY -> if (!(notUnderstood && askAgain(s, yesNo = true))) finish(sent = false)
            Phase.DICTATING -> when {
                transcript.isNotBlank() -> confirmOrSend(transcript)
                notUnderstood && askAgain(s, yesNo = false) -> {}
                else -> cancel()
            }
            // Ask once more, then keep the confirmation on screen for the buttons.
            Phase.CONFIRMING -> if (notUnderstood) askAgain(s, yesNo = true)
            Phase.IDLE -> {}
        }
    }

    private fun listen(yesNo: Boolean, s: Int) {
        if (session != s) return
        // Only a reply started by its button, on a head unit that needs the helper, waits here.
        if (app.settingsManager.overlaySoundEnabled && ToneHelper.isNeeded(context)) {
            ToneHelper.whenReady { if (session == s) startListening(yesNo, s) }
        } else {
            startListening(yesNo, s)
        }
    }

    private fun startListening(yesNo: Boolean, s: Int) {
        stopRecognizer(playSound = false)
        val model = localModel(showHints = false)
        val detect = detectsLanguage()
        val created: SpeechEngine = when {
            model != null -> LocalSpeechEngine(app.speechModelManager, model)
            // Handing Google our own audio, which restarting it in another language takes.
            detect && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                MultilingualGoogleEngine(context, app.speechModelManager)
            else -> GoogleSpeechEngine(context)
        }
        engine = created

        // Pause other audio so the recognizer doesn't hear it.
        OverlayAudioFocus.acquire(context, focusHolder, OverlayAudioFocus.Mode.EXCLUSIVE)
        // Recording from the overlay needs a (short) microphone foreground service. Google's
        // recognizer records on the app's behalf, so it needs it just as much.
        holdsMicForeground = OverlayMicHost.enter()
        // Timed from the tone's start: the microphone opens a little later.
        val toneEndsAt = if (playSound(SoundType.BLINK)) {
            SystemClock.uptimeMillis() + START_TONE_MS + TONE_LATENCY_MS +
                if (ToneHelper.isNeeded(context)) TONE_HELPER_LATENCY_MS else 0
        } else 0L

        val request = ListenRequest(
            yesNo = yesNo,
            languages = languages.toList(),
            expectedWords = when {
                yesNo -> OverlayVoiceTranslations.answerWords
                // The name of who is written to is likely to come up.
                !searchMode && recipient.isNotBlank() && !isPhoneNumber(recipient) -> listOf(recipient)
                else -> emptyList()
            },
            toneEndsAt = toneEndsAt,
            detectLanguage = detect,
            memory = if (detect) languageMemory else null,
            isAnswer = { OverlayVoiceTranslations.classifyAnswer(it) != OverlayVoiceTranslations.Answer.UNKNOWN }
        )
        try {
            created.start(request, object : SpeechCallbacks {
                override fun onListening() {
                    if (session == s) micActive = true
                }
                override fun onLevel(level: Float) {
                    if (session == s) this@VoiceReplyController.level = level
                }
                override fun onSpeechEnded() {
                    if (session != s) return
                    micActive = false
                    level = 0f
                    isTranscribing = true
                }
                override fun onPartial(text: String) {
                    if (session == s && phase == Phase.DICTATING) transcript = replaceSpokenEmojis(text, languages)
                }
                override fun onResults(alternatives: List<String>) {
                    if (session == s) isTranscribing = false
                    handleResult(s, alternatives)
                }
                override fun onError(error: SpeechError, detail: String?) {
                    if (session == s) isTranscribing = false
                    handleError(s, error, detail)
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start the recognizer", e)
            handleError(s, SpeechError.FAILED, e.message)
        }
    }

    private fun stopRecognizer(playSound: Boolean = true) {
        isTranscribing = false
        val current = engine ?: return
        engine = null
        micActive = false
        level = 0f
        current.stop()
        if (holdsMicForeground) {
            holdsMicForeground = false
            OverlayMicHost.exit()
        }
        if (playSound) playSound(SoundType.INVERTED_BLINK)
        OverlayAudioFocus.release(context, focusHolder)
    }
}
