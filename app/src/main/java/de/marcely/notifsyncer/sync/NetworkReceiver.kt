package de.marcely.notifsyncer.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager

class NetworkReceiver(private val syncController: SyncController) : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == WifiManager.NETWORK_STATE_CHANGED_ACTION || 
            action == "android.net.wifi.WIFI_AP_STATE_CHANGED") {
            syncController.onWifiOrHotspotSwitched()
        }
    }
}
