package de.marcely.notifsyncer.overlay

import de.marcely.notifsyncer.share.maps.MapsLinks

/** A map link somebody sent. */
data class NavigationLink(val url: String, val sender: String, val timestamp: Long)

/**
 * The map links others sent in this conversation, newest first and each once; none for other
 * notifications. With [latestOnly], just those of the newest message (what a pop-up shows).
 */
fun navigationLinksOf(item: OverlayNotificationItem, latestOnly: Boolean = false): List<NavigationLink> {
    if (!item.isConversation) return emptyList()
    val messages = item.messages.ifEmpty { listOf(OverlayConversationMessage(text = item.text, timestamp = item.postTime)) }
    val incoming = messages.filter { !it.isFromUser }.sortedByDescending { it.timestamp }
    return (if (latestOnly) incoming.take(1) else incoming)
        .flatMap { message ->
            val sender = message.sender?.takeIf { it.isNotBlank() } ?: item.title.ifBlank { item.appName }
            MapsLinks.findIn(message.text).map { NavigationLink(it, sender, message.timestamp) }
        }
        .distinctBy { it.url }
}
