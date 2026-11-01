package de.marcely.notifsyncer.network.notification

data class NotificationPropValue<T>(
    val type: NotificationProperty<T>,
    val value: T
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NotificationPropValue<*>) return false
        if (type != other.type) return false
        val v1 = value
        val v2 = other.value
        if (v1 is Array<*> && v2 is Array<*>) {
            return v1.contentDeepEquals(v2)
        }
        if (v1 is ByteArray && v2 is ByteArray) {
            return v1.contentEquals(v2)
        }
        return v1 == v2
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        val v = value
        result = 31 * result + when (v) {
            is Array<*> -> v.contentDeepHashCode()
            is ByteArray -> v.contentHashCode()
            else -> v?.hashCode() ?: 0
        }
        return result
    }
}
