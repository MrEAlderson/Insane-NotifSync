package de.marcely.notifsyncer.network.notification

class NotificationPropsContainer : HashMap<NotificationProperty<Any>, Any> {

    constructor() : super()

    constructor(container: NotificationPropsContainer) : super(container)

    fun addAll(addAll: Collection<NotificationPropValue<*>>) {
        addAll.forEach(this::add)
    }

    fun add(propValue: NotificationPropValue<*>) {
        set(propValue.type as NotificationProperty<Any>, propValue.value as Any)
    }

    fun asCollection(): Collection<NotificationPropValue<Any>> {
        return asSequence()
            .map { NotificationPropValue(it.key, it.value) }
            .toList()
    }
}