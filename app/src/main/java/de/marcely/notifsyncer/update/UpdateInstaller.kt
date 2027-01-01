package de.marcely.notifsyncer.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import de.marcely.notifsyncer.BuildConfig
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.utils.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeoutException

/** What became of an install that went through Android's package installer. */
sealed interface InstallResult {
    /** The user closed Android's confirmation. */
    data object Cancelled : InstallResult
    data class Failed(@androidx.annotation.StringRes val message: Int) : InstallResult
}

/** Downloads a release and installs it over this app. A successful install ends this process. */
interface UpdateInstaller {
    /** Android only lets apps the user has allowed open its installer. Not needed with root. */
    suspend fun canInstall(): Boolean

    /** Returns the verified APK, reusing an earlier complete download of the same release. */
    suspend fun download(release: AppRelease, onProgress: (Float) -> Unit): File

    /**
     * With root the update installs silently. Otherwise (or if that fails) Android's installer takes
     * over and reports to [results]; the user may have to confirm there.
     */
    suspend fun install(apk: File, version: String)

    companion object {
        private val _results = MutableSharedFlow<InstallResult>(extraBufferCapacity = 4)
        val results: SharedFlow<InstallResult> = _results.asSharedFlow()

        internal fun report(result: InstallResult) {
            _results.tryEmit(result)
        }
    }
}

class AndroidUpdateInstaller(private val app: MessengerApp) : UpdateInstaller {

    override suspend fun canInstall(): Boolean = withContext(Dispatchers.IO) {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls() || hasRoot()
    }

    /** May show the root manager's question. Fails at once on devices without root. */
    private fun hasRoot(): Boolean = try {
        "uid=0" in RootShell.run("id")
    } catch (_: IOException) {
        false
    }

    override suspend fun download(release: AppRelease, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        // Android itself rejects an APK that isn't signed with the key of the installed app.
        val directory = UpdateState.directory(app)
        directory.mkdirs()
        val version = release.version.filter { it.isLetterOrDigit() || it == '.' }
        val target = File(directory, "InsaneNotifSync-$version-${BuildConfig.FLAVOR}.apk")
        directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
        if (target.isFile && isValid(target, release)) return@withContext target

        val partial = File(directory, target.name + ".part")
        val connection = URL(release.apkUrl).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "InsaneNotifSync")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("HTTP ${connection.responseCode}")
            }
            val total = release.apkSize.takeIf { it > 0 } ?: connection.contentLengthLong
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    while (true) {
                        ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
        } catch (e: Exception) {
            // Cancelled ones too: it is large, and can't be continued.
            partial.delete()
            throw e
        } finally {
            connection.disconnect()
        }
        if (!partial.renameTo(target) || !isValid(target, release)) {
            target.delete()
            throw IOException("The downloaded file is damaged")
        }
        target
    }

    private fun isValid(apk: File, release: AppRelease): Boolean {
        if (release.apkSize > 0 && apk.length() != release.apkSize) return false
        val expected = release.apkSha256
        if (expected != null) {
            val digest = MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != expected) return false
        }
        return app.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName == app.packageName
    }

    override suspend fun install(apk: File, version: String) = withContext(Dispatchers.IO) {
        Log.w(TAG, "Installing update $version")
        if (hasRoot() && installAsRoot(apk)) return@withContext
        installWithPackageInstaller(apk)
    }

    /** False if the package manager refused it. */
    private fun installAsRoot(apk: File): Boolean {
        // Only reopen afterwards if the user is looking at the app right now.
        UpdateState.setRelaunchRequestedAt(app, if (app.isAppInForeground) System.currentTimeMillis() else 0L)
        val path = "'" + apk.absolutePath.replace("'", "'\\''") + "'"
        val output = try {
            // Piped, because the package manager itself may not open files of an app.
            RootShell.run("cat $path | pm install -r -S ${apk.length()}", INSTALL_TIMEOUT_MS)
        } catch (e: IOException) {
            // It may still be at it, and must not be joined by a second install.
            if (e.cause is TimeoutException) throw e
            e.toString()
        }
        // Normally not reached: replacing the app kills this process.
        if ("Success" in output) return true
        Log.w(TAG, "Installing as root failed: ${output.trim()}")
        UpdateState.setRelaunchRequestedAt(app, 0L)
        return false
    }

    private fun installWithPackageInstaller(apk: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        // Android 12+ skips the confirmation when an app updates itself and installed itself before.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("update.apk", 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                val intent = Intent(app, UpdateReceiver::class.java).setAction(UpdateReceiver.ACTION_INSTALL_STATUS)
                // Mutable: the system adds the status to it. The intent is explicit.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val status = PendingIntent.getBroadcast(
                    app, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable
                )
                session.commit(status.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    private companion object {
        const val TAG = "UpdateInstaller"
        const val TIMEOUT_MS = 15_000
        const val INSTALL_TIMEOUT_MS = 5 * 60_000L
    }
}
