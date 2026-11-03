package de.marcely.notifsyncer.network

import androidx.test.platform.app.InstrumentationRegistry
import de.marcely.notifsyncer.MessengerApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class ConnectionManagerTest {

    private lateinit var app: MessengerApp
    private lateinit var engine: P2pSyncEngine

    @Before
    fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        app = context as MessengerApp
        engine = P2pSyncEngine(app)
    }

    @Test
    fun testServerListening() = runBlocking {
        engine.start()
        val status = withTimeout(5.seconds) {
            engine.connectionStatus.first { it is ConnectionStatus.ServerListening }
        }
        assertTrue(status is ConnectionStatus.ServerListening)
        engine.stop()
    }
}
