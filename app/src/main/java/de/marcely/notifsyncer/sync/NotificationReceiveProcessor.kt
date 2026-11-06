package de.marcely.notifsyncer.sync

import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.notification.NotificationsContainer

class NotificationReceiveProcessor(private val service: MessengerSyncService) {

    private val notifications = NotificationsContainer()

    fun handle(event: NetPacket.NotificationAbsolute) {
        // remove old one if it still exists
        remove(event.packageName, event.notificationId)

        // create notification cache state
        val notifState = notifications.getOrCreate(
            event.packageName,
            event.notificationId,
            { event.branding }
        )
        notifState.channelId = event.channelId
        notifState.props.addAll(event.props)

        val app = service.application as? de.marcely.notifsyncer.MessengerApp
        if (app?.settingsManager?.showNotifications == true) {
            service.renderer.renderAndPost(notifState, service.notificationManager)
        }
        app?.overlayManager?.onRemoteNotificationUpdated(notifState)
    }

    fun handle(event: NetPacket.NotificationDelta) {
        if (event.additions.isEmpty() && event.changes.isEmpty() && event.removals.isEmpty()) {
            Log.w("SyncService", ">>> Received delta for ${event.packageName} | ${event.notificationId} | NO CHANGES")
            return
        }

        val notifState = notifications.get(event.packageName, event.notificationId)

        if (notifState == null) {
            Log.w("SyncService", ">>> Received delta for ${event.packageName} | ${event.notificationId} | NOT FOUND - Requesting re-sync")
            (service.application as? de.marcely.notifsyncer.MessengerApp)?.connectionManager?.sendEvent(NetPacket.RequestAll)
            return
        }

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

        val app = service.application as? de.marcely.notifsyncer.MessengerApp
        if (app?.settingsManager?.showNotifications == true) {
            service.renderer.renderAndPost(notifState, service.notificationManager, isUpdate = true)
        }
        app?.overlayManager?.onRemoteNotificationUpdated(notifState)
    }

    fun cancelSystemNotifications() {
        notifications.getAll().forEach { notifState ->
            service.renderer.cancel(notifState.id)
            service.notificationManager.cancel(notifState.id)
        }
    }

    fun postSystemNotifications() {
        val app = service.application as? de.marcely.notifsyncer.MessengerApp
        if (app?.settingsManager?.showNotifications != true) return
        notifications.getAll().forEach { notifState ->
            service.renderer.renderAndPost(notifState, service.notificationManager, isUpdate = true)
        }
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

    fun contains(n: StatusBarNotification): Boolean {
        val extras = n.notification.extras
        if (extras != null && (extras.getBoolean("de.marcely.notifsyncer.IS_MIRRORED", false) || extras.getBoolean(MirrorRenderer.EXTRA_IS_MIRRORED, false))) {
            return true
        }
        return notifications.contains(n.packageName, n.id)
    }
}