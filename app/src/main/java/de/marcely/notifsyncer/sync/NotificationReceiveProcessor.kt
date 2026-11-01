package de.marcely.notifsyncer.sync

import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.network.notification.NotificationsContainer

class NotificationReceiveProcessor(private val service: MessengerSyncService) {

    private val notifications = NotificationsContainer()

    fun handle(event: SyncEvent.NotificationAbsolute) {
        // remove old one if it still exists
        remove(event.packageName, event.notificationId)

        // create notification cache state
        val notifState = notifications.getOrCreate(
            event.packageName,
            event.notificationId,
            { event.branding })
        notifState.props.addAll(event.props)

        // show it
        //service.identityManager.createIdentityShortcut(event, event.branding.icon)
        //val shortcutId = service.identityManager.getShortcutId(event)
        val shortcutId = "penis uwu"

        service.renderer.renderAndPost(notifState, service.notificationManager)
        (service.application as? de.marcely.notifsyncer.MessengerApp)?.overlayManager?.onRemoteNotificationUpdated(notifState)
    }

    fun handle(event: SyncEvent.NotificationDelta) {
        if (event.additions.isEmpty() || event.changes.isEmpty() || event.removals.isEmpty()) {
            Log.w("SyncService", ">>> Received delta for ${event.packageName} | ${event.notificationId} | NO CHANGES")
            return
        }

        val notifState = notifications.get(event.packageName, event.notificationId)

        if (notifState == null) {
            Log.w("SyncService", ">>> Received delta for ${event.packageName} | ${event.notificationId} | NOT FOUND")
            return
        }

        val shortcutId = "penis uwu"//identityManager.getShortcutId(updated)

        // merge delta with our state
        //->add
        notifState.props.addAll(event.additions)
        //->remove
        event.removals.forEach(notifState.props::remove)
        //->change
        for (change in event.changes) {
            val typeDelta = change.type.type.getDelta()

            notifState.props.computeIfPresent(change.type) { _, value ->
                typeDelta.merge(value, change.deltaValue)
            }
        }

        service.renderer.renderAndPost(notifState, service.notificationManager, isUpdate = true)
        (service.application as? de.marcely.notifsyncer.MessengerApp)?.overlayManager?.onRemoteNotificationUpdated(notifState)
    }

    fun remove(pkgName: String, notificationId: Int) {
        notifications.remove(pkgName, notificationId) ?: return

        service.renderer.cancel(notificationId)
        service.notificationManager.cancel(notificationId)
        (service.application as? de.marcely.notifsyncer.MessengerApp)?.overlayManager?.onRemoteNotificationRemoved(pkgName, notificationId)
    }

    fun removeAll() =
        notifications.getAll().forEach { remove(it.branding.pkgName, it.id) }

    fun contains(pkgName: String, notificationId: Int) =
        notifications.contains(pkgName, notificationId)

    fun contains(n: StatusBarNotification) =
        notifications.contains(n.packageName, n.id)
}