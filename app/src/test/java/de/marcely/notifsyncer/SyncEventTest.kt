package de.marcely.notifsyncer

import de.marcely.notifsyncer.network.notification.AppBranding
import de.marcely.notifsyncer.network.notification.NotificationProperty
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

@Suppress("UNCHECKED_CAST")
class SyncEventTest {

    private val jsonFormat = Json {
        serializersModule = kotlinx.serialization.modules.SerializersModule {
            contextual(de.marcely.notifsyncer.network.notification.NotificationPropValue::class, de.marcely.notifsyncer.network.serializers.NotificationPropValueSerializer(null) as kotlinx.serialization.KSerializer<de.marcely.notifsyncer.network.notification.NotificationPropValue<*>>)
            contextual(de.marcely.notifsyncer.network.notification.NotificationProperty::class, de.marcely.notifsyncer.network.serializers.NotificationPropSerializer as kotlinx.serialization.KSerializer<de.marcely.notifsyncer.network.notification.NotificationProperty<*>>)
        }
    }

    @Test
    fun testNotificationAbsoluteSerialization() {
        val propsList = listOf(
            NotificationProperty.POST_TIME(1629417600000L),
            NotificationProperty.PRIORITY(1),
            NotificationProperty.VISIBILITY(0)
        ) as Collection<de.marcely.notifsyncer.network.notification.NotificationPropValue<Any>>

        val event = SyncEvent.NotificationAbsolute(
            packageName = "com.test",
            notificationId = 123,
            branding = AppBranding("com.test", "TestApp", null),
            channelId = "default",
            props = propsList
        )

        val json = jsonFormat.encodeToString<SyncEvent>(event)
        val decoded = jsonFormat.decodeFromString<SyncEvent>(json)

        assertEquals(event.packageName, (decoded as SyncEvent.NotificationAbsolute).packageName)
        assertEquals(event.notificationId, decoded.notificationId)
    }

    @Test
    fun testNotificationActionRequestSerialization() {
        val event = SyncEvent.NotificationActionRequest(
            packageName = "com.test",
            notificationId = 123,
            actionIndex = 1,
            replyText = "Fine, thanks!"
        )

        val json = jsonFormat.encodeToString<SyncEvent>(event)
        val decoded = jsonFormat.decodeFromString<SyncEvent>(json)

        assertEquals(event, decoded)
    }
}
