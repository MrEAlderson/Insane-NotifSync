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
            created.setSpeechRate(1.2f)
            try {
                created.setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
            } catch (_: Exception) {}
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

    private fun applyLanguage(tts: TextToSpeech) {
        val primaryLang = languages.firstOrNull()?.takeIf { it.isNotBlank() }
        try {
            tts.language = if (primaryLang != null) Locale.forLanguageTag(primaryLang) else Locale.getDefault()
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

    private fun speakNow(tts: TextToSpeech, text: String, queueMode: Int, params: Bundle) {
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
