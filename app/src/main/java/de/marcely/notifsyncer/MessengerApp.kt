package de.marcely.notifsyncer

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.NsdManagerHelper
import de.marcely.notifsyncer.overlay.NotificationOverlayManager
import de.marcely.notifsyncer.security.SecurityManager
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.sync.SyncController
import kotlinx.coroutines.*
import java.util.UUID

class MessengerApp : Application() {
    companion object {
        @Volatile
        lateinit var instance: MessengerApp
            private set
    }

    val connectionManagerScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    val connectionManager by lazy { ConnectionManager(this) }
    val overlayManager by lazy { NotificationOverlayManager(this) }
    /** On-device speech models (download, storage, loaded recognizer). */
    val speechModelManager by lazy { de.marcely.notifsyncer.overlay.stt.SpeechModelManager(this) }
    /** Experimental car apps; created on first use, so it costs nothing while the feature is off. */
    private val carAppsManagerLazy = lazy { de.marcely.notifsyncer.carapps.CarAppsManager(this) }
    val carAppsManager by carAppsManagerLazy
    val isCarAppsManagerCreated: Boolean get() = carAppsManagerLazy.isInitialized()
    val locationHistory by lazy { de.marcely.notifsyncer.share.LocationHistory(this) }
    val destinationSharingManager by lazy { de.marcely.notifsyncer.share.DestinationSharingManager(this) }
    /** DriveBy-Auto's assistant actions, passed between the devices. */
    val assistantActionsManager by lazy { de.marcely.notifsyncer.assistant.AssistantActionsManager(this) }
    lateinit var nsdManagerHelper: NsdManagerHelper
    lateinit var securityManager: SecurityManager
    lateinit var settingsManager: SettingsManager
    lateinit var syncController: SyncController
    lateinit var deviceId: String
    var testDeviceId: String? = null
    val effectiveDeviceId: String get() = testDeviceId ?: deviceId

    var isAppInForeground: Boolean = false
        private set

    @SuppressLint("HardwareIds")
    override fun onCreate() {
        super.onCreate()
        instance = this

        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        val storedId = prefs.getString("device_id", null)

        deviceId = if (!storedId.isNullOrEmpty()) {
            storedId
        } else {
            val androidId = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: "android"
            val newId = "${androidId}_${UUID.randomUUID()}"
            prefs.edit().putString("device_id", newId).apply()
            newId
        }

        nsdManagerHelper = NsdManagerHelper(this)
        securityManager = SecurityManager(this)
        settingsManager = SettingsManager(this)
        syncController = SyncController(this)
        // Done after assignment (not inside SyncController's own init) so that any IO coroutine
        // this kicks off can safely reference app.syncController without racing its assignment.
        // Opening EncryptedSharedPreferences/Keystore and decrypting the device list is slow, so
        // warm that cache on IO first. onNetworkChanged() then starts sync on Main if the
        // auto-start setting allows it.
        connectionManagerScope.launch {
            withContext(Dispatchers.IO) { securityManager.getAuthorizedDevices() }
            syncController.onNetworkChanged()
        }
        destinationSharingManager.init()
        // Has to know before the first settings screen whether the feature has a use here.
        connectionManagerScope.launch {
            withContext(Dispatchers.IO) { securityManager.getAuthorizedDevices() }
            assistantActionsManager.start()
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
