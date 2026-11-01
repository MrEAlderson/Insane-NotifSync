package de.marcely.notifsyncer.xposed

import android.content.pm.ApplicationInfo

class SpoofedApp(
    val info: ApplicationInfo,
    val isInstalled: Boolean
)
