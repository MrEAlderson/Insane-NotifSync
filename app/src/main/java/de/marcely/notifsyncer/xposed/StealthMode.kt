package de.marcely.notifsyncer.xposed

/** Posting mirrored notifications as the apps they are from, through hooks in Android itself. */
object StealthMode {
    /**
     * Switched off for now. While it is, nothing is hooked: a hook in the system server can keep
     * the whole device from starting, which is no price to pay for a feature that isn't there.
     */
    const val IS_AVAILABLE = false
}
