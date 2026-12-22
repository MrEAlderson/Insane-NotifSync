package de.marcely.notifsyncer.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeoutException

class RootShellTest {
    private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    @Test
    fun returnsTheOutput() {
        val command = if (isWindows) listOf("cmd", "/c", "echo hello") else listOf("sh", "-c", "echo hello")
        assertEquals("hello", RootShell.runCommand(command, 20_000).trim())
    }

    @Test
    fun aCommandThatHangsIsGivenUp() {
        val command = if (isWindows) listOf("ping", "-n", "30", "127.0.0.1") else listOf("sleep", "30")
        val started = System.nanoTime()
        try {
            RootShell.runCommand(command, 500)
            fail("Should have timed out")
        } catch (_: TimeoutException) {
        }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
    }
}
