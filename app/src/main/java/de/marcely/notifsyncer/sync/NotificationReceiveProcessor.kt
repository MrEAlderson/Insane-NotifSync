package de.marcely.notifsyncer.sync

import android.util.Log
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.notification.NotificationsContainer
import de.marcely.notifsyncer.network.notification.tolerating

class NotificationReceiveProcessor(private val service: MessengerSyncService) {

    private val notifications = NotificationsContainer()

    fun handle(event: NetPacket.NotificationAbsolute) {
        // create or update notification cache state
        val notifState = notifications.getOrCreate(
            event.packageName,
            event.notificationId,
            { event.branding }
        )
        notifState.channelId = event.channelId
        notifState.props.clear()
        notifState.props.addAll(event.props)

        val app = service.application as? de.marcely.notifsyncer.MessengerApp
        if (app?.settingsManager?.showNotifications == true) {
            post(notifState)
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
                tolerating("the change of ${change.type.name}") { typeDelta.merge(value, change.deltaValue) } ?: value
            }
        }

        val app = service.application as? de.marcely.notifsyncer.MessengerApp
        if (app?.settingsManager?.showNotifications == true) {
            post(notifState, isUpdate = true)
        }
        app?.overlayManager?.onRemoteNotificationUpdated(notifState)
    }

    /**
     * Posts the mirror. A failure must stay here: thrown further, it would skip the overlay and
     * end the collection of incoming events, so nothing more would arrive.
     */
    private fun post(state: NotificationsContainer.NotificationState, isUpdate: Boolean = false) {
        try {
            service.renderer.renderAndPost(state, service.notificationManager, isUpdate = isUpdate)
        } catch (e: Exception) {
            Log.e("SyncService", "Couldn't post the mirror of ${state.branding.pkgName}", e)
        }
    }

    fun cancelSystemNotifications() {
        notifications.getAll().forEach { notifState ->
            service.renderer.cancel(notifState.branding.pkgName, notifState.id)
        }
    }

    fun postSystemNotifications() {
        val app = service.application as? de.marcely.notifsyncer.MessengerApp
        if (app?.settingsManager?.showNotifications != true) return
        notifications.getAll().forEach { notifState ->
            post(notifState, isUpdate = true)
        }
    }

    fun remove(pkgName: String, notificationId: Int) {
        notifications.remove(pkgName, notificationId) ?: return

        service.renderer.cancel(pkgName, notificationId)
        (service.application as? de.marcely.notifsyncer.MessengerApp)?.overlayManager?.onRemoteNotificationRemoved(pkgName, notificationId)
    }

    fun removeAll() =
        notifications.getAll().forEach { remove(it.branding.pkgName, it.id) }
}