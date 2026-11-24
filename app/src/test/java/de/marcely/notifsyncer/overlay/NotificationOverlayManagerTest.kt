package de.marcely.notifsyncer.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationOverlayManagerTest {

    @Test
    fun testOverlayTypeFilterEnumValues() {
        val values = OverlayTypeFilter.entries
        assertEquals(3, values.size)
        assertTrue(values.contains(OverlayTypeFilter.ALL))
        assertTrue(values.contains(OverlayTypeFilter.MESSAGES_SOCIAL_ONLY))
        assertTrue(values.contains(OverlayTypeFilter.CONVERSATIONS_ONLY))
    }

    @Test
    fun testOverlayPanelPositionEnumValues() {
        val values = OverlayPanelPosition.entries
        assertEquals(4, values.size)
        assertTrue(values.contains(OverlayPanelPosition.BOTTOM_RIGHT))
        assertTrue(values.contains(OverlayPanelPosition.BOTTOM_LEFT))
        assertTrue(values.contains(OverlayPanelPosition.TOP_RIGHT))
        assertTrue(values.contains(OverlayPanelPosition.TOP_LEFT))
    }

    @Test
    fun testOverlayPanelSizeEnumValues() {
        val values = OverlayPanelSize.entries
        assertEquals(4, values.size)
        assertTrue(values.contains(OverlayPanelSize.SMALL))
        assertTrue(values.contains(OverlayPanelSize.MEDIUM))
        assertTrue(values.contains(OverlayPanelSize.LARGE))
        assertTrue(values.contains(OverlayPanelSize.EXTRA_LARGE))
    }

    @Test
    fun testOverlayNotificationItemCreation() {
        val item = OverlayNotificationItem(
            key = "local_com.whatsapp_123",
            packageName = "com.whatsapp",
            notificationId = 123,
            appName = "WhatsApp",
            title = "John Doe",
            text = "Hey! Are you free today?",
            isRemote = false,
            isSocialMedia = true
        )

        assertEquals("local_com.whatsapp_123", item.key)
        assertEquals("com.whatsapp", item.packageName)
        assertEquals("John Doe", item.title)
        assertFalse(item.isRemote)
        assertTrue(item.isSocialMedia)
    }

    @Test
    fun testNonConversationItemCreation() {
        val systemItem = OverlayNotificationItem(
            key = "local_com.android.systemui_456",
            packageName = "com.android.systemui",
            notificationId = 456,
            appName = "System UI",
            title = "Charging",
            text = "80% - 15 min until full",
            isRemote = false,
            isSocialMedia = false,
            isConversation = false
        )

        assertFalse(systemItem.isSocialMedia)
        assertFalse(systemItem.isConversation)
    }

    @Test
    fun testConversationItemCreation() {
        val convoItem = OverlayNotificationItem(
            key = "local_com.whatsapp_789",
            packageName = "com.whatsapp",
            notificationId = 789,
            appName = "WhatsApp",
            title = "Alice",
            text = "Hello!",
            isRemote = false,
            isSocialMedia = true,
            isConversation = true
        )

        assertTrue(convoItem.isSocialMedia)
        assertTrue(convoItem.isConversation)
    }
}
