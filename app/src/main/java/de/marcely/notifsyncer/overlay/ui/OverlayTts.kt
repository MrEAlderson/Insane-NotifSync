package de.marcely.notifsyncer.overlay.ui

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.staticCompositionLocalOf
import de.marcely.notifsyncer.overlay.SpeechPlan
import de.marcely.notifsyncer.overlay.SpeechSegment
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
    private var pending: Request? = null

    /** What one [speak] queues: an utterance per language, [id] being the last one's. */
    private class Request(val id: String, val segments: List<SpeechSegment>, val queueMode: Int, val params: Bundle) {
        val utteranceIds = segments.indices.map { if (it == segments.lastIndex) id else "$id#$it" }
    }

    /** Utterances ahead of a request's last one, by ID, with that last one's ID. */
    private val leading = ConcurrentHashMap<String, String>()
    /** Requests of which a part could not be spoken, so they weren't heard completely. */
    private val broken = ConcurrentHashMap.newKeySet<String>()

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
    fun getOrCreate(): TextToSpeech = engine ?: create(enginePackage = null)

    /** Binds [enginePackage], or with null the engine Android picks. */
    private fun create(enginePackage: String?): TextToSpeech {
        isInitialized = false
        // A new engine has none of these set yet.
        appliedVoiceKey = null
        appliedUsage = -1
        lateinit var created: TextToSpeech
        val onInit = TextToSpeech.OnInitListener { status ->
            if (status != TextToSpeech.SUCCESS) {
                // This can be called from inside the constructor, before there is anything to replace.
                main.post { initFailed(created, enginePackage) }
                return@OnInitListener
            }
            isInitialized = true
            applyLanguage(created)
            applySpeechRate(created)
            applyOutput(created)
            pending?.let { request ->
                pending = null
                speakNow(created, request)
            }
        }
        created = TextToSpeech(context, onInit, enginePackage)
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

    private val main = Handler(Looper.getMainLooper())

    /**
     * Android picks no engine if none is set as the default and none is part of the system, even
     * with one installed: then the installed one is asked for by name. If that fails too, what
     * waits to be spoken is given up, and the next [speak] tries anew.
     */
    private fun initFailed(failed: TextToSpeech, requested: String?) {
        if (engine !== failed) return
        val installed = if (requested != null) null else try {
            failed.engines.firstOrNull()?.name
        } catch (_: Exception) {
            null
        }
        try { failed.shutdown() } catch (_: Exception) {}
        engine = null
        if (installed != null) {
            Log.i(TAG, "No default speech engine, using $installed")
            create(installed)
            return
        }
        Log.w(TAG, "No speech engine could be started")
        pending?.let {
            pending = null
            abandon(it)
        }
    }

    /** The engine is ready; its voices can be listed. */
    val isReady: Boolean get() = isInitialized && engine != null

    private val settings get() = try {
        (context.applicationContext as de.marcely.notifsyncer.MessengerApp).settingsManager
    } catch (_: Exception) {
        null
    }

    /** The language read aloud in unless a text is in another: the primary speech language, else the device's. */
    private fun speechLocale(): Locale =
        languages.firstOrNull()?.takeIf { it.isNotBlank() }?.let(Locale::forLanguageTag) ?: Locale.getDefault()

    /** How to speak text with these speech languages, as set right now. */
    fun plan(speechLanguages: List<String> = languages): SpeechPlan =
        SpeechPlan(speechLanguages, Locale.getDefault().toLanguageTag(), detect = settings?.overlayTtsDetectLanguage != false)

    /**
     * The locale for a segment in [language]: the user's own variant of it if there is one, and the
     * primary one if the engine has no voice for it.
     */
    private fun localeFor(tts: TextToSpeech, language: String?): Locale {
        val primary = speechLocale()
        if (language == null) return primary
        val wanted = Locale.forLanguageTag(language)
        val locale = (languages.map(Locale::forLanguageTag) + Locale.getDefault())
            .firstOrNull { it.language == wanted.language } ?: wanted
        val available = try {
            tts.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE
        } catch (_: Exception) {
            false
        }
        return if (available) locale else primary
    }

    /** Voice and language last applied, so a speak only touches the engine when they changed. */
    private var appliedVoiceKey: String? = null

    private fun voiceKey(locale: Locale) = settings?.overlayTtsVoice.orEmpty() + "|" + locale.toLanguageTag()

    /** Sets the language, and the chosen voice if it speaks that language (else the language's default). */
    private fun applyLanguage(tts: TextToSpeech, locale: Locale = speechLocale()) {
        val wanted = settings?.overlayTtsVoice.orEmpty()
        appliedVoiceKey = voiceKey(locale)
        try {
            tts.language = locale
            // The chosen voice belongs to the primary language; it doesn't replace another's.
            if (wanted.isNotBlank() && locale.language == speechLocale().language) {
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
        val last = leading.remove(utteranceId)
        if (last != null) {
            // The request goes on; its callback waits for the last utterance.
            if (!completed && callbacks.containsKey(last)) broken.add(last)
        } else {
            val whole = !broken.remove(utteranceId) && completed
            // The callback may chain more speech (which re-acquires focus), so release only afterwards.
            callbacks.remove(utteranceId)?.invoke(whole)
        }
        if (active.isEmpty()) OverlayAudioFocus.release(context, focusHolder)
    }

    /** Ends a request none of whose utterances will be spoken. */
    private fun abandon(request: Request) {
        request.utteranceIds.forEach { finished(it) }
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
    ) = speak(ownerKey, listOf(SpeechSegment(text)), queueMode, params, onFinished)

    /** Speaks [segments] one after the other, each in its language; they finish as one. */
    fun speak(
        ownerKey: String?,
        segments: List<SpeechSegment>,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        params: Bundle? = null,
        onFinished: ((completed: Boolean) -> Unit)? = null
    ) {
        if (segments.isEmpty()) return
        val tts = getOrCreate()
        val finalParams = params ?: Bundle()
        if (!finalParams.containsKey(TextToSpeech.Engine.KEY_PARAM_VOLUME)) {
            // Android caps this at 1.0; anything above is applied by the loudness boost instead.
            finalParams.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f))
            applyBoost(finalParams)
        }
        val utteranceId = finalParams.getString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID)
            ?: "overlay_${idCounter.incrementAndGet()}"
        val request = Request(utteranceId, segments, queueMode, finalParams)
        if (onFinished != null) callbacks[utteranceId] = onFinished
        owner = ownerKey
        request.utteranceIds.dropLast(1).forEach { leading[it] = utteranceId }
        active.addAll(request.utteranceIds)
        OverlayAudioFocus.acquire(context, focusHolder, OverlayAudioFocus.Mode.DUCK)

        if (isInitialized) {
            speakNow(tts, request)
        } else {
            // Not ready yet: keep only the latest request, like the old per-card behavior.
            pending?.let { abandon(it) }
            pending = request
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

    private fun speakNow(tts: TextToSpeech, request: Request) {
        applySpeechRate(tts)
        applyOutput(tts)
        for ((index, segment) in request.segments.withIndex()) {
            // Another language, or a voice chosen in the settings since the last utterance. Each
            // utterance keeps what was set when it was queued.
            val locale = localeFor(tts, segment.language)
            if (appliedVoiceKey != voiceKey(locale)) applyLanguage(tts, locale)
            val id = request.utteranceIds[index]
            val queueMode = if (index == 0) request.queueMode else TextToSpeech.QUEUE_ADD
            val params = Bundle(request.params).apply { putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id) }
            val queued = try {
                tts.speak(segment.text, queueMode, params, id) == TextToSpeech.SUCCESS
            } catch (_: Exception) {
                false
            }
            if (!queued) finished(id)
        }
    }

    /** Stops whatever is being spoken. */
    fun stop() {
        pending?.let { abandon(it) }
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
        leading.clear()
        broken.clear()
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
