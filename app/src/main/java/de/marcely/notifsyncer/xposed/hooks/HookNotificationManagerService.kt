package de.marcely.notifsyncer.xposed.hooks

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.XposedInit
import io.github.libxposed.api.XposedInterface.Chain

// https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/notification/NotificationManagerService.java
@RequiresApi(Build.VERSION_CODES.O)
class HookNotificationManagerService(init: XposedInit, hookClass: Class<*>) : AbstractXposedHook(init, hookClass) {

    companion object {

        private const val CLASS_PATH = "com.android.server.notification.NotificationManagerService"

        @SuppressLint("PrivateApi")
        @Throws(ClassNotFoundException::class)
        fun construct(init: XposedInit, classLoader: ClassLoader): HookNotificationManagerService =
            HookNotificationManagerService(init, findClass(CLASS_PATH, classLoader))
    }

    override fun hookAll() {
        hookAllMethods("resolveNotificationUid", this::resolveNotificationUid, minParams = 4)
        hookAllMethods("checkCallerIsSameApp", this::checkCallerIsSameApp, minParams = 3)
    }

    // int resolveNotificationUid(String callingPkg, String targetPkg, int callingUid, int userId)
    private fun resolveNotificationUid(chain: Chain): Any? {
        logMsg(Log.INFO, "NotificationManagerService#resolveNotificationUid")

        val callingPkg = chain.args[0] as? String
        val callingUid = chain.args[2] as Int

        return if (init.spoofedPackages.containsKey(callingPkg))
            callingUid
        else
            chain.proceed()
    }

    // private void checkCallerIsSameApp(String pkg, int uid, int userId) {
    private fun checkCallerIsSameApp(chain: Chain): Any? {
        logMsg(Log.INFO, "NotificationManagerService#checkCallerIsSameApp ${chain.args}")

        val pkg = chain.args[0] as? String
        if (pkg != null && init.spoofedPackages.containsKey(pkg)) {
            return null
        }

        return chain.proceed()
    }
}
