package de.marcely.notifsyncer.security

import de.marcely.notifsyncer.security.StoreLoader.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreLoaderTest {
    private class Damaged : Exception()

    private var time = 0L
    private var calls = 0
    private var behavior: () -> String = { "data" }
    private val loader = StoreLoader(
        load = { calls++; behavior() }, isDamaged = { it is Damaged }, now = { time }
    )

    @Test
    fun loadsAtOnce() {
        assertEquals("data", (loader.attempt() as Outcome.Loaded).value)
        assertEquals(1, calls)
    }

    @Test
    fun aHiccupNeverCostsTheData() {
        behavior = { throw IllegalStateException("Keystore busy") }
        while (time < StoreLoader.GIVE_UP_AFTER_MS - 60_000) {
            assertSame(Outcome.Unavailable, loader.attempt())
            time += 1_000
        }
        behavior = { "data" }
        time += 60_000
        assertEquals("data", (loader.attempt() as Outcome.Loaded).value)
    }

    @Test
    fun attemptsAreSpacedOut() {
        behavior = { throw IllegalStateException() }
        repeat(100) { loader.attempt() }
        assertEquals(1, calls)
        time += 500
        loader.attempt()
        assertEquals(2, calls)
    }

    @Test
    fun damagedDataIsGivenUpAfterASecondLook() {
        behavior = { throw Damaged() }
        assertSame(Outcome.GiveUp, loader.attempt())
        assertEquals(2, calls)
    }

    @Test
    fun aSecondLookCanStillSucceed() {
        behavior = { if (calls == 1) throw Damaged() else "data" }
        assertTrue(loader.attempt() is Outcome.Loaded)
    }

    @Test
    fun endlessFailuresAreGivenUpEventually() {
        behavior = { throw IllegalStateException() }
        assertSame(Outcome.Unavailable, loader.attempt())
        time += StoreLoader.GIVE_UP_AFTER_MS
        assertSame(Outcome.GiveUp, loader.attempt())
    }
}
