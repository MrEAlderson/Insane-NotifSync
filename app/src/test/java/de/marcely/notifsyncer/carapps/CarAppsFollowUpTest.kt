package de.marcely.notifsyncer.carapps

import android.media.session.PlaybackState
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.overlay.OverlayNotificationAction
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarAppsFollowUpTest {

    private fun conversation(pkg: String, title: String, remote: Boolean = true, reply: Boolean = true, postTime: Long = 0) =
        OverlayNotificationItem(
            key = "$pkg|$title|$remote",
            packageName = pkg,
            notificationId = title.hashCode(),
            appName = pkg.substringAfterLast('.'),
            title = title,
            text = "hi",
            postTime = postTime,
            isRemote = remote,
            isSocialMedia = true,
            isConversation = true,
            actions = if (reply) listOf(OverlayNotificationAction("Reply", isReply = true) { true }) else emptyList()
        )

    // ---- What counts as which kind of app (real declarations from a Galaxy S25) ----

    @Test
    fun declarationsDecideTheKind() {
        // Signal: a messenger, despite its voice-note media service.
        assertEquals(setOf(CarAppKind.MESSAGING), CarAppKind.fromUses(listOf("notification")))
        // Google Maps: navigation alerts, not messages.
        assertTrue(CarAppKind.fromUses(listOf("projection", "notification")).isEmpty())
        // Google Messages: SMS makes it a messenger even next to templates.
        assertEquals(setOf(CarAppKind.MESSAGING, CarAppKind.TEMPLATE), CarAppKind.fromUses(listOf("notification", "template", "sms")))
        // Spotify and Lissen: media.
        assertEquals(setOf(CarAppKind.MEDIA, CarAppKind.TEMPLATE), CarAppKind.fromUses(listOf("media", "template")))
        assertEquals(setOf(CarAppKind.MEDIA), CarAppKind.fromUses(listOf("media")))
        // Waze-like: a template app with alerts is not a messenger.
        assertEquals(setOf(CarAppKind.TEMPLATE), CarAppKind.fromUses(listOf("template", "notification")))
    }

    @Test
    fun aMessengerPlayingAVoiceNoteStaysAMessenger() {
        val catalog = listOf(CarAppEntry("org.thoughtcrime.securesms", "Signal", null, setOf(CarAppKind.MESSAGING)))
        val playing = mapOf(
            "org.thoughtcrime.securesms" to MediaUiState(
                "org.thoughtcrime.securesms", "Signal", "Voice note", null, null, 0,
                PlaybackState.STATE_PLAYING, 0, 1f, 0, null, 0, isLocal = false
            ),
            "com.google.android.youtube" to MediaUiState(
                "com.google.android.youtube", "YouTube", "Video", null, null, 0,
                PlaybackState.STATE_PLAYING, 0, 1f, 0, null, 0, isLocal = false
            )
        )
        val apps = buildLauncherApps(catalog, emptyList(), playing, includeMedia = true)
        assertFalse(apps.first { it.name == "Signal" }.isMedia)
        // An app without any car declaration still shows while it plays.
        assertTrue(apps.first { it.name == "YouTube" }.isMedia)
    }

    // ---- Recent conversations ----

    @Test
    fun conversationsThatLeaveBecomeRecentAndComeBackLive() {
        val store = RecentConversations()
        val anna = conversation("com.whatsapp", "Anna")
        val ben = conversation("com.whatsapp", "Ben")
        store.update(listOf(anna, ben), now = 0)
        assertTrue(store.entries.isEmpty())

        assertTrue(store.update(listOf(ben), now = 1_000))
        assertEquals(listOf("Anna"), store.entries.map { it.item.title })

        // Anna writes again: live, no longer "earlier".
        assertTrue(store.update(listOf(anna, ben), now = 2_000))
        assertTrue(store.entries.isEmpty())
    }

    @Test
    fun onlyRepliableConversationsAreKept() {
        val store = RecentConversations()
        val noReply = conversation("com.mail", "Newsletter", reply = false)
        store.update(listOf(noReply), now = 0)
        assertFalse(store.update(emptyList(), now = 1))
        assertTrue(store.entries.isEmpty())
    }

    @Test
    fun recentConversationsExpireAndAreCappedPerApp() {
        val store = RecentConversations(keepMs = 10_000, maxPerApp = 2, maxTotal = 10)
        val items = (1..3).map { conversation("com.whatsapp", "C$it") }
        store.update(items, now = 0)
        store.update(emptyList(), now = 100)
        assertEquals(2, store.entries.size)

        store.update(emptyList(), now = 20_000)
        assertTrue(store.entries.isEmpty())
    }

    @Test
    fun repliesShowInTheRecentConversation() {
        val store = RecentConversations()
        val anna = conversation("com.whatsapp", "Anna")
        store.update(listOf(anna), now = 0)
        store.update(emptyList(), now = 1)
        assertTrue(store.recordReply(anna.getConversationKey(), "On my way", now = 2))
        val last = store.entries.single().item.messages.last()
        assertEquals("On my way", last.text)
        assertTrue(last.isFromUser)
        assertTrue(store.remove(anna.getConversationKey()))
        assertTrue(store.entries.isEmpty())
    }

    // ---- Devices ----

    private fun media(pkg: String, state: Int, isLocal: Boolean) = MediaUiState(
        pkg, pkg, "t", null, null, 0, state, 0, 1f, 0, null, 0, isLocal
    )

    @Test
    fun aPickedDeviceWinsOverPlayback() {
        val remote = media("com.spotify", PlaybackState.STATE_PLAYING, isLocal = false)
        val local = media("com.spotify", PlaybackState.STATE_PAUSED, isLocal = true)
        assertFalse(mergeMediaStates(listOf(remote), listOf(local)).getValue("com.spotify").isLocal)
        assertTrue(mergeMediaStates(listOf(remote), listOf(local), mapOf("com.spotify" to true)).getValue("com.spotify").isLocal)
        // Picked device has nothing: no state rather than the other device's.
        assertNull(mergeMediaStates(listOf(remote), emptyList(), mapOf("com.spotify" to true))["com.spotify"])
    }

    @Test
    fun tilesKnowTheirDevicesAndUnsupportedAppsComeLast() {
        val catalog = listOf(
            CarAppEntry("com.spotify", "Spotify", null, setOf(CarAppKind.MEDIA), isLocal = false),
            CarAppEntry("com.spotify", "Spotify", null, setOf(CarAppKind.MEDIA), isLocal = true),
            CarAppEntry("com.waze", "Waze", null, setOf(CarAppKind.TEMPLATE), isLocal = false),
            CarAppEntry("com.audible", "Audible", null, setOf(CarAppKind.MEDIA), isLocal = true)
        )
        val recent = listOf(conversation("org.thoughtcrime.securesms", "Signal chat"))
        val apps = buildLauncherApps(catalog, emptyList(), includeMedia = true, recent = recent, includeUnsupported = true)

        assertEquals(listOf("Audible", "securesms", "Spotify", "Waze"), apps.map { it.name })
        assertTrue(apps.first { it.name == "Spotify" }.onBothDevices)
        val audible = apps.first { it.name == "Audible" }
        assertTrue(audible.onThisDevice)
        assertFalse(audible.onOtherDevice)
        assertTrue(apps.last().unsupported)

        val withoutUnsupported = buildLauncherApps(catalog, emptyList(), includeMedia = true)
        assertTrue(withoutUnsupported.none { it.unsupported })
    }

    // ---- Paging ----

    private fun browseItem(id: String) = MediaBrowseItemUi(id, id, null, false, true, null, null)

    @Test
    fun loadMoreAppendsWithoutDuplicates() {
        val page = MediaBrowsePage(
            "com.spotify", "songs", null, MediaBrowsePage.Status.READY,
            items = (0 until 100).map { browseItem("s$it") }, updatedAt = 0, isLocal = false, hasMore = true, loadingMore = true
        )
        val more = appendBrowseItems(page, 100, (100 until 150).map { browseItem("s$it") }, hasMore = false, at = 5)
        assertEquals(150, more.items.size)
        assertFalse(more.hasMore)
        assertFalse(more.loadingMore)

        // The same answer twice replaces instead of duplicating.
        val again = appendBrowseItems(more, 100, (100 until 150).map { browseItem("s$it") }, hasMore = false, at = 6)
        assertEquals(150, again.items.size)
    }

    // ---- Wire format ----

    /** NotificationActionRequest as versions without recent replies declare it. */
    @Serializable
    private data class OldActionRequest(
        val packageName: String,
        val notificationId: Int,
        val actionIndex: Int,
        val replyText: String? = null
    )

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun newFieldsSurviveTheWireAndStayCompatible() {
        val protobuf = ProtoBuf { encodeDefaults = false }

        val state = NetPacket.MediaStateInfo(
            packageName = "com.podcasts",
            appName = "Podcasts",
            customActions = listOf(NetPacket.MediaCustomAction("skip30", "Skip 30 s", byteArrayOf(9))),
            queueKey = "q1",
            queueIncluded = true,
            queue = listOf(NetPacket.MediaQueueItem(4, "Episode 4", "Show")),
            activeQueueItemId = 4
        )
        val decoded = protobuf.decodeFromByteArray(NetPacket.MediaStateInfo.serializer(), protobuf.encodeToByteArray(NetPacket.MediaStateInfo.serializer(), state))
        assertEquals("skip30", decoded.customActions.single().action)
        assertEquals(4L, decoded.queue.single().id)
        assertTrue(decoded.queueIncluded)
        assertEquals(4L, decoded.activeQueueItemId)

        val noQueue = protobuf.decodeFromByteArray(
            NetPacket.MediaStateInfo.serializer(),
            protobuf.encodeToByteArray(NetPacket.MediaStateInfo.serializer(), NetPacket.MediaStateInfo("a", "A"))
        )
        assertFalse(noQueue.queueIncluded)
        assertEquals(-1L, noQueue.activeQueueItemId)

        val list = NetPacket.CarAppsList(emptyList(), sharingDisabled = true)
        assertEquals(list, protobuf.decodeFromByteArray(NetPacket.serializer(), protobuf.encodeToByteArray(NetPacket.serializer(), list)))

        val seek = NetPacket.MediaCommand("com.podcasts", MediaCommandType.SEEK_TO.name, positionMs = 61_000)
        assertEquals(seek, protobuf.decodeFromByteArray(NetPacket.serializer(), protobuf.encodeToByteArray(NetPacket.serializer(), seek)))

        // Older versions still read a reply request; fromRecent is only sent to peers that know it.
        val request = NetPacket.NotificationActionRequest("com.whatsapp", 7, 0, "hi", fromRecent = true)
        val old = protobuf.decodeFromByteArray(OldActionRequest.serializer(), protobuf.encodeToByteArray(NetPacket.NotificationActionRequest.serializer(), request))
        assertEquals(OldActionRequest("com.whatsapp", 7, 0, "hi"), old)
    }
}
