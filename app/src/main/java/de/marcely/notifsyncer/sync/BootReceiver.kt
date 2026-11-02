package de.marcely.notifsyncer.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.settings.SettingsManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Log.d("BootReceiver", "Device booted or package replaced (${intent.action})")
            val app = context.applicationContext as? MessengerApp ?: return
            if (app.settingsManager.autoStartMode != SettingsManager.AutoStartMode.MANUAL) {
                app.syncController.onNetworkChanged()
            }
        }
    }
}
