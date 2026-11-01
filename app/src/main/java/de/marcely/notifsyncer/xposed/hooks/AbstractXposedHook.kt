package de.marcely.notifsyncer.xposed.hooks

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import de.marcely.notifsyncer.xposed.XposedInit
import io.github.libxposed.api.XposedInterface.Hooker
import java.lang.reflect.Executable

@RequiresApi(Build.VERSION_CODES.O)
abstract class AbstractXposedHook(
    protected val init: XposedInit,
    protected val hookClass: Class<*>
) {

    companion object {

        @JvmStatic
        protected fun findClass(path: String, classLoader: ClassLoader): Class<*> =
            Class.forName(path, false, classLoader)
    }

    abstract fun hookAll()


    protected fun hookAllMethods(methodName: String, hooker: Hooker, minParams: Int = 0) {
        val methods = hookClass.declaredMethods.filter { it.name == methodName }
        var found = false

        for (method in methods) {
            try {
                if (method.parameterCount < minParams) continue

                val executable: Executable = method
                init.hook(executable).intercept(hooker)
                found = true
                logMsg(Log.DEBUG, "Hooked ${hookClass.name}#${method.name}")
            } catch (t: Throwable) {
                logMsg(Log.WARN, "Failed to hook ${hookClass.name}#$methodName: ${t.message}")
            }
        }

        if (!found)
            throw IllegalArgumentException("Didn't hook with any $methodName")
    }

    protected fun deoptimizeAllMethods(methodName: String, minParams: Int = 0) {
        val methods = hookClass.declaredMethods.filter { it.name == methodName }
        var found = false

        for (method in methods) {
            try {
                if (method.parameterCount < minParams) continue

                val executable: Executable = method
                init.deoptimize(executable)
                found = true
                logMsg(Log.DEBUG, "Deoptimized ${hookClass.name}#${method.name}")
            } catch (t: Throwable) {
                logMsg(Log.WARN, "Failed to deoptimize ${hookClass.name}#$methodName: ${t.message}")
            }
        }

        if (!found)
            throw IllegalArgumentException("Didn't deoptimize with any $methodName")
    }


    fun logMsg(priority: Int, msg: String, tr: Throwable? = null) {
        init.logMsg(priority, msg, tr)
    }
}