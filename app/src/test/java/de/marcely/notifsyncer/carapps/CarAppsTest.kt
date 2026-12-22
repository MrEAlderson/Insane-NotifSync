package de.marcely.notifsyncer.carapps

import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.overlay.OverlayNotificationAction
import de.marcely.notifsyncer.overlay.OverlayNotificationItem
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarAppsTest {

    @Test
    fun usesMapToKinds() {
        assertEquals(setOf(CarAppKind.MESSAGING), CarAppKind.fromUses(listOf("notification")))
        assertEquals(setOf(CarAppKind.MESSAGING), CarAppKind.fromUses(listOf("sms")))
        assertEquals(setOf(CarAppKind.MEDIA, CarAppKind.TEMPLATE), CarAppKind.fromUses(listOf(" Media ", "template", "video")))
        assertTrue(CarAppKind.fromUses(listOf("unknown")).isEmpty())
    }

    @Test
    fun unknownKindNamesFromNewerPeersAreIgnored() {
        assertEquals(setOf(CarAppKind.MEDIA), CarAppKind.fromNames(listOf("MEDIA", "SOMETHING_NEW")))
    }

    private fun item(pkg: String, app: String, conversation: Boolean, reply: Boolean, key: String = "$pkg-${app.hashCode()}") =
        OverlayNotificationItem(
            key = key,
            packageName = pkg,
            notificationId = key.hashCode(),
            appName = app,
            title = "t",
            text = "x",
            isRemote = true,
            isSocialMedia = conversation,
            isConversation = conversation,
            actions = if (reply) listOf(OverlayNotificationAction("Reply", isReply = true) { true }) else emptyList()
        )

    @Test
    fun launcherShowsMessagingAppsAndRepliableConversations() {
        val catalog = listOf(
            CarAppEntry("com.whatsapp", "WhatsApp", null, setOf(CarAppKind.MESSAGING)),
            CarAppEntry("com.spotify.music", "Spotify", null, setOf(CarAppKind.MEDIA)),
            CarAppEntry("org.telegram.messenger", "Telegram", null, setOf(CarAppKind.MESSAGING))
        )
        val notifications = listOf(
            item("com.whatsapp", "WhatsApp", conversation = true, reply = true, key = "a"),
            item("com.whatsapp", "WhatsApp", conversation = true, reply = true, key = "b"),
            // Not declared for AA, but a repliable conversation: shown.
            item("com.discord", "Discord", conversation = true, reply = true),
            // No reply button: not a messenger in AA's sense.
            item("com.mail", "Mail", conversation = true, reply = false),
            item("com.news", "News", conversation = false, reply = true)
        )

        val apps = buildLauncherApps(catalog, notifications)

        assertEquals(listOf("Discord", "Telegram", "WhatsApp"), apps.map { it.name })
        assertEquals(2, apps.first { it.packageName == "com.whatsapp" }.notificationCount)
        assertEquals(0, apps.first { it.packageName == "org.telegram.messenger" }.notificationCount)
    }

    @Test
    fun sameAppOnBothDevicesIsListedOnce() {
        val entry = CarAppEntry("com.whatsapp", "WhatsApp", null, setOf(CarAppKind.MESSAGING))
        assertEquals(1, buildLauncherApps(listOf(entry, entry), emptyList()).size)
    }

    /** The Handshake as versions without car apps declare it. */
    @Serializable
    private data class OldHandshake(
        val magic: Int,
        val version: Int,
        val deviceId: String,
        val deviceName: String,
        val isProbe: Boolean = false
    )

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun olderVersionsStillReadTheHandshake() {
        val protobuf = ProtoBuf { encodeDefaults = false }
        val new = NetPacket.Handshake(1, 1, "id", "Phone", isProbe = false, features = listOf("car_apps"))
        val bytes = protobuf.encodeToByteArray(NetPacket.Handshake.serializer(), new)

        val old = protobuf.decodeFromByteArray(OldHandshake.serializer(), bytes)
        assertEquals(OldHandshake(1, 1, "id", "Phone"), old)

        // And an old Handshake reads as "no features".
        val oldBytes = protobuf.encodeToByteArray(OldHandshake.serializer(), OldHandshake(1, 1, "id", "Phone"))
        assertTrue(protobuf.decodeFromByteArray(NetPacket.Handshake.serializer(), oldBytes).features.isEmpty())
    }
}
