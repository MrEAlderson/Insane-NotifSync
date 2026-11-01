package de.marcely.notifsyncer.xposed.hooks

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.XposedInit
import io.github.libxposed.api.XposedInterface.Chain

// https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/app/ActivityThread.java
@RequiresApi(Build.VERSION_CODES.O)
class HookActivityThread(init: XposedInit, hookClass: Class<*>) : AbstractXposedHook(init, hookClass) {

    companion object {

        private const val CLASS_PATH = "android.app.ActivityThread"
        const val OUR_PACKAGE_NAME = "de.marcely.notifsyncer"

        @SuppressLint("PrivateApi")
        @Throws(ClassNotFoundException::class)
        fun construct(init: XposedInit, classLoader: ClassLoader): HookActivityThread =
            HookActivityThread(init, findClass(CLASS_PATH, classLoader))
    }

    private val ourApplicationInfo: ApplicationInfo by lazy {
        init.systemContext.packageManager.getApplicationInfo(OUR_PACKAGE_NAME, 0)
    }

    override fun hookAll() {
        hookAllMethods("getPackageInfo", this::getPackageInfo, minParams = 3)
    }

    // Otherwise the device crashes
    // NullPointerException: Attempt to invoke virtual method 'boolean java.lang.String.equals(java.lang.Object)' on a null object reference
    //   at android.app.LoadedApk.makePaths(LoadedApk.java:510)
    // LoadedApk getPackageInfo(String packageName, CompatibilityInfo compatInfo, int flags) {
    // LoadedApk getPackageInfo(ApplicationInfo aInfo, CompatibilityInfo compatInfo, int flags) {
    private fun getPackageInfo(chain: Chain): Any? {
        logMsg(Log.INFO, "ActivityThread#getPackageInfo")

        // first param may either be pkg: String, or ApplicationInfo
        val arg0 = chain.args[0]
        val pkgName = when (arg0) {
            is String -> arg0
            is ApplicationInfo -> arg0.packageName
            else -> null
        }

        val spoofed = if (pkgName != null) init.spoofedPackages[pkgName] else null

        if (spoofed == null)
            return chain.proceed()

        // pass our ActivityThread if the spoofed app doesn't exist/isn't installed
        if (!spoofed.isInstalled)
            return proceedWithOurPackage(chain, arg0)

        return try {
            chain.proceed()
        } catch (e: Throwable) {
            Log.e("HookActivityThread", "Catched severe error, the device could've crashed! Did the app got uninstalled?", e)
            proceedWithOurPackage(chain, arg0)
        }
    }

    private fun proceedWithOurPackage(chain: Chain, arg0: Any?): Any? {
        val newArgs = chain.args.toTypedArray()
        if (arg0 is String) {
            newArgs[0] = OUR_PACKAGE_NAME
            return chain.proceed(newArgs)
        } else if (arg0 is ApplicationInfo) {
            newArgs[0] = ourApplicationInfo
            return chain.proceed(newArgs)
        }
        return chain.proceed()
    }
}
