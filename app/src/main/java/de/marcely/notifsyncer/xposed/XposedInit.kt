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
        logMsg(
            Log.INFO,
            "[SystemServerStarting]: Initializing Notification Spoofing hooks in system_server"
        )
        val classLoader = param.classLoader

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            logMsg(
                Log.WARN,
                "System server notification spoofing requires Android O (API 26) or higher"
            )
            return
        }

        registerAllHooks(classLoader)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun registerAllHooks(classLoader: ClassLoader) {
        registerHook(HookNotificationManagerService.construct(this, classLoader))
        registerHook(HookPackageManager.construct(this, classLoader))
        registerHook(HookApplicationPackageManager.construct(this, classLoader))
        registerHook(HookActivityManagerService.construct(this, classLoader))
        registerHook(HookActivityThread.construct(this, classLoader))
        registerHook(HookContextImpl.construct(this, classLoader))
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun registerHook(hook: AbstractXposedHook) {
        hook.hookAll()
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
