package de.marcely.notifsyncer.security

/**
 * Decides when to try reading a store again, and when to give up on it. The Android Keystore can
 * fail for a while (busy after booting, its service restarting): that must never cost the data.
 *
 * Not thread-safe.
 */
internal class StoreLoader<T : Any>(
    private val load: () -> T,
    /** The data itself is unreadable, or its key gone: trying again can't help. */
    private val isDamaged: (Exception) -> Boolean,
    private val now: () -> Long,
    private val onFailure: (Exception) -> Unit = {}
) {
    sealed interface Outcome<out T> {
        class Loaded<T>(val value: T) : Outcome<T>
        /** Not now; the data is untouched. */
        data object Unavailable : Outcome<Nothing>
        /** The data can't be read: start anew. */
        data object GiveUp : Outcome<Nothing>
    }

    private var failures = 0
    private var firstFailureAt = 0L
    private var nextAttemptAt = Long.MIN_VALUE

    fun attempt(): Outcome<T> {
        if (now() < nextAttemptAt) return Outcome.Unavailable
        try {
            return Outcome.Loaded(load())
        } catch (e: Exception) {
            onFailure(e)
            if (isDamaged(e)) {
                // Once more, to be sure of it.
                try {
                    return Outcome.Loaded(load())
                } catch (again: Exception) {
                    if (isDamaged(again)) return giveUp()
                }
            }
        }
        val time = now()
        if (failures++ == 0) firstFailureAt = time
        if (time - firstFailureAt >= GIVE_UP_AFTER_MS) return giveUp()
        nextAttemptAt = time + PAUSES_MS[(failures - 1).coerceAtMost(PAUSES_MS.lastIndex)]
        return Outcome.Unavailable
    }

    /** Should starting anew fail as well, the next attempt is not before the longest pause. */
    private fun giveUp(): Outcome<T> {
        nextAttemptAt = now() + PAUSES_MS.last()
        return Outcome.GiveUp
    }

    companion object {
        private val PAUSES_MS = longArrayOf(500, 1_000, 2_000, 5_000, 10_000, 30_000)
        /** Failing for this long isn't a hiccup anymore: better pair again than never connect. */
        const val GIVE_UP_AFTER_MS = 5 * 60_000L
    }
}
