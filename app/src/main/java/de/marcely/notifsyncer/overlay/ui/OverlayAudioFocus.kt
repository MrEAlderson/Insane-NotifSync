package de.marcely.notifsyncer.overlay.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.overlay.OverlayOtherAudioMode

/**
 * Audio focus for the overlay's voice features, like Android Auto: other audio (music, podcasts)
 * is ducked while a message is read aloud and paused while a voice reply is recorded, so the
 * recognizer doesn't hear it. Several holders (TTS, recognizer) can hold focus at once; it is
 * released when the last one lets go. Controlled by the "Other Audio While Speaking" setting.
 */
object OverlayAudioFocus {
    enum class Mode(val focusGain: Int) {
        /** Speech output: other audio keeps playing, quieter. */
        DUCK(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK),
        /** Voice input: other audio pauses. */
        EXCLUSIVE(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    }

    private val holders = mutableMapOf<String, Mode>()
    private var heldMode: Mode? = null
    private var request: AudioFocusRequest? = null
    private val main = Handler(Looper.getMainLooper())
    private var pendingAbandon: Runnable? = null

    /** Focus lost to someone else for good (another app started playing): ask again next time. */
    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            synchronized(this) { heldMode = null; request = null }
        }
    }

    /**
     * Between two steps of a voice flow (recognizer closes, TTS speaks) nobody holds focus for a
     * moment. Letting go that quickly would bring the music back to full volume for a split second
     * (or resume it, and not pause it again), so letting go waits a little.
     */
    private const val RELEASE_DELAY_MS = 700L

    private fun otherAudioMode(): OverlayOtherAudioMode = try {
        MessengerApp.instance.settingsManager.overlayOtherAudioMode
    } catch (_: Exception) {
        OverlayOtherAudioMode.LOWER
    }

    /** Focus is asked for the stream messages are read aloud on. */
    private fun ttsUsage(): Int = try {
        MessengerApp.instance.settingsManager.overlayTtsChannel.usage
    } catch (_: Exception) {
        AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
    }

    @Synchronized
    fun acquire(context: Context, holder: String, mode: Mode) {
        cancelPendingAbandon()
        val setting = otherAudioMode()
        if (setting == OverlayOtherAudioMode.OFF) return
        // "Pause" also pauses other audio during read-outs instead of lowering it.
        holders[holder] = if (setting == OverlayOtherAudioMode.PAUSE) Mode.EXCLUSIVE else mode
        val wanted = wantedMode()
        if (heldMode == wanted) return
        // Switching DUCK <-> EXCLUSIVE: the new request replaces the old one (same listener), so
        // focus is never given back in between.
        requestFocus(context, wanted)
    }

    @Synchronized
    fun release(context: Context, holder: String) {
        if (holders.remove(holder) == null) return
        if (holders.isEmpty()) {
            scheduleAbandon(context)
            return
        }
        val wanted = wantedMode()
        if (heldMode != wanted) requestFocus(context, wanted)
    }

    @Synchronized
    fun releaseAll(context: Context) {
        holders.clear()
        cancelPendingAbandon()
        abandon(context)
    }

    private fun wantedMode() = if (holders.values.any { it == Mode.EXCLUSIVE }) Mode.EXCLUSIVE else Mode.DUCK

    private fun cancelPendingAbandon() {
        pendingAbandon?.let { main.removeCallbacks(it) }
        pendingAbandon = null
    }

    private fun scheduleAbandon(context: Context) {
        cancelPendingAbandon()
        val appContext = context.applicationContext
        val task = Runnable {
            synchronized(this) {
                pendingAbandon = null
                if (holders.isEmpty()) abandon(appContext)
            }
        }
        pendingAbandon = task
        main.postDelayed(task, RELEASE_DELAY_MS)
    }

    private fun audioManager(context: Context): AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private fun requestFocus(context: Context, mode: Mode) {
        val am = audioManager(context) ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(mode.focusGain)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(ttsUsage())
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                val result = am.requestAudioFocus(req)
                request = req
                heldMode = if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) mode else null
            } else {
                @Suppress("DEPRECATION")
                val result = am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, mode.focusGain)
                heldMode = if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) mode else null
            }
        } catch (_: Exception) {
            heldMode = null
        }
    }

    private fun abandon(context: Context) {
        if (heldMode == null && request == null) return
        val am = audioManager(context)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                request?.let { am?.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am?.abandonAudioFocus(listener)
            }
        } catch (_: Exception) {}
        request = null
        heldMode = null
    }
}
