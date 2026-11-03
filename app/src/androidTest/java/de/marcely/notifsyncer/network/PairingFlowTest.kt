package de.marcely.notifsyncer.network

import androidx.test.platform.app.InstrumentationRegistry
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class PairingFlowTest {

    private lateinit var app: MessengerApp

    @Before
    fun setup() {
        app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as MessengerApp
        app.securityManager.clearAllDevices()
    }

    @Test
    fun testFullPairingLifecycle() = runBlocking {
        val serverEngine = P2pSyncEngine(app, testDeviceId = "server_123")
        val clientEngine = P2pSyncEngine(app, testDeviceId = "client_456")

        try {
            serverEngine.start()

            val serverPortStatus = withTimeout(5.seconds) {
                serverEngine.connectionStatus.first { it is ConnectionStatus.ServerListening }
            } as ConnectionStatus.ServerListening

            val port = serverPortStatus.port
            assertTrue("Server port should be positive", port > 0)

            clientEngine.connectTo("127.0.0.1", port)

            val clientHandshakeWithPin = withTimeout(5.seconds) {
                clientEngine.connectionStatus.first { it is ConnectionStatus.Handshaking && it.pin != null }
            } as ConnectionStatus.Handshaking

            assertNotNull("Client must have computed a non-null PIN", clientHandshakeWithPin.pin)
            assertEquals("PIN must be 6 digits", 6, clientHandshakeWithPin.pin?.length)

            val serverPairingRequested = withTimeout(5.seconds) {
                serverEngine.connectionStatus.first { it is ConnectionStatus.PairingRequested }
            } as ConnectionStatus.PairingRequested

            assertEquals("Server PIN must match Client PIN", clientHandshakeWithPin.pin, serverPairingRequested.pin)

            serverEngine.acceptPairing(serverPairingRequested.request)

            val clientConnected = withTimeout(5.seconds) {
                clientEngine.connectionStatus.first { it is ConnectionStatus.Connected }
            }
            assertTrue("Client should transition to Connected", clientConnected is ConnectionStatus.Connected)

            val serverConnected = withTimeout(5.seconds) {
                serverEngine.connectionStatus.first { it is ConnectionStatus.Connected }
            }
            assertTrue("Server should transition to Connected", serverConnected is ConnectionStatus.Connected)

        } finally {
            clientEngine.stop()
            serverEngine.stop()
        }
    }
}
