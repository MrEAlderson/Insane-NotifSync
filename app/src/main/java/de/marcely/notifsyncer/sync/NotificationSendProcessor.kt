package de.marcely.notifsyncer.sync

import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.notifsyncer.BuildConfig
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.notification.AppBranding
import de.marcely.notifsyncer.network.notification.NotificationPropDelta
import de.marcely.notifsyncer.network.notification.NotificationPropValue
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.network.notification.NotificationPropsContainer
import de.marcely.notifsyncer.network.notification.NotificationsContainer
import de.marcely.notifsyncer.network.notification.tolerating

class NotificationSendProcessor(private val context: Context) {

    private val notifications = NotificationsContainer()


    @Synchronized
    fun reset() {
        notifications.clear()
    }

    /** Whether the notification was sent (and is so known to the peer). */
    @Synchronized
    fun contains(pkgName: String, notificationId: Int): Boolean = notifications.contains(pkgName, notificationId)

    @Synchronized
    fun remove(pkgName: String, notificationId: Int) {
        notifications.remove(pkgName, notificationId)
    }

    /** Forgets and returns (package, id) of everything sent so far that [predicate] matches. */
    @Synchronized
    fun removeWhere(predicate: (pkg: String) -> Boolean): List<Pair<String, Int>> {
        val matched = notifications.getAll()
            .filter { predicate(it.branding.pkgName) }
            .map { it.branding.pkgName to it.id }
        matched.forEach { (pkg, id) -> notifications.remove(pkg, id) }
        return matched
    }

    /**
     * [initialSync] marks the notification as part of the full sync after connecting (see
     * [NotificationProperty.EXTRA_INITIAL_SYNC]), so the receiver doesn't treat it as new.
     */
    @Synchronized
    fun compute(sbn: StatusBarNotification, initialSync: Boolean = false): NetPacket? {
        val notifId = de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(sbn)
        val notifState = notifications.getOrCreate(
            sbn.packageName,
            notifId,
            { AppBranding.from(sbn.packageName, context) })

        val current = notifState.props
        val isNew = current.isEmpty()
        val old = NotificationPropsContainer(notifState.props) // copy
        readPropsInto(sbn, current)
        if (initialSync) markInitialSync(current)

        return if (isNew)
            constructAbsolute(sbn, notifState, notifId)
        else
            constructDelta(notifState, old)
    }

    @Suppress("UNCHECKED_CAST")
    private fun markInitialSync(container: NotificationPropsContainer) {
        val key = NotificationProperty.EXTRAS as NotificationProperty<Any>
        val extras = container[key] as? android.os.Bundle ?: return
        container[key] = android.os.Bundle(extras).apply {
            putBoolean(NotificationProperty.EXTRA_INITIAL_SYNC, true)
        }
    }

    private fun readPropsInto(sbn: StatusBarNotification, container: NotificationPropsContainer) {
        container.clear()

        for (prop in NotificationProperty.ALL)
            prop.serializeInto(sbn, container)
    }

    @Suppress("UNCHECKED_CAST")
    private fun constructAbsolute(
        sbn: StatusBarNotification,
        state: NotificationsContainer.NotificationState,
        notifId: Int
    ): NetPacket.NotificationAbsolute {
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sbn.notification.channelId ?: "default"
        } else "default"

        Log.i("SyncService", ">>> SENDING NEW: ${sbn.packageName} | Title: ${state.branding.name}")
        return NetPacket.NotificationAbsolute(
            packageName = sbn.packageName,
            notificationId = notifId,
            branding = state.branding,
            channelId = channelId,
            props = state.props.asCollection()
        )
    }

    private fun constructDelta(state: NotificationsContainer.NotificationState, old: NotificationPropsContainer): NetPacket.NotificationDelta? {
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
                if (BuildConfig.DEBUG) Log.i("SyncService", "-ADD: ${curr.type.name}: After=${curr.value}")
                additions.add(curr)
                return@forEach
            }

            val delta = tolerating("the change of ${type.name}") { type.type.getDelta().computeDelta(prev, curr.value) }

            if (delta != null) {
                if (BuildConfig.DEBUG) Log.i("SyncService", "-CHANGE: ${curr.type.name}: Before=${prev}, After=${curr.value}")
                changes.add(NotificationPropDelta(type, delta))
            }
        }

        return if (additions.isNotEmpty() || changes.isNotEmpty() || removals.isNotEmpty()) {
            Log.i("SyncService", ">>> SENDING DELTA: ${state.branding.pkgName} | Add:${additions.size} Change:${changes.size} Remove:${removals.size}")

            NetPacket.NotificationDelta(
                state.branding.pkgName,
                state.id,
                additions,
                changes,
                removals
            )
        } else null
    }
}
