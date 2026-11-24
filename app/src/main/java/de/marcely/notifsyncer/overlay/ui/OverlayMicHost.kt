package de.marcely.notifsyncer.overlay.ui

/** Lets the voice UI put the overlay service into microphone-foreground mode while listening. */
object OverlayMicHost {
    interface Host {
        fun enterMicForeground(): Boolean
        fun exitMicForeground()
    }

    @Volatile
    var host: Host? = null

    fun enter(): Boolean = host?.enterMicForeground() ?: false
    fun exit() { host?.exitMicForeground() }
}
