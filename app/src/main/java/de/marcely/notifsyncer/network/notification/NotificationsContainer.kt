package de.marcely.notifsyncer.network.notification

import androidx.collection.MutableIntObjectMap

class NotificationsContainer {

    private val packages = HashMap<String, PackageState>()

    @Synchronized
    fun get(pkgName: String, notificationId: Int): NotificationState? {
        val pkgState = packages[pkgName]

        return pkgState?.notifications[notificationId]
    }

    @Synchronized
    fun getOrCreate(
        pkgName: String,
        notificationId: Int,
        branding: () -> AppBranding
    ): NotificationState {

        val pkgState = packages.computeIfAbsent(
            pkgName
        ) { PackageState(branding()) }

        var notifState = pkgState.notifications[notificationId]

        if (notifState == null) {
            notifState = NotificationState(pkgState, notificationId, NotificationPropsContainer())
            pkgState.notifications[notificationId] = notifState
        }

        return notifState
    }

    @Synchronized
    fun remove(pkgName: String, notificationId: Int): NotificationState? {
        val pkgState = packages[pkgName] ?: return null
        val notifState = pkgState.notifications.remove(notificationId) ?: return null

        if (pkgState.notifications.isEmpty())
            packages.remove(pkgName)

        return notifState
    }

    @Synchronized
    fun clear() {
        packages.clear()
    }

    @Synchronized
    fun getAll(): Collection<NotificationState> {
        val all = mutableListOf<NotificationState>()

        packages.forEach { (_, pkg) ->
            pkg.notifications.forEachValue(all::add)
        }

        return all
    }

    @Synchronized
    fun contains(pkgName: String, notificationId: Int): Boolean {
        return packages[pkgName]?.notifications?.containsKey(notificationId) == true
    }



    data class PackageState(
        val branding: AppBranding,
        val notifications: MutableIntObjectMap<NotificationState> = MutableIntObjectMap()
    )

    data class NotificationState(
        val pkg: PackageState,
        val id: Int,
        val props: NotificationPropsContainer,
        var channelId: String = "mirrored_notifications"
    ) {

        val branding get() = pkg.branding
    }
}