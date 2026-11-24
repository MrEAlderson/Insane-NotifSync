package de.marcely.notifsyncer.overlay.ui

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.log10

/**
 * One TextToSpeech engine shared by every overlay card. It is created on the first [speak] and
 * shut down by whoever owns the holder (the overlay view), instead of each visible card binding
 * its own TTS service.
 *
 * The engine has a single progress listener; per-utterance completion callbacks are dispatched
 * by utterance ID, so one card's callback never fires for another card's speech. Callbacks also
 * fire when an utterance is interrupted (flushed by newer speech or [stop]).
 */
class OverlayTts(private val context: Context) {
    private var engine: TextToSpeech? = null
    @Volatile private var isInitialized = false
    private var pending: Triple<String, Int, Bundle>? = null

    /** Speech languages, primary first. A change applies right away, not only to a new engine. */
    @Volatile var languages: List<String> = emptyList()
        set(value) {
            if (value == field) return
            val primaryChanged = value.firstOrNull() != field.firstOrNull()
            field = value
            if (primaryChanged && isInitialized) engine?.let { applyLanguage(it) }
        }
    @Volatile var volume: Float = 1.5f

    /** Key of the card whose speech was started last; used so a card only stops its own speech. */
    @Volatile var owner: String? = null
        private set

    private val callbacks = ConcurrentHashMap<String, (completed: Boolean) -> Unit>()
    /** Utterances queued or speaking; audio focus is held while this isn't empty. */
    private val active = ConcurrentHashMap.newKeySet<String>()
    /** Each engine (panel, heads-up) holds focus under its own name. */
    private val focusHolder = "tts@" + System.identityHashCode(this)
    private val idCounter = AtomicLong()

