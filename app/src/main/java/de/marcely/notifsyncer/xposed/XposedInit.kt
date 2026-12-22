package de.marcely.notifsyncer.xposed

import android.app.ActivityThread
import android.app.INotificationManager
import android.app.NotificationManagerHidden
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.hooks.AbstractXposedHook
import de.marcely.notifsyncer.xposed.hooks.HookNotificationManagerService
import de.marcely.notifsyncer.xposed.hooks.HookPackageManager
import de.marcely.notifsyncer.xposed.hooks.HookActivityManagerService
import de.marcely.notifsyncer.xposed.hooks.HookActivityThread
import de.marcely.notifsyncer.xposed.hooks.HookApplicationPackageManager
import de.marcely.notifsyncer.xposed.hooks.HookContextImpl
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.Keep
@Suppress("unused")
class XposedInit : XposedModule() {

    companion object {
        private const val TAG = "NotifSyncer-Xposed"
    }

    val spoofedPackages = ConcurrentHashMap<String, SpoofedApp>()

    val systemContext: Context by lazy {
        ActivityThread.currentActivityThread().systemContext
    }
    val notifManagerService: INotificationManager by lazy {
        NotificationManagerHidden.getService()
    }
    val service: XposedService by lazy {
        XposedService(this)
    }


    override fun onModuleLoaded(param: ModuleLoadedParam) {
        logMsg(
            Log.INFO,
            "[ModuleLoaded]: Process=${param.processName}, isSystemServer=${param.isSystemServer}"
        )
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        if (!StealthMode.IS_AVAILABLE) {
            logMsg(Log.INFO, "[SystemServerStarting]: Stealth mode is not available, hooking nothing")
            return
        }
        logMsg(
            Log.INFO,
            "[SystemServerStarting]: Initializing Xposed hooks..."
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                registerAllHooks(param.classLoader)
            } catch (t: Throwable) {
                logMsg(Log.ERROR, "Failed to register Xposed hooks", t)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun registerAllHooks(classLoader: ClassLoader) {
        registerHook("NotificationManagerService") { HookNotificationManagerService.construct(this, classLoader) }
        registerHook("PackageManager") { HookPackageManager.construct(this, classLoader) }
        registerHook("ApplicationPackageManager") { HookApplicationPackageManager.construct(this, classLoader) }
        registerHook("ActivityManagerService") { HookActivityManagerService.construct(this, classLoader) }
        registerHook("ActivityThread") { HookActivityThread.construct(this, classLoader) }
        registerHook("ContextImpl") { HookContextImpl.construct(this, classLoader) }
    }

    /**
     * Each hook is constructed and installed in isolation: a class or method missing on this
     * Android build must only disable that one hook, not every hook registered after it.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun registerHook(name: String, factory: () -> AbstractXposedHook) {
        try {
            factory().hookAll()
        } catch (t: Throwable) {
            logMsg(Log.ERROR, "Failed to register $name hook", t)
        }
    }

    fun logMsg(priority: Int, tag: String, msg: String, tr: Throwable? = null) {
        when (priority) {
            Log.VERBOSE -> Log.v(tag, msg, tr)
            Log.DEBUG -> Log.d(tag, msg, tr)
            Log.INFO -> Log.i(tag, msg, tr)
            Log.WARN -> Log.w(tag, msg, tr)
            Log.ERROR -> Log.e(tag, msg, tr)
            else -> Log.i(tag, msg, tr)
        }
        try {
            if (tr != null) {
                super.log(priority, tag, msg, tr)
            } else {
                super.log(priority, tag, msg)
            }
        } catch (_: Throwable) {
            // Framework not attached or logging disabled
        }
    }


    fun logMsg(priority: Int, msg: String, tr: Throwable? = null) {
        logMsg(priority, TAG, msg, tr)
    }
}
