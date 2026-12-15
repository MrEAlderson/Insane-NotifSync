package de.marcely.notifsyncer.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncGapTest {
    @Test
    fun notificationsFromBeforeTheFullSyncCountAsExisting() {
        // E.g. an alarm that was already ringing when the connection came up.
        assertTrue(MessengerSyncService.isInitialSyncItem(postTime = 1_000, syncStartedAt = 5_000))
        assertTrue(MessengerSyncService.isInitialSyncItem(postTime = 5_000, syncStartedAt = 5_000))
    }

    @Test
    fun laterOnesAreLiveArrivals() {
        // Its packet was dropped and it is resent: it may still pop up.
        assertFalse(MessengerSyncService.isInitialSyncItem(postTime = 6_000, syncStartedAt = 5_000))
        assertFalse(MessengerSyncService.isInitialSyncItem(postTime = 1_000, syncStartedAt = 0))
    }

    @Test
    fun gapPassesFollowTheFullSync() {
        val passes = MessengerSyncService.SYNC_GAP_PASSES_MS
        assertTrue(passes.isNotEmpty())
        assertTrue(passes.all { it > 0 })
    }
}
