package de.marcely.notifsyncer.update

import android.annotation.SuppressLint
import android.content.Context
import java.io.File

/** What has to outlive the app being replaced. Kept apart from the settings, so it's never exported. */
internal object UpdateState {
    private const val KEY_RELAUNCH = "relaunch_requested_at"

    private fun prefs(context: Context) = context.getSharedPreferences("update_state", Context.MODE_PRIVATE)

    /** When an update was started with the app open (epoch milliseconds), or 0. */
    fun relaunchRequestedAt(context: Context): Long = prefs(context).getLong(KEY_RELAUNCH, 0L)

    /** Blocks until it is on disk: the update may end this process at any moment. */
    @SuppressLint("ApplySharedPref", "UseKtx")
    fun setRelaunchRequestedAt(context: Context, time: Long) {
        prefs(context).edit().putLong(KEY_RELAUNCH, time).commit()
    }

    /** Where updates are downloaded to. */
    fun directory(context: Context) = File(context.externalCacheDir ?: context.cacheDir, "update")
}
