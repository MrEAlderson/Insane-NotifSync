package de.marcely.notifsyncer.carapps

import de.marcely.notifsyncer.overlay.OverlayConversationMessage
import de.marcely.notifsyncer.overlay.OverlayNotificationItem

/**
 * Experimental car apps: conversations that left the notification center (dismissed, read on the
 * phone, the app cleared them), kept for a while so their messenger's page can still show them
 * and reply, like Android Auto's recent conversations.
 *
 * Pure bookkeeping: fed the notification center's items by [update], it remembers the last version
 * of every repliable conversation that disappears. Not thread-safe: use from one thread.
 */
class RecentConversations(
    private val keepMs: Long = 12 * 60 * 60 * 1000L,
    private val maxPerApp: Int = 15,
    private val maxTotal: Int = 60
) {

    class Entry(val item: OverlayNotificationItem, val leftAt: Long)

    /** Repliable conversations shown right now, by conversation key. */
    private val present = HashMap<String, OverlayNotificationItem>()
    private val recent = LinkedHashMap<String, Entry>()

    /** Newest first. */
    val entries: List<Entry> get() = recent.values.sortedByDescending { it.leftAt }

    /** The notification center now shows [current]. Returns whether [entries] changed. */
    fun update(current: List<OverlayNotificationItem>, now: Long = System.currentTimeMillis()): Boolean {
        val shown = HashMap<String, OverlayNotificationItem>()
        for (item in current) {
            if (!qualifies(item)) continue
            val key = item.getConversationKey()
            val existing = shown[key]
            if (existing == null || item.postTime >= existing.postTime) shown[key] = item
        }

        var changed = false
        for ((key, item) in present) {
            if (key !in shown) {
                recent[key] = Entry(item, now)
                changed = true
            }
        }
        // Back in the notification center: it's live again.
        for (key in shown.keys) {
            if (recent.remove(key) != null) changed = true
        }
        present.clear()
        present.putAll(shown)
        if (prune(now)) changed = true
        return changed
    }

    /** Swiped away on the app's page. */
    fun remove(conversationKey: String): Boolean = recent.remove(conversationKey) != null

    /** A reply was sent from the page: show it in the conversation. */
    fun recordReply(conversationKey: String, text: String, now: Long = System.currentTimeMillis()): Boolean {
        val entry = recent[conversationKey] ?: return false
        val messages = entry.item.messages + OverlayConversationMessage(sender = "You", text = text, timestamp = now, isFromUser = true)
        recent[conversationKey] = Entry(entry.item.copy(messages = messages.takeLast(20)), entry.leftAt)
        return true
    }

    fun clear() {
        present.clear()
        recent.clear()
    }

    private fun prune(now: Long): Boolean {
        var changed = recent.values.removeAll { now - it.leftAt > keepMs }
        val perApp = HashMap<String, Int>()
        for (entry in entries) {
            val count = (perApp[entry.item.packageName] ?: 0) + 1
            perApp[entry.item.packageName] = count
            if (count > maxPerApp) {
                recent.remove(entry.item.getConversationKey())
                changed = true
            }
        }
        while (recent.size > maxTotal) {
            val oldest = recent.values.minByOrNull { it.leftAt } ?: break
            recent.remove(oldest.item.getConversationKey())
            changed = true
        }
        return changed
    }

    companion object {
        /** A conversation Android Auto would offer to answer: it has a reply button. */
        fun qualifies(item: OverlayNotificationItem): Boolean =
            item.isConversation && !item.isGroupSummary && item.actions.any { it.isReply }
    }
}
