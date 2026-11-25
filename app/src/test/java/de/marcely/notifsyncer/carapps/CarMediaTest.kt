package de.marcely.notifsyncer.carapps

import android.media.session.PlaybackState
import de.marcely.notifsyncer.overlay.ui.formatMediaTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarMediaTest {

    private fun media(
        pkg: String,
        state: Int,
        isLocal: Boolean = false,
        position: Long = 10_000,
        duration: Long = 60_000,
        receivedAt: Long = 1_000
    ) = MediaUiState(
        packageName = pkg,
        appName = pkg.substringAfterLast('.'),
        title = "Song",
        subtitle = "Artist",
        album = null,
        durationMs = duration,
        state = state,
        positionMs = position,
        speed = 1f,
        actions = 0,
        art = null,
        receivedAt = receivedAt,
        isLocal = isLocal
    )

    @Test
    fun positionMovesOnOnlyWhilePlaying() {
        val playing = media("a", PlaybackState.STATE_PLAYING)
        assertEquals(15_000, playing.positionAt(6_000))
        // Capped at the duration.
        assertEquals(60_000, playing.positionAt(500_000))

        val paused = media("a", PlaybackState.STATE_PAUSED)
        assertEquals(10_000, paused.positionAt(6_000))

        assertEquals(-1, media("a", PlaybackState.STATE_PLAYING, position = -1).positionAt(6_000))
    }

    @Test
    fun mergePrefersPlayingThenTheOtherDevice() {
        val remotePaused = media("com.spotify", PlaybackState.STATE_PAUSED)
        val localPlaying = media("com.spotify", PlaybackState.STATE_PLAYING, isLocal = true)
        assertTrue(mergeMediaStates(listOf(remotePaused), listOf(localPlaying)).getValue("com.spotify").isLocal)

        val localPaused = media("com.spotify", PlaybackState.STATE_PAUSED, isLocal = true)
        assertFalse(mergeMediaStates(listOf(remotePaused), listOf(localPaused)).getValue("com.spotify").isLocal)

        assertEquals(2, mergeMediaStates(listOf(remotePaused), listOf(media("com.podcasts", PlaybackState.STATE_PLAYING, isLocal = true))).size)
    }

    @Test
    fun bufferingCountsAsPlaying() {
        assertTrue(media("a", PlaybackState.STATE_BUFFERING).isPlaying)
        assertFalse(media("a", PlaybackState.STATE_STOPPED).isPlaying)
    }

    @Test
    fun launcherAddsMediaAppsOnlyWhenAvailable() {
        val catalog = listOf(
            CarAppEntry("com.whatsapp", "WhatsApp", null, setOf(CarAppKind.MESSAGING)),
            CarAppEntry("com.spotify", "Spotify", null, setOf(CarAppKind.MEDIA))
        )
        // An app that plays without declaring anything for Android Auto still shows up.
        val states = mapOf("com.youtube" to media("com.youtube", PlaybackState.STATE_PLAYING))

        val without = buildLauncherApps(catalog, emptyList(), states, includeMedia = false)
        assertEquals(listOf("WhatsApp"), without.map { it.name })

        val with = buildLauncherApps(catalog, emptyList(), states, includeMedia = true)
        assertEquals(listOf("Spotify", "WhatsApp", "youtube"), with.map { it.name })
        assertTrue(with.first { it.packageName == "com.youtube" }.isPlaying)
        assertTrue(with.first { it.packageName == "com.spotify" }.isMedia)
        assertFalse(with.first { it.packageName == "com.spotify" }.isPlaying)
        assertFalse(with.first { it.packageName == "com.whatsapp" }.isMedia)
    }

    @Test
    fun commandNamesRoundTrip() {
        for (type in MediaCommandType.entries) assertEquals(type, MediaCommandType.fromName(type.name))
        assertNull(MediaCommandType.fromName("REWIND_TIME"))
    }

    @Test
    fun mediaTimes() {
        assertEquals("0:00", formatMediaTime(-5))
        assertEquals("3:07", formatMediaTime(187_400))
        assertEquals("1:02:45", formatMediaTime(3_765_000))
    }
}
