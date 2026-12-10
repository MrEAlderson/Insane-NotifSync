package de.marcely.notifsyncer.sync

import de.marcely.notifsyncer.settings.SettingsManager.AutoStartMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotDeviceFilterTest {
    private val paired = setOf("car", "tablet")

    private fun tabletLeftOut(
        whitelist: Set<String>,
        mode: AutoStartMode = AutoStartMode.HOTSPOT_WHITELIST,
        hotspotOn: Boolean = true
    ) = SyncController.isLeftOutByHotspot(mode, whitelist, "tablet", paired::contains) { hotspotOn }

    @Test
    fun emptyListUsesAllDevices() {
        assertFalse(tabletLeftOut(emptySet()))
    }

    @Test
    fun unlistedDeviceIsLeftOut() {
        assertTrue(tabletLeftOut(setOf("car")))
    }

    @Test
    fun listedDeviceIsNotLeftOut() {
        assertFalse(tabletLeftOut(setOf("car", "tablet")))
    }

    @Test
    fun listWithOnlyRemovedDevicesCountsAsEmpty() {
        assertFalse(tabletLeftOut(setOf("unpaired")))
    }

    @Test
    fun listDoesNotApplyWhileTheHotspotIsOff() {
        assertFalse(tabletLeftOut(setOf("car"), hotspotOn = false))
    }

    @Test
    fun listDoesNotApplyInOtherModes() {
        for (mode in AutoStartMode.entries - AutoStartMode.HOTSPOT_WHITELIST) {
            assertFalse(tabletLeftOut(setOf("car"), mode = mode))
        }
    }
}
