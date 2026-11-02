package de.marcely.notifsyncer.share

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.marcely.notifsyncer.MessengerApp

class DestinationSharingCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DestinationSharingManager.ACTION_CANCEL_DESTINATION_SHARING) {
            val app = context.applicationContext as MessengerApp
            app.destinationSharingManager.cancelAll()
        }
    }
}
