package de.marcely.notifsyncer.xposed.hooks

import android.annotation.SuppressLint
import android.app.ActivityThread
import android.app.ContextImpl
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.os.ServiceManager
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.XposedInit
import de.marcely.notifsyncer.xposed.XposedService
import io.github.libxposed.api.XposedInterface.Chain

// https://android.googlesource.com/platform/frameworks/base/+/4f868ed/services/core/java/com/android/server/am/ActivityManagerService.java
@RequiresApi(Build.VERSION_CODES.O)
class HookActivityManagerService(init: XposedInit, hookClass: Class<*>) : AbstractXposedHook(init, hookClass) {

    companion object {

        private const val CLASS_PATH = "com.android.server.am.ActivityManagerService"

        @SuppressLint("PrivateApi")
        @Throws(ClassNotFoundException::class)
        fun construct(init: XposedInit, classLoader: ClassLoader): HookActivityManagerService =
            HookActivityManagerService(init, findClass(CLASS_PATH, classLoader))
    }

    override fun hookAll() {
        hookAllMethods("finishBooting", this::finishBooting, minParams = 0)
    }

    // void finishBooting() {
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun finishBooting(chain: Chain): Any? {
        logMsg(Log.INFO, "ActivityManagerService#finishBooting")

        val systemContext = ActivityThread.currentActivityThread().systemContext as Context
        val filter = IntentFilter("de.marcely.notifsyncer.ACTION_REQUEST_BINDER")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val callingPackage = try {
                    val method = BroadcastReceiver::class.java.getDeclaredMethod("getSendingPackage")
                    method.isAccessible = true
                    method.invoke(this) as? String
                } catch (_: Exception) {
                    null
                }

                val callingUid = try {
                    val method = BroadcastReceiver::class.java.getDeclaredMethod("getSendingUid")
                    method.isAccessible = true
                    method.invoke(this) as? Int
                } catch (_: Exception) {
                    null
                }

                val pm = context.packageManager
                val packages = callingUid?.let { pm.getPackagesForUid(it) }

                val isAuthorized = callingPackage == HookActivityThread.OUR_PACKAGE_NAME ||
                        (packages != null && packages.contains(HookActivityThread.OUR_PACKAGE_NAME))

                if (!isAuthorized) {
                    Log.w("HookActivityManagerService", "Denied binder request from unauthorized broadcast sender (pkg=$callingPackage, uid=$callingUid)")
                    return
                }

                val extras = getResultExtras(true)
                extras.putBinder("service_binder", init.service)
                setResultExtras(extras)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            systemContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            systemContext.registerReceiver(receiver, filter)
        }

        return chain.proceed()
    }
}