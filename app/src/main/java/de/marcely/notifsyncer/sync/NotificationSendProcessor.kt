package de.marcely.notifsyncer.sync

import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.network.notification.AppBranding
import de.marcely.notifsyncer.network.notification.NotificationPropDelta
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.network.notification.NotificationPropsContainer
import de.marcely.notifsyncer.network.notification.NotificationsContainer

class NotificationSendProcessor(private val context: Context) {

    private val notifications = NotificationsContainer()


    fun reset() {
        notifications.clear()
    }

    @Synchronized
    fun compute(sbn: StatusBarNotification): SyncEvent? {
        val notifState = notifications.getOrCreate(
            sbn.packageName,
            sbn.id,
            { AppBranding.from(sbn.packageName, context) })

        val current = notifState.props
        val isNew = current.isEmpty()
        val old = NotificationPropsContainer(notifState.props) // copy
        readPropsInto(sbn, current)

        return if (isNew)
            constructAbsolute(sbn, notifState)
        else
            constructDelta(notifState, old)
    }

    private fun readPropsInto(sbn: StatusBarNotification, container: NotificationPropsContainer) {
        container.clear()

        for (prop in NotificationProperty.ALL)
            prop.serializeInto(sbn, container)
    }

    @Suppress("UNCHECKED_CAST")
    private fun constructAbsolute(sbn: StatusBarNotification, state: NotificationsContainer.NotificationState): SyncEvent.NotificationAbsolute {
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sbn.notification.channelId ?: "default"
        } else "default"

        Log.i("SyncService", ">>> SENDING NEW: ${sbn.packageName} | Title: ${state.branding.name}")
        return SyncEvent.NotificationAbsolute(
            packageName = sbn.packageName,
            notificationId = sbn.id,
            branding = state.branding,
            channelId = channelId,
            props = state.props.asCollection()
        )
    }

    private fun constructDelta(state: NotificationsContainer.NotificationState, old: NotificationPropsContainer): SyncEvent.NotificationDelta? {
        // additions/changes
        val additions = mutableListOf<NotificationPropValue<Any>>()
        val changes = mutableListOf<NotificationPropDelta<Any>>()
        val removals = old.asCollection()
            .map { it.type }
            .filter { !state.props.contains(it) }

        state.props.asCollection().forEach { curr ->
            val type = curr.type
            val prev = old[type]

            if (prev == null) {
                Log.i("SyncService", "-ADD: ${curr.type.name}: Before=${prev ?: "null"}, After=${curr.value}")
                additions.add(curr)
                return@forEach
            }

            val delta = type.type.getDelta().computeDelta(prev, curr.value)

            if (delta != null) {
                Log.i("SyncService", "-CHANGE: ${curr.type.name}: Before=${prev}, After=${curr.value}")
                changes.add(NotificationPropDelta(type, delta))
            }
        }

        return if (additions.isNotEmpty() || changes.isNotEmpty() || removals.isNotEmpty()) {
            Log.i("SyncService", ">>> SENDING DELTA: ${state.branding.pkgName} | Add:${additions.size} Change:${changes.size} Remove:${removals.size}")

            SyncEvent.NotificationDelta(
                state.branding.pkgName,
                state.id,
                additions,
                changes,
                removals
            )
        } else null
    }

    private fun isBundleEqualExceptPos(b1: android.os.Bundle?, b2: android.os.Bundle?): Boolean {
        if (b1 == null || b2 == null) return b1 == b2
        val keys1 = b1.keySet().filter { it != "notifsyncer.media_position" }
        val keys2 = b2.keySet().filter { it != "notifsyncer.media_position" }
        if (keys1.size != keys2.size) return false
        for (key in keys1) {
            if (b1.get(key) != b2.get(key)) return false
        }
        return true
    }
}
