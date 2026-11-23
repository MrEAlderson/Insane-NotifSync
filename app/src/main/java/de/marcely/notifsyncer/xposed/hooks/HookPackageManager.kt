package de.marcely.notifsyncer.xposed.hooks

import android.annotation.SuppressLint
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.XposedInit
import io.github.libxposed.api.XposedInterface.Chain

// https://android.googlesource.com/platform/frameworks/base/+/refs/heads/master/core/java/android/content/pm/PackageManager.java
@RequiresApi(Build.VERSION_CODES.O)
class HookPackageManager(init: XposedInit, hookClass: Class<*>) : AbstractXposedHook(init, hookClass) {

    companion object {

        private const val CLASS_PATH = "android.content.pm.PackageManager"

        @SuppressLint("PrivateApi")
        @Throws(ClassNotFoundException::class)
        fun construct(init: XposedInit, classLoader: ClassLoader): HookPackageManager =
            HookPackageManager(init, findClass(CLASS_PATH, classLoader))
    }

    override fun hookAll() {
        hookAllMethods("getApplicationInfoAsUserCached", this::getApplicationInfoAsUserCached, minParams = 1)
        //hookAllMethods("getApplicationInfo", this::getApplicationInfo, minParams = 1)
        //hookAllMethods("getPackageUid", this::getPackageUid, minParams = 1)
    }

    // static ApplicationInfo getApplicationInfoAsUserCached(String packageName, @ApplicationInfoFlagsBits long flags, int userId)
    private fun getApplicationInfoAsUserCached(chain: Chain): Any? {
        val pkgName = chain.args[0] as? String
        // Only answer for spoofed packages; everything else must go to the real implementation
        // (returning null here would make every other package look uninstalled to system_server).
        val spoofed = if (pkgName != null) init.spoofedPackages[pkgName]?.info else null
        return spoofed ?: chain.proceed()
    }

    /*private fun getApplicationInfo(chain: Chain): Any? {

        val pkgName = chain.args[0] as? String

        return if (pkgName != null) init.spoofedPackages[pkgName]?.info else chain.proceed()
    }*/

    /*private fun getPackageUid(chain: Chain): Any? {

        val pkgName = chain.args[0] as? String

        return if (pkgName != null) init.spoofedPackages[pkgName]?.info?.uid else chain.proceed()
    }*/
}
