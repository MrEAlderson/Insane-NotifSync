package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationLinksTest {

    private fun item(isConversation: Boolean, vararg messages: OverlayConversationMessage) = OverlayNotificationItem(
        key = "k", packageName = "com.chat", notificationId = 1, appName = "Chat", title = "Group", text = "",
        isRemote = true, isSocialMedia = false, isConversation = isConversation, messages = messages.toList(),
    )

    private val older = OverlayConversationMessage("Anna", "https://maps.app.goo.gl/a", timestamp = 1)
    private val newer = OverlayConversationMessage("Ben", "geo:1.5,2.5 or https://maps.app.goo.gl/a", timestamp = 2)
    private val own = OverlayConversationMessage(null, "https://maps.app.goo.gl/mine", timestamp = 3, isFromUser = true)

    @Test
    fun othersLinksNewestFirstAndEachOnce() {
        assertEquals(
            listOf("geo:1.5,2.5" to "Ben", "https://maps.app.goo.gl/a" to "Ben"),
            navigationLinksOf(item(true, older, newer, own)).map { it.url to it.sender },
        )
    }

    @Test
    fun aPopUpOffersOnlyTheNewestMessagesLinks() {
        val plain = OverlayConversationMessage("Ben", "see you", timestamp = 5)
        assertEquals(0, navigationLinksOf(item(true, older, plain), latestOnly = true).size)
        assertEquals(1, navigationLinksOf(item(true, older, plain)).size)
    }

    @Test
    fun onlyConversations() {
        assertEquals(0, navigationLinksOf(item(false, older)).size)
    }
}
