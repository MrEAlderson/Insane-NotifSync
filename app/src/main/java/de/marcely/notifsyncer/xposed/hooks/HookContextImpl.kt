package de.marcely.notifsyncer.xposed.hooks

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.XposedInit
import io.github.libxposed.api.XposedInterface.Chain

// https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/app/ContextImpl.java
@RequiresApi(Build.VERSION_CODES.O)
class HookContextImpl(init: XposedInit, hookClass: Class<*>) : AbstractXposedHook(init, hookClass) {

    companion object {

        private const val CLASS_PATH = "android.app.ContextImpl"
        const val OUR_PACKAGE_NAME = "de.marcely.notifsyncer"

        @SuppressLint("PrivateApi")
        @Throws(ClassNotFoundException::class)
        fun construct(init: XposedInit, classLoader: ClassLoader): HookContextImpl =
            HookContextImpl(init, findClass(CLASS_PATH, classLoader))
    }

    private val ourApplicationInfo: ApplicationInfo by lazy {
        init.systemContext.packageManager.getApplicationInfo(OUR_PACKAGE_NAME, 0)
    }

    override fun hookAll() {
        hookAllMethods("createApplicationContext", this::createApplicationContext, minParams = 2)
    }

    private fun createApplicationContext(chain: Chain): Any? {
        logMsg(Log.INFO, "ContextImpl#createApplicationContext")

        val appInfo = chain.args[0] as? ApplicationInfo
        val spoof = if (appInfo != null) init.spoofedPackages[appInfo.packageName] else null

        if (spoof != null && !spoof.isInstalled) {
            return proceedWithOurPackage(chain)
        }

        return try {
            chain.proceed()
        } catch (t: Throwable) {
            logMsg(Log.WARN, "ContextImpl#createApplicationContext failed for ${appInfo?.packageName} (app got uninstalled?), falling back to our package", t)
            proceedWithOurPackage(chain)
        }
    }

    private fun proceedWithOurPackage(chain: Chain): Any? {
        val newArgs = chain.args.toTypedArray()
        newArgs[0] = ourApplicationInfo
        return chain.proceed(newArgs)
    }
}
