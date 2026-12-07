package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.network.notification.tolerating

/**
 * Encodes [packet]. If a notification can't be encoded because of some of its attributes, they
 * are left out and the rest is sent. Costs nothing extra unless encoding fails.
 */
fun encodeLeavingOutBroken(packet: NetPacket, encode: (NetPacket) -> ByteArray): ByteArray {
    val failure = try {
        return encode(packet)
    } catch (e: Exception) {
        e
    } catch (e: LinkageError) {
        e
    }

    fun encodes(what: String, probe: NetPacket) = tolerating(what) { encode(probe) } != null

    val trimmed = when (packet) {
        is NetPacket.NotificationAbsolute -> {
            val bare = packet.copy(props = emptyList())
            val branding = if (encodes("the app icon", bare)) packet.branding else packet.branding.copy(icon = null)
            packet.copy(
                branding = branding,
                props = packet.props.filter { encodes("attribute ${it.type.id}", bare.copy(branding = branding, props = listOf(it))) }
            )
        }
        is NetPacket.NotificationDelta -> {
            val bare = packet.copy(additions = emptyList(), changes = emptyList(), removals = emptyList())
            packet.copy(
                additions = packet.additions.filter { encodes("attribute ${it.type.id}", bare.copy(additions = listOf(it))) },
                changes = packet.changes.filter { encodes("attribute ${it.type.id}", bare.copy(changes = listOf(it))) }
            )
        }
        else -> throw failure
    }
    return encode(trimmed)
}
