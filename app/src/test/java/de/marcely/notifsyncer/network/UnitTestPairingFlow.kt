package de.marcely.notifsyncer.network

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class UnitTestPairingFlow {

    private val protobuf = ProtoBuf { encodeDefaults = false }

    @Test
    fun testHandshakeSerialization() {
        val handshakeEvent: NetPacket = NetPacket.Handshake(
            magic = ConnectionManager.PROTOCOL_MAGIC,
            version = ConnectionManager.PROTOCOL_VERSION,
            deviceId = "dev_test_123",
            deviceName = "Test Device"
        )

        val bytes = protobuf.encodeToByteArray<NetPacket>(handshakeEvent)
        val decoded = protobuf.decodeFromByteArray<NetPacket>(bytes)

        assertTrue(decoded is NetPacket.Handshake)
        val handshake = decoded as NetPacket.Handshake
        assertEquals(ConnectionManager.PROTOCOL_MAGIC, handshake.magic)
        assertEquals(ConnectionManager.PROTOCOL_VERSION, handshake.version)
        assertEquals("dev_test_123", handshake.deviceId)
        assertEquals("Test Device", handshake.deviceName)
    }

    @Test
    fun testPairingRequestSerialization() {
        val requestEvent: NetPacket = NetPacket.PairingRequest(
            deviceId = "dev_client_456",
            deviceName = "Client Phone",
            publicKey = "ABC123XYZ"
        )

        val bytes = protobuf.encodeToByteArray<NetPacket>(requestEvent)
        val decoded = protobuf.decodeFromByteArray<NetPacket>(bytes)

        assertTrue(decoded is NetPacket.PairingRequest)
        val req = decoded as NetPacket.PairingRequest
        assertEquals("dev_client_456", req.deviceId)
        assertEquals("Client Phone", req.deviceName)
        assertEquals("ABC123XYZ", req.publicKey)
    }

    @Test
    fun testPairingResponseSerialization() {
        val responseEvent: NetPacket = NetPacket.PairingResponse(
            accepted = true,
            deviceId = "dev_server_789",
            deviceName = "Server Phone",
            publicKey = "DEF456UVW"
        )

        val bytes = protobuf.encodeToByteArray<NetPacket>(responseEvent)
        val decoded = protobuf.decodeFromByteArray<NetPacket>(bytes)

        assertTrue(decoded is NetPacket.PairingResponse)
        val resp = decoded as NetPacket.PairingResponse
        assertTrue(resp.accepted)
        assertEquals("dev_server_789", resp.deviceId)
        assertEquals("Server Phone", resp.deviceName)
        assertEquals("DEF456UVW", resp.publicKey)
    }
}
