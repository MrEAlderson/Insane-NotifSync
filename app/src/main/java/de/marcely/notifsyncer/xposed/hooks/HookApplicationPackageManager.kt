package de.marcely.notifsyncer.xposed.hooks

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.XposedInit
import io.github.libxposed.api.XposedInterface.Chain

// https://android.googlesource.com/platform/frameworks/base/+/refs/heads/master/core/java/android/content/pm/PackageManager.java
@RequiresApi(Build.VERSION_CODES.O)
class HookApplicationPackageManager(init: XposedInit, hookClass: Class<*>) : AbstractXposedHook(init, hookClass) {

    companion object {

        private const val CLASS_PATH = "android.app.ApplicationPackageManager"

        @SuppressLint("PrivateApi")
        @Throws(ClassNotFoundException::class)
        fun construct(init: XposedInit, classLoader: ClassLoader): HookApplicationPackageManager =
            HookApplicationPackageManager(init, findClass(CLASS_PATH, classLoader))
    }

    override fun hookAll() {
        //hookAllMethods("getApplicationInfoAsUser", this::getApplicationInfoAsUser, minParams = 1)
        deoptimizeAllMethods("getApplicationInfoAsUser", minParams = 1)
        hookAllMethods("getApplicationLabel", this::getApplicationLabel, minParams = 1)
    }

    // ApplicationInfo getApplicationInfoAsUser(String packageName, ApplicationInfoFlags flags, int userId)
    private fun getApplicationInfoAsUser(chain: Chain): Any? {
        logMsg(Log.INFO, "ApplicationPackageManager#getApplicationInfoAsUser")

        val pkgName = chain.args[0] as? String
        val spoof = if (pkgName != null) init.spoofedPackages[pkgName] else null

        return spoof?.info ?: chain.proceed()
    }

    private fun getApplicationLabel(chain: Chain): Any? {
        logMsg(Log.INFO, "ApplicationPackageManager#getApplicationLabel")

        val appInfo = chain.args[0] as? ApplicationInfo

        if (appInfo != null) {
            val spoof = init.spoofedPackages[appInfo.packageName]

            if (spoof != null)
                return spoof.info.nonLocalizedLabel ?: spoof.info.name
        }

        return chain.proceed()
    }
}
