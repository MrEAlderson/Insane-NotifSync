package de.marcely.notifsyncer.assistant

import android.os.Bundle
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.overlay.OverlayItemKind
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import java.util.Calendar

/**
 * The phone's timers and alarms as the overlay shows them (from the clock app's notifications), for
 * DriveBy-Auto's voice assistant: it tells Gemini about them, so "stop the timer" or "snooze" work,
 * and those commands come back as assistant actions that the phone carries out.
 *
 * Only what the connected phone shows: they are carried out there. Same conditions as
 * [AssistantMessages].
 */
object AssistantClock {
    private const val MAX = 10
    private val time = Regex("""\b([01]?\d|2[0-3])[:.]([0-5]\d)\b""")

    /** Bundles: kind ("timer"/"alarm"), id, status, end / remaining (ms), label, hour, minute, package, notification_id. */
    fun snapshot(app: MessengerApp): ArrayList<Bundle> =
        app.overlayManager.filteredNotifications.value
            .filter { it.isRemote && (it.kind == OverlayItemKind.TIMER || it.kind == OverlayItemKind.ALARM) }
            .distinctBy { it.key }
            // A clock app's group summary (Samsung) repeats the timer of its own notification.
            .let { items -> items.filter { !it.isGroupSummary || items.none { o -> !o.isGroupSummary && o.packageName == it.packageName && o.kind == it.kind } } }
            .take(MAX)
            .mapTo(ArrayList()) { item ->
                (if (item.kind == OverlayItemKind.TIMER) timer(item) else alarm(item)).apply {
                    // Which notification on the phone it is: stopping or snoozing presses its button.
                    putString("package", item.packageName)
                    putInt("notification_id", item.notificationId)
                }
            }

    private fun timer(item: OverlayNotificationItem): Bundle = Bundle().apply {
        val clock = item.clock
        putString("kind", "timer")
        putString("id", item.key)
        label(item)?.let { putString("label", it) }
        // Some clock apps (Samsung) give the notification's post time instead of the end: then the
        // time shown is what is left.
        val now = System.currentTimeMillis()
        val end = clock.base.takeIf { it > now } ?: remaining(clock.shownTime)?.let { now + it }
        when {
            clock.ringing -> { putString("status", "firing"); putLong("end", end ?: now) }
            clock.running -> { putString("status", "running"); end?.let { putLong("end", it) } }
            else -> {
                putString("status", "paused")
                remaining(clock.shownTime)?.let { putLong("remaining", it) }
            }
        }
    }

    private fun alarm(item: OverlayNotificationItem): Bundle = Bundle().apply {
        putString("kind", "alarm")
        putString("id", item.key)
        putString("status", if (item.clock.ringing) "firing" else "scheduled")
        label(item)?.let { putString("label", it) }
        val shown = time.find(item.title) ?: time.find(item.text)
        if (shown != null) {
            putInt("hour", shown.groupValues[1].toInt())
            putInt("minute", shown.groupValues[2].toInt())
        } else {
            val at = Calendar.getInstance().apply { timeInMillis = item.postTime }
            putInt("hour", at.get(Calendar.HOUR_OF_DAY))
            putInt("minute", at.get(Calendar.MINUTE))
        }
    }

    /** The clock app's own name for it ("Pasta"), not its generic titles. */
    private fun label(item: OverlayNotificationItem): String? =
        item.clock.details.firstOrNull { it.isNotBlank() && time.find(it) == null }?.trim()

    /** "4:32" or "1:04:32" in ms. */
    private fun remaining(shown: String): Long? {
        val parts = shown.trim().split(':').map { it.toIntOrNull() ?: return null }
        if (parts.size !in 2..3) return null
        return parts.fold(0L) { total, part -> total * 60 + part } * 1000
    }
}
