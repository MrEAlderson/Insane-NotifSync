package de.marcely.notifsyncer.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import de.marcely.notifsyncer.R

object SystemScreens {
    /**
     * Opens Android's screen for "Display over other apps". Head units often lack it, so the ones
     * closest to it are tried next, and without any of them the user is told what to do.
     */
    fun openOverlayPermission(context: Context) {
        val app = Uri.parse("package:${context.packageName}")
        val screens = listOf(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app),
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
        )
        for (intent in screens) {
            try {
                if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (e: Exception) {
                Log.w("SystemScreens", "No screen for ${intent.action}", e)
            }
        }
        Toast.makeText(
            context,
            context.getString(R.string.overlay_permission_no_screen, "adb shell appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow"),
            Toast.LENGTH_LONG
        ).show()
    }
}