    /** The engine, created on first use. Language helpers need it even before it has initialized. */
    fun getOrCreate(): TextToSpeech {
        engine?.let { return it }
        isInitialized = false
        lateinit var created: TextToSpeech
        created = TextToSpeech(context) { status ->
            if (status != TextToSpeech.SUCCESS) {
                isInitialized = false
                return@TextToSpeech
            }
            isInitialized = true
            applyLanguage(created)
            applySpeechRate(created)
            applyOutput(created)
            pending?.let { (text, queueMode, params) ->
                pending = null
                speakNow(created, text, queueMode, params)
            }
        }
        created.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = finished(utteranceId, completed = true)
            @Deprecated("Deprecated in Java", ReplaceWith("onError(utteranceId, -1)"))
            @Suppress("OVERRIDE_DEPRECATION")
            override fun onError(utteranceId: String?) = finished(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finished(utteranceId)
        })
        engine = created
        return created
    }

    /** The engine is ready; its voices can be listed. */
    val isReady: Boolean get() = isInitialized && engine != null

    private val settings get() = try {
        (context.applicationContext as de.marcely.notifsyncer.MessengerApp).settingsManager
    } catch (_: Exception) {
        null
    }

    /** The language read aloud in: the primary speech language, else the device's. */
    private fun speechLocale(): Locale =
        languages.firstOrNull()?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.getDefault()

    /** Voice and language last applied, so a speak only touches the engine when they changed. */
    private var appliedVoiceKey: String? = null

    /** Sets the language, and the chosen voice if it speaks that language (else the language's default). */
    private fun applyLanguage(tts: TextToSpeech) {
        val locale = speechLocale()
        val wanted = settings?.overlayTtsVoice.orEmpty()
        appliedVoiceKey = wanted + "|" + locale.toLanguageTag()
        try {
            tts.language = locale
            if (wanted.isNotBlank()) {
                tts.voices?.firstOrNull { it.name == wanted && it.locale.language == locale.language }?.let { tts.voice = it }
            }
        } catch (_: Exception) {}
    }

    /**
     * Installed voices for the language read aloud in, offline ones first and the best quality
     * first. Empty until the engine is ready.
     */
    fun availableVoices(): List<android.speech.tts.Voice> {
        val tts = engine ?: return emptyList()
        if (!isInitialized) return emptyList()
        val language = speechLocale().language
        return try {
            tts.voices.orEmpty()
                .filter { it.locale.language == language && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
                .sortedWith(compareBy<android.speech.tts.Voice>({ it.isNetworkConnectionRequired }, { -it.quality }, { it.locale.toLanguageTag() }, { it.name }))
        } catch (_: Exception) {
            emptyList()
        }
    }

    private var appliedUsage = -1

    /** Plays on the stream chosen for reading aloud. */
    private fun applyOutput(tts: TextToSpeech) {
        val usage = settings?.overlayTtsChannel?.usage ?: android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        if (usage == appliedUsage) return
        appliedUsage = usage
        try {
            tts.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
        } catch (_: Exception) {}
    }

    /** Audio session of all speech, so the boost can be attached to it; 0 if there is none. */
    private val audioSessionId: Int by lazy {
        try {
            (context.getSystemService(Context.AUDIO_SERVICE) as AudioManager).generateAudioSessionId()
                .takeIf { it > 0 } ?: 0
        } catch (_: Exception) {
            0
        }
    }
    private var enhancer: LoudnessEnhancer? = null

    /**
     * Volumes above 100 % raise the loudness of the speech's audio session: +6 dB at 200 %,
     * +9.5 dB at 300 %. Some audio stacks ignore effects; there the speech stays at 100 %.
     */
    private fun applyBoost(params: Bundle) {
        val session = audioSessionId
        if (session == 0) return
        params.putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session)
        val gainMb = if (volume > 1f) (2000.0 * log10(volume.toDouble())).toInt() else 0
        try {
            val current = enhancer ?: if (gainMb > 0) LoudnessEnhancer(session).also { enhancer = it } else null
            current?.setTargetGain(gainMb)
            current?.enabled = gainMb > 0
        } catch (e: Exception) {
            Log.w(TAG, "Loudness boost unavailable", e)
            releaseEnhancer()
        }
    }

    private fun releaseEnhancer() {
        try { enhancer?.release() } catch (_: Exception) {}
        enhancer = null
    }

    private fun finished(utteranceId: String?, completed: Boolean = false) {
        if (utteranceId == null) return
        active.remove(utteranceId)
        // The callback may chain more speech (which re-acquires focus), so release only afterwards.
        callbacks.remove(utteranceId)?.invoke(completed)
        if (active.isEmpty()) OverlayAudioFocus.release(context, focusHolder)
    }

    /**
     * Speaks [text] on behalf of the card [ownerKey]. [onFinished] runs once the utterance is
     * done (completed = true), fails, or is interrupted (completed = false).
     */
    fun speak(
        ownerKey: String?,
        text: String,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        params: Bundle? = null,
        onFinished: ((completed: Boolean) -> Unit)? = null
    ) {
        val tts = getOrCreate()
        val finalParams = params ?: Bundle()
        if (!finalParams.containsKey(TextToSpeech.Engine.KEY_PARAM_VOLUME)) {
            // Android caps this at 1.0; anything above is applied by the loudness boost instead.
            finalParams.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f))
            applyBoost(finalParams)
        }
        val utteranceId = finalParams.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID)
            ?: "overlay_${idCounter.incrementAndGet()}".also {
                finalParams.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, it)
            }
        if (onFinished != null) callbacks[utteranceId] = onFinished
        owner = ownerKey
        active.add(utteranceId)
        OverlayAudioFocus.acquire(context, focusHolder, OverlayAudioFocus.Mode.DUCK)

        if (isInitialized) {
            speakNow(tts, text, queueMode, finalParams)
        } else {
            // Not ready yet: keep only the latest request, like the old per-card behavior.
            pending?.third?.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID)?.let { finished(it) }
            pending = Triple(text, queueMode, finalParams)
        }
    }

    /** The speed from the settings; read on every utterance so a change applies right away. */
    private fun applySpeechRate(tts: TextToSpeech) {
        val rate = try {
            (context.applicationContext as de.marcely.notifsyncer.MessengerApp).settingsManager.overlayTtsSpeechRate
        } catch (_: Exception) {
            1.2f
        }
        try { tts.setSpeechRate(rate.coerceIn(0.5f, 2.5f)) } catch (_: Exception) {}
    }

    private fun speakNow(tts: TextToSpeech, text: String, queueMode: Int, params: Bundle) {
        applySpeechRate(tts)
        applyOutput(tts)
        // A voice chosen in the settings since the last utterance.
        if (appliedVoiceKey != settings?.overlayTtsVoice.orEmpty() + "|" + speechLocale().toLanguageTag()) applyLanguage(tts)
        try {
            tts.speak(text, queueMode, params, params.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID))
        } catch (_: Exception) {
            finished(params.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID))
        }
    }

    /** Stops whatever is being spoken. */
    fun stop() {
        pending?.third?.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID)?.let { finished(it) }
        pending = null
        try { engine?.stop() } catch (_: Exception) {}
        active.clear()
        OverlayAudioFocus.release(context, focusHolder)
    }

    /** Stops speech only if it was started by [ownerKey] (e.g. when that card goes away). */
    fun stopIfOwner(ownerKey: String) {
        if (owner == ownerKey) stop()
    }

    fun shutdown() {
        stop()
        callbacks.clear()
        try { engine?.shutdown() } catch (_: Exception) {}
        engine = null
        releaseEnhancer()
        isInitialized = false
    }
}

/** How cards show optional details; provided by the overlay service. */
data class OverlayDisplayOptions(
    /** Name the remote device on its cards (only useful with more than one paired device). */
    val showRemoteDeviceName: Boolean = false,
    /** Pictures and stickers in cards. */
    val showImages: Boolean = true
)

val LocalOverlayDisplayOptions = staticCompositionLocalOf { OverlayDisplayOptions() }

/** Provided by the overlay view; null outside it (cards then fall back to their own instance). */
private const val TAG = "OverlayTts"

val LocalOverlayTts = staticCompositionLocalOf<OverlayTts?> { null }
