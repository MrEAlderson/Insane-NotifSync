package de.marcely.notifsyncer.carapps

import de.marcely.notifsyncer.network.NetPacket
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarMediaBrowseTest {

    private fun item(id: String, browsable: Boolean = true, playable: Boolean = false) =
        MediaBrowseItemUi(id, id, null, browsable, playable, icon = null, childrenGrid = null)

    @Test
    fun upToFourBrowsableCategoriesBecomeTabs() {
        val tabs = listOf(item("home"), item("library"), item("podcasts"))
        assertEquals(tabs, mediaBrowseTabs(tabs))

        assertNull(mediaBrowseTabs(emptyList()))
        assertNull(mediaBrowseTabs((1..5).map { item("c$it") }))
        // A playable entry at the top level means it's a plain list, not categories.
        assertNull(mediaBrowseTabs(listOf(item("home"), item("song", browsable = false, playable = true))))
    }

    @Test
    fun keysSeparateRootChildrenAndSearches() {
        val root = mediaBrowseKey("com.spotify", null, null)
        assertNotEquals(root, mediaBrowseKey("com.spotify", "", "x"))
        assertNotEquals(root, mediaBrowseKey("com.spotify", "home", null))
        assertNotEquals(mediaBrowseKey("com.a", "b", null), mediaBrowseKey("com.a", null, "b"))
        assertEquals(root, mediaBrowseKey("com.spotify", null, null))
    }

    @Test
    fun contentStyles() {
        assertTrue(isGridContentStyle(2))
        assertTrue(isGridContentStyle(4))
        assertFalse(isGridContentStyle(1))
        assertFalse(isGridContentStyle(3))
        assertFalse(isGridContentStyle(0))
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun browsePacketsSurviveTheWire() {
        val protobuf = ProtoBuf { encodeDefaults = false }

        val request = NetPacket.MediaBrowseRequest(7, "com.spotify", parentId = null, query = "jazz")
        assertEquals(request, protobuf.decodeFromByteArray(NetPacket.serializer(), protobuf.encodeToByteArray(NetPacket.serializer(), request)))

        val result = NetPacket.MediaBrowseResult(
            requestId = 7,
            packageName = "com.spotify",
            items = listOf(
                NetPacket.MediaBrowseItem("a", "Album", "Artist", browsable = true, playable = true, icon = byteArrayOf(1, 2, 3), childrenStyle = 2),
                NetPacket.MediaBrowseItem("b")
            ),
            recentOnly = true,
            grid = true
        )
        val decoded = protobuf.decodeFromByteArray(NetPacket.serializer(), protobuf.encodeToByteArray(NetPacket.serializer(), result))
            as NetPacket.MediaBrowseResult
        assertEquals(7, decoded.requestId)
        assertNull(decoded.error)
        assertTrue(decoded.recentOnly)
        assertTrue(decoded.grid)
        assertFalse(decoded.searchSupported)
        assertEquals("Album", decoded.items[0].title)
        assertEquals(2, decoded.items[0].childrenStyle)
        assertArrayEquals(byteArrayOf(1, 2, 3), decoded.items[0].icon)
        assertNull(decoded.items[1].title)
        assertNull(decoded.items[1].icon)

        val play = NetPacket.MediaCommand("com.spotify", MediaCommandType.PLAY_ITEM.name, mediaId = "a")
        assertEquals(play, protobuf.decodeFromByteArray(NetPacket.serializer(), protobuf.encodeToByteArray(NetPacket.serializer(), play)))
    }
}
