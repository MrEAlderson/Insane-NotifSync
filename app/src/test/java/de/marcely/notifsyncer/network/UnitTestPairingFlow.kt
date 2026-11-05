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
        val handshakeEvent: SyncEvent = SyncEvent.Handshake(
            magic = ConnectionManager.PROTOCOL_MAGIC,
            version = ConnectionManager.PROTOCOL_VERSION,
            deviceId = "dev_test_123",
            deviceName = "Test Device"
        )

        val bytes = protobuf.encodeToByteArray<SyncEvent>(handshakeEvent)
        val decoded = protobuf.decodeFromByteArray<SyncEvent>(bytes)

        assertTrue(decoded is SyncEvent.Handshake)
        val handshake = decoded as SyncEvent.Handshake
        assertEquals(ConnectionManager.PROTOCOL_MAGIC, handshake.magic)
        assertEquals(ConnectionManager.PROTOCOL_VERSION, handshake.version)
        assertEquals("dev_test_123", handshake.deviceId)
        assertEquals("Test Device", handshake.deviceName)
    }

    @Test
    fun testPairingRequestSerialization() {
        val requestEvent: SyncEvent = SyncEvent.PairingRequest(
            deviceId = "dev_client_456",
            deviceName = "Client Phone",
            publicKey = "ABC123XYZ"
        )

        val bytes = protobuf.encodeToByteArray<SyncEvent>(requestEvent)
        val decoded = protobuf.decodeFromByteArray<SyncEvent>(bytes)

        assertTrue(decoded is SyncEvent.PairingRequest)
        val req = decoded as SyncEvent.PairingRequest
        assertEquals("dev_client_456", req.deviceId)
        assertEquals("Client Phone", req.deviceName)
        assertEquals("ABC123XYZ", req.publicKey)
    }

    @Test
    fun testPairingResponseSerialization() {
        val responseEvent: SyncEvent = SyncEvent.PairingResponse(
            accepted = true,
            deviceId = "dev_server_789",
            deviceName = "Server Phone",
            publicKey = "DEF456UVW"
        )

        val bytes = protobuf.encodeToByteArray<SyncEvent>(responseEvent)
        val decoded = protobuf.decodeFromByteArray<SyncEvent>(bytes)

        assertTrue(decoded is SyncEvent.PairingResponse)
        val resp = decoded as SyncEvent.PairingResponse
        assertTrue(resp.accepted)
        assertEquals("dev_server_789", resp.deviceId)
        assertEquals("Server Phone", resp.deviceName)
        assertEquals("DEF456UVW", resp.publicKey)
    }
}
