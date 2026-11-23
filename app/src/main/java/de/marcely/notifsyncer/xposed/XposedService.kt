package de.marcely.notifsyncer.xposed

import android.app.Notification
import android.app.NotificationChannel
import android.content.ContextHidden
import android.content.pm.ApplicationInfo
import android.content.pm.ApplicationInfoHidden
import android.content.pm.ParceledListSlice
import android.util.Log
import de.marcely.notifsyncer.ISystemService
import dev.rikka.tools.refine.Refine

class XposedService(
    private val init: XposedInit
) : ISystemService.Stub() {

    override fun publishNotification(
        notification: Notification,
        notificationId: Int,
        channel: NotificationChannel,
        pkgName: String,
        appName: String
    ) {

        val spoof = getOrInitSpoofedApp(pkgName, appName)

        // Create channel with app's original package name
        init.notifManagerService.createNotificationChannels(
            pkgName,
            ParceledListSlice(listOf(channel))
        )

        // Inject our fake app-info
        notification.extras.putParcelable("android.appInfo", spoof.info)
        notification.extras.putCharSequence("android.substName", appName)

        // Dispatch notification as system's user
        init.notifManagerService.enqueueNotificationWithTag(
            pkgName,
            pkgName,
            null,
            notificationId,
            notification,
            Refine.unsafeCast<ContextHidden>(init.systemContext).userId
        )

        logMsg(Log.DEBUG, "Dispatched notification for $appName")
    }

    fun getOrInitSpoofedApp(pkgName: String, appName: String): SpoofedApp {
        val existing = init.spoofedPackages[pkgName]

        if (existing != null)
            return existing

        val isInstalled = try {
            init.systemContext.packageManager.getApplicationInfo(pkgName, 0)
            true
        } catch (_: Exception) {
            false
        }

        // construct fake AppInfo
        val info = ApplicationInfo().apply {
            packageName = pkgName
            processName = pkgName
            name = appName
            nonLocalizedLabel = appName
            //uid = fakeUid
            //flags = ApplicationInfo.FLAG_INSTALLED
            sourceDir = "/dev/null" // important, otherwise the device crashes
            nativeLibraryDir = "/dev/null" // important, otherwise the device crashes
        }
        val infoHidden = Refine.unsafeCast<ApplicationInfoHidden>(info)
        // fix errors
        infoHidden.setCodePath("/dev/null")
        infoHidden.setResourcePath("/dev/null")
        infoHidden.setBaseCodePath("/dev/null")
        infoHidden.setBaseResourcePath("/dev/null")

        // register
        val spoof = SpoofedApp(info, isInstalled)
        init.spoofedPackages[pkgName] = spoof

        return spoof
    }

    fun logMsg(priority: Int, msg: String, tr: Throwable? = null) {
        init.logMsg(priority, msg, tr)
    }
}
