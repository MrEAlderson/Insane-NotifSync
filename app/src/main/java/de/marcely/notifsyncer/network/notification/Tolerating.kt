package de.marcely.notifsyncer.network.notification

import android.util.Log

/**
 * Runs [block] for one attribute of a notification: null if it fails, so the rest of the
 * notification still gets through. Errors too: a method missing on this Android version is a
 * NoSuchMethodError, not an Exception.
 */
inline fun <T> tolerating(what: String, block: () -> T): T? =
    try {
        block()
    } catch (e: Exception) {
        logSkipped(what, e)
    } catch (e: LinkageError) {
        logSkipped(what, e)
    }

fun logSkipped(what: String, e: Throwable): Nothing? {
    // Log isn't available in plain unit tests.
    runCatching { Log.w("SyncService", "Skipping $what", e) }
    return null
}
