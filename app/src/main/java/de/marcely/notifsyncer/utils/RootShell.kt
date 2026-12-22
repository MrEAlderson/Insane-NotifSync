package de.marcely.notifsyncer.utils

import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/** Runs commands as root. Blocks: not on the main thread. */
object RootShell {
    /** Long enough to answer the root manager's question. */
    private const val TIMEOUT_MS = 20_000L
    /** After no answer, further commands fail at once for this long: each would wait just as long. */
    private const val PAUSE_MS = 60_000L

    @Volatile private var pausedUntil = 0L

    /**
     * The command's output. Throws IOException if there is no root, or no answer in time (then
     * caused by a TimeoutException; the command may still be running).
     */
    fun run(command: String, timeoutMs: Long = TIMEOUT_MS): String {
        if (SystemClock.elapsedRealtime() < pausedUntil) throw IOException("su didn't answer a moment ago")
        return try {
            runCommand(listOf("su", "-c", command), timeoutMs)
        } catch (e: TimeoutException) {
            pausedUntil = SystemClock.elapsedRealtime() + PAUSE_MS
            throw IOException("su didn't answer", e)
        }
    }

    /** Output (and errors) of [command]; TimeoutException if it doesn't end within [timeoutMs]. */
    internal fun runCommand(command: List<String>, timeoutMs: Long): String {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        try { process.outputStream.close() } catch (_: IOException) {}
        val output = StringBuffer()
        // Read elsewhere: reading only ends when the command does, however long that takes.
        val reader = thread(name = "command-output", isDaemon = true) {
            try {
                process.inputStream.reader().use { input ->
                    val buffer = CharArray(8 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.append(buffer, 0, n)
                    }
                }
            } catch (_: IOException) {
                // Ended below.
            }
        }
        reader.join(timeoutMs)
        if (reader.isAlive) {
            process.destroy()
            throw TimeoutException("${command.first()} is still running after $timeoutMs ms")
        }
        return output.toString()
    }
}
