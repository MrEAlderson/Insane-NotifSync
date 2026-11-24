package de.marcely.notifsyncer.overlay.ui

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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

    @Volatile var languages: Set<String> = emptySet()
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
            val primaryLang = languages.firstOrNull()?.takeIf { it.isNotBlank() }
            created.language = if (primaryLang != null) Locale.forLanguageTag(primaryLang) else Locale.getDefault()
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
            finalParams.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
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
        isInitialized = false
    }
}

/** Provided by the overlay view; null outside it (cards then fall back to their own instance). */
val LocalOverlayTts = staticCompositionLocalOf<OverlayTts?> { null }
