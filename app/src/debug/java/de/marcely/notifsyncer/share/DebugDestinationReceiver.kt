package de.marcely.notifsyncer.share

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import de.marcely.notifsyncer.MessengerApp

class DebugDestinationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_DEBUG_RECEIVE_DESTINATION) return

        val urlOrText = intent.getStringExtra("url")
            ?: intent.getStringExtra("text")
            ?: intent.dataString
            ?: return

        Log.i(TAG, "Received debug destination broadcast for: $urlOrText")
        val app = context.applicationContext as MessengerApp
        Toast.makeText(app, "Received shared destination: $urlOrText", Toast.LENGTH_LONG).show()
        app.destinationSharingManager.recordInHistory(urlOrText, "Debug")
        app.destinationSharingManager.openDestination(urlOrText)
    }

    companion object {
        private const val TAG = "DebugDestinationReceiver"
        const val ACTION_DEBUG_RECEIVE_DESTINATION = "de.marcely.notifsyncer.DEBUG_RECEIVE_DESTINATION"
    }
}
