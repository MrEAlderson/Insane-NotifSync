package de.marcely.notifsyncer.network.notification

data class NotificationPropDelta<T>(
    val type: NotificationProperty<T>,
    val deltaValue: Any
)
