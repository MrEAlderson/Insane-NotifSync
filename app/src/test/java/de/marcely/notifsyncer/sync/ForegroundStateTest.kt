package de.marcely.notifsyncer.sync

import de.marcely.notifsyncer.network.ConnectionStatus
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundStateTest {
    private fun needs(status: ConnectionStatus, connected: Boolean = false, automatic: Boolean = false) =
        MessengerSyncService.needsForeground(status, connected) { automatic }

    @Test
    fun staysForegroundWhileConnectedOrConnecting() {
        assertTrue(needs(ConnectionStatus.Connected("id", "name")))
        assertTrue(needs(ConnectionStatus.Scanning))
        assertTrue(needs(ConnectionStatus.Connecting("host", 1)))
        // A search for another device doesn't end the connection to this one.
        assertTrue(needs(ConnectionStatus.ServerListening(1), connected = true))
    }

    @Test
    fun listeningOnlyCountsWhileSyncStartsOnItsOwn() {
        assertTrue(needs(ConnectionStatus.ServerListening(1), automatic = true))
        assertFalse(needs(ConnectionStatus.ServerListening(1)))
    }

    @Test
    fun notNeededWithoutSync() {
        assertFalse(needs(ConnectionStatus.Idle, automatic = true))
        assertFalse(needs(ConnectionStatus.Error("x"), automatic = true))
    }
}
