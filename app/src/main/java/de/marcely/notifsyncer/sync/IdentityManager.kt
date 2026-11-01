package de.marcely.notifsyncer.sync

import android.app.Notification
import android.content.Context
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.os.Build
import de.marcely.notifsyncer.SyncEvent

class IdentityManager(private val context: Context) {

    /*fun createIdentityShortcut(event: SyncEvent.NotificationAbsolute, icon: Icon?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return

        val shortcutManager = context.getSystemService(ShortcutManager::class.java) ?: return
        val shortcutId = getShortcutId(event)
        val label = event.extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: event.appName

        val shortcut = ShortcutInfo.Builder(context, shortcutId)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(icon ?: Icon.createWithResource(context, android.R.drawable.sym_def_app_icon))
            .setIntent(android.content.Intent(android.content.Intent.ACTION_MAIN).setPackage(context.packageName))
            .setLongLived(true)
            .build()

        try {
            shortcutManager.pushDynamicShortcut(shortcut)
        } catch (_: Throwable) {}
    }

    fun getShortcutId(event: SyncEvent.NotificationAbsolute): String {
        val title = event.title ?: ""
        val group = event.groupKey ?: ""
        val conversationKey = (title + group).hashCode().toString()

        return "shortcut_${event.packageName}_$conversationKey"
    }

    fun getShortcutId(packageName: String): String {
        return "shortcut_$packageName"
    }*/
}
