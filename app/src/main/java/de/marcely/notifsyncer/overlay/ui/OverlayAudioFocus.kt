package de.marcely.notifsyncer.overlay.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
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
    private val listener = AudioManager.OnAudioFocusChangeListener { }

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
        val setting = otherAudioMode()
        if (setting == OverlayOtherAudioMode.OFF) return
        // "Pause" also pauses other audio during read-outs instead of lowering it.
        holders[holder] = if (setting == OverlayOtherAudioMode.PAUSE) Mode.EXCLUSIVE else mode
        val wanted = if (holders.values.any { it == Mode.EXCLUSIVE }) Mode.EXCLUSIVE else Mode.DUCK
        if (heldMode == wanted) return
        // Switching DUCK <-> EXCLUSIVE needs a new request.
        abandon(context)
        requestFocus(context, wanted)
    }

    @Synchronized
    fun release(context: Context, holder: String) {
        if (holders.remove(holder) == null) return
        if (holders.isEmpty()) {
            abandon(context)
            return
        }
        val wanted = if (holders.values.any { it == Mode.EXCLUSIVE }) Mode.EXCLUSIVE else Mode.DUCK
        if (heldMode != wanted) {
            abandon(context)
            requestFocus(context, wanted)
        }
    }

    @Synchronized
    fun releaseAll(context: Context) {
        holders.clear()
        abandon(context)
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
                am.requestAudioFocus(req)
                request = req
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, mode.focusGain)
            }
            heldMode = mode
        } catch (_: Exception) {
            heldMode = null
        }
    }

    private fun abandon(context: Context) {
        if (heldMode == null) return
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
