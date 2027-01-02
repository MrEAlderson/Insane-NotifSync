package de.marcely.notifsyncer.utils

import android.content.Context
import android.content.pm.PackageManager

object HeadUnits {
    /** The main service of FYT (SYU) head units, such as the Dudu7. */
    private const val FYT_SERVICE = "com.syu.ms"

    fun isFyt(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(FYT_SERVICE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
