package de.marcely.notifsyncer.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import de.marcely.notifsyncer.ui.MainActivity
import de.marcely.notifsyncer.utils.RootShell
import de.marcely.notifsyncer.utils.supervisedScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Receives the package installer's answer, and notices that this app was replaced. Syncing is
 * brought back by BootReceiver, after any kind of update.
 */
class UpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_INSTALL_STATUS -> onInstallStatus(context, intent)
            Intent.ACTION_MY_PACKAGE_REPLACED -> onUpdated(context.applicationContext)
        }
    }

    private fun onInstallStatus(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                try {
                    context.startActivity(confirm!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {
                    UpdateInstaller.report(InstallResult.Failed("Android's installer could not be opened."))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateInstaller.report(InstallResult.Cancelled)
            else -> {
                Log.w(TAG, "Update failed ($status): ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                UpdateInstaller.report(InstallResult.Failed(failureMessage(status)))
            }
        }
    }

    private fun onUpdated(context: Context) {
        val pending = goAsync()
        val work = scope.launch {
            // The APK is large, and of no more use.
            UpdateState.directory(context).deleteRecursively()
            // Only set by an update from within the app, not by one from Android Studio or a file manager.
            val requestedAt = UpdateState.relaunchRequestedAt(context)
            if (requestedAt == 0L) return@launch
            UpdateState.setRelaunchRequestedAt(context, 0L)
            if (System.currentTimeMillis() - requestedAt in 0..RELAUNCH_WINDOW_MS) reopen(context)
        }
        // Release the broadcast before the system's receiver timeout; the work keeps running.
        scope.launch {
            try {
                withTimeoutOrNull(RECEIVER_WAIT_MS) { work.join() }
            } finally {
                pending?.finish()
            }
        }
    }

    /** A background receiver may not open activities, but root may. */
    private fun reopen(context: Context) {
        try {
            RootShell.run("am start -n ${context.packageName}/${MainActivity::class.java.name}")
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't reopen the app after its update", e)
        }
    }

    private fun failureMessage(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
            "The update doesn't fit the installed app (for example a differently signed build)."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "There is not enough free storage."
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "The system blocked the installation."
        else -> "The update could not be installed."
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "de.marcely.notifsyncer.INSTALL_STATUS"
        private const val TAG = "UpdateReceiver"
        private const val RELAUNCH_WINDOW_MS = 10 * 60_000L
        private const val RECEIVER_WAIT_MS = 8_000L
        private val scope = supervisedScope(TAG, Dispatchers.IO)
    }
}
