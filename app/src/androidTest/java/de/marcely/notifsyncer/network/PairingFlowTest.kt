package de.marcely.notifsyncer.network

import androidx.test.platform.app.InstrumentationRegistry
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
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

            // Like the app: both users open the pairing screen, which admits unknown peers.
            serverEngine.startPairingDiscovery()
            clientEngine.startPairingDiscovery()

            clientEngine.connectTo("127.0.0.1", port)
            delay(200.milliseconds)
            clientEngine.initiatePairing()

            val serverPairingRequested = withTimeout(5.seconds) {
                serverEngine.connectionStatus.first { it is ConnectionStatus.PairingRequested }
            } as ConnectionStatus.PairingRequested

            assertNotNull("Server must have computed a non-null PIN", serverPairingRequested.pin)
            assertEquals("PIN must be 6 digits", 6, serverPairingRequested.pin.length)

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
            clientEngine.stopPairingDiscovery()
            serverEngine.stopPairingDiscovery()
            clientEngine.stop()
            serverEngine.stop()
        }
    }
}
