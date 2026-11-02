package de.marcely.notifsyncer

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.NsdHelper
import de.marcely.notifsyncer.overlay.NotificationOverlayManager
import de.marcely.notifsyncer.security.SecurityManager
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.sync.SyncController
import kotlinx.coroutines.*
import java.util.UUID

class MessengerApp : Application() {
    val connectionManagerScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    val connectionManager by lazy { ConnectionManager(this) }
    val overlayManager by lazy { NotificationOverlayManager(this) }
    val destinationSharingManager by lazy { de.marcely.notifsyncer.share.DestinationSharingManager(this) }
    lateinit var nsdHelper: NsdHelper
    lateinit var securityManager: SecurityManager
    lateinit var settingsManager: SettingsManager
    lateinit var syncController: SyncController
    lateinit var deviceId: String

    var isAppInForeground: Boolean = false
        private set

    override fun onCreate() {
        super.onCreate()
        nsdHelper = NsdHelper(this)
        securityManager = SecurityManager(this)
        settingsManager = SettingsManager(this)
        syncController = SyncController(this)
        destinationSharingManager.init()

        try {
            val intent = android.content.Intent(this, de.marcely.notifsyncer.sync.MessengerSyncService::class.java)
            startService(intent)
        } catch (e: Exception) {
            Log.e("MessengerApp", "Failed to start MessengerSyncService", e)
        }

        if (settingsManager.overlayEnabled && android.provider.Settings.canDrawOverlays(this)) {
            try {
                val intent = android.content.Intent(this, de.marcely.notifsyncer.overlay.NotificationOverlayService::class.java)
                startService(intent)
            } catch (e: Exception) {
                Log.e("MessengerApp", "Failed to start NotificationOverlayService", e)
            }
        }

        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        deviceId = prefs.getString("device_id", null) ?: run {
            val id = UUID.randomUUID().toString()
            prefs.edit().putString("device_id", id).apply()
            id
        }

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var activeActivities = 0
            override fun onActivityStarted(activity: Activity) {
                activeActivities++
                isAppInForeground = true
                if (settingsManager.overlayEnabled && android.provider.Settings.canDrawOverlays(activity)) {
                    try {
                        val intent = android.content.Intent(activity, de.marcely.notifsyncer.overlay.NotificationOverlayService::class.java)
                        activity.startService(intent)
                    } catch (e: Exception) {
                        Log.e("MessengerApp", "Failed to start NotificationOverlayService", e)
                    }
                }
            }
            override fun onActivityStopped(activity: Activity) {
                activeActivities--
                if (activeActivities == 0) isAppInForeground = false
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}
