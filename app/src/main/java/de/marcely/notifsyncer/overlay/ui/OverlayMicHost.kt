package de.marcely.notifsyncer.overlay.ui

/**
 * Lets the voice UI put the overlay service into microphone-foreground mode while listening.
 * Several cards can listen one after another (or briefly overlap): the service leaves the mode
 * only when the last of them is done.
 */
object OverlayMicHost {
    interface Host {
        fun enterMicForeground(): Boolean
        fun exitMicForeground()
    }

    @Volatile
    var host: Host? = null

    private var users = 0

    @Synchronized
    fun enter(): Boolean {
        val entered = host?.enterMicForeground() ?: false
        if (entered) users++
        return entered
    }

    @Synchronized
    fun exit() {
        if (users > 0) users--
        if (users == 0) host?.exitMicForeground()
    }
}
