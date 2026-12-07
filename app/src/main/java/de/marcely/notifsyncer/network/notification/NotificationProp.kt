package de.marcely.notifsyncer.network.notification

import android.app.Notification
import android.app.NotificationHidden
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import dev.rikka.tools.refine.Refine

private typealias VT = ValueType.Companion

class NotificationProperty<T>(
    val id: Int,
    val type: ValueType<T>,
    val serialize: (StatusBarNotification) -> T?,
    val deserializeBuilder: (Notification.Builder, T, Context) -> Unit
) {

    val name by lazy { NAME_BY_ALL[this] }

    fun of(value: T): NotificationPropValue<T> = NotificationPropValue(this, value)
    operator fun invoke(value: T): NotificationPropValue<T> = NotificationPropValue(this, value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NotificationProperty<*>) return false
        return id == other.id
    }

    override fun hashCode(): Int = id

    companion object {

        val POST_TIME = from(
            0,
            VT.LONG,
            { it.postTime },
            { builder, value, _ -> builder.setWhen(value) }
        )

        val PRIORITY = from(
            1,
            VT.INT,
            { it.notification.priority },
            { builder, value, _ -> builder.setPriority(value) }
        )

        val VISIBILITY = from(
            2,
            VT.INT,
            { it.notification.visibility },
            { builder, value, _ -> builder.setVisibility(value) }
        )

        val CATEGORY = from(
            3,
            VT.STRING,
            { it.notification.category },
            { builder, value, _ -> builder.setCategory(value) }
        )

        val COLOR = from(
            4,
            VT.INT,
            { it.notification.color },
            { builder, value, _ -> builder.setColor(value) }
        )

        val NUMBER = from(
            5,
            VT.INT,
            { it.notification.number },
            { builder, value, _ -> builder.setNumber(value) }
        )

        /** FLAG_FOREGROUND_SERVICE, hidden FLAG_AUTOGROUP_SUMMARY (0x400), FLAG_USER_INITIATED_JOB (0x8000). */
        const val UNCANCELABLE_SYSTEM_FLAGS = 0x40 or 0x400 or 0x8000

        val FLAGS = from(
            6,
            VT.INT,
            { it.notification.flags },
            { builder, rawValue, _ ->
                // System-managed flags must not be copied: the system won't let an app cancel a
                // notification carrying them, so the mirror could never be removed again.
                val value = rawValue and UNCANCELABLE_SYSTEM_FLAGS.inv()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                    builder.setFlag(value, true)
                else {
                    Refine.unsafeCast<NotificationHidden.Builder>(builder)
                        .setFlags(value)
                    /*builder.setOngoing(value and Notification.FLAG_ONGOING_EVENT != 0)
                    builder.setOnlyAlertOnce(value and Notification.FLAG_ONLY_ALERT_ONCE != 0)
                    builder.setAutoCancel(value and Notification.FLAG_AUTO_CANCEL != 0)
                    builder.setLocalOnly(value and Notification.FLAG_LOCAL_ONLY != 0)
                    builder.setGroupSummary(value and Notification.FLAG_GROUP_SUMMARY != 0)*/
                }
            }
        )

        val EXTRAS = from(
            7,
            VT.BUNDLE,
            { sbn -> withOverlayMetadata(sbn) },
            { builder, value, _ -> builder.extras = value }
        )

        /** Extras key carrying the source notification's group key (not a property of its own, so older peers can still parse it). */
        const val EXTRA_SOURCE_GROUP = "de.marcely.notifsyncer.SOURCE_GROUP"
        /** Extras key carrying the source notification's conversation shortcut ID. */
        const val EXTRA_SOURCE_SHORTCUT_ID = "de.marcely.notifsyncer.SOURCE_SHORTCUT_ID"

        /**
         * Extras key present in everything a sender of this version sends, so a receiver knows it
         * can rely on [EXTRA_INITIAL_SYNC] (older senders never set it).
         */
        const val EXTRA_SYNC_METADATA = "de.marcely.notifsyncer.SYNC_METADATA"
        /**
         * Extras key set on notifications sent as part of the "everything I have" sync after
         * connecting: they already existed, they didn't just arrive. A later live update of the
         * same notification no longer carries it.
         */
        const val EXTRA_INITIAL_SYNC = "de.marcely.notifsyncer.INITIAL_SYNC"

        /**
         * Extras key carrying Notification.when (only the post time is a property of its own): a
         * timer's end or a stopwatch's start, for the live time on the other device.
         */
        const val EXTRA_SOURCE_WHEN = "de.marcely.notifsyncer.SOURCE_WHEN"

        /** A clock app's own layout, read on the sending device (see ClockViews). */
        const val EXTRA_CLOCK_BASE = "de.marcely.notifsyncer.CLOCK_BASE"
        const val EXTRA_CLOCK_COUNT_DOWN = "de.marcely.notifsyncer.CLOCK_COUNT_DOWN"
        const val EXTRA_CLOCK_RUNNING = "de.marcely.notifsyncer.CLOCK_RUNNING"
        const val EXTRA_CLOCK_SHOWN_TIME = "de.marcely.notifsyncer.CLOCK_SHOWN_TIME"
        const val EXTRA_CLOCK_DETAILS = "de.marcely.notifsyncer.CLOCK_DETAILS"
        /** The source notification is an alarm / timer going off (see isRingingAlarm). */
        const val EXTRA_ALARM_RINGING = "de.marcely.notifsyncer.ALARM_RINGING"

        /** The clock layout data a sender put into [extras], or null. */
        fun clockLayoutFrom(extras: android.os.Bundle): de.marcely.notifsyncer.overlay.ClockViews.Info? {
            if (!extras.containsKey(EXTRA_CLOCK_BASE)) return null
            return de.marcely.notifsyncer.overlay.ClockViews.Info(
                base = extras.getLong(EXTRA_CLOCK_BASE),
                countDown = extras.getBoolean(EXTRA_CLOCK_COUNT_DOWN),
                running = extras.getBoolean(EXTRA_CLOCK_RUNNING),
                shownTime = extras.getString(EXTRA_CLOCK_SHOWN_TIME).orEmpty(),
                details = extras.getString(EXTRA_CLOCK_DETAILS).orEmpty().split('\n').filter { it.isNotBlank() }
            )
        }

        private fun withOverlayMetadata(sbn: StatusBarNotification): android.os.Bundle? {
            val extras = sbn.notification.extras ?: return null
            val group = sbn.notification.group
            val shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) sbn.notification.shortcutId else null
            return android.os.Bundle(extras).apply {
                putBoolean(EXTRA_SYNC_METADATA, true)
                putLong(EXTRA_SOURCE_WHEN, sbn.notification.`when`)
                val clockLayout = try {
                    de.marcely.notifsyncer.overlay.ClockViews.get(de.marcely.notifsyncer.MessengerApp.instance, sbn)
                } catch (_: Exception) {
                    null
                }
                val ringing = tolerating("the alarm state") {
                    de.marcely.notifsyncer.overlay.isRingingAlarm(sbn.notification, sbn.packageName, hasClockLayout = clockLayout != null)
                }
                if (ringing == true) {
                    putBoolean(EXTRA_ALARM_RINGING, true)
                }
                clockLayout?.let { clock ->
                    putLong(EXTRA_CLOCK_BASE, clock.base)
                    putBoolean(EXTRA_CLOCK_COUNT_DOWN, clock.countDown)
                    putBoolean(EXTRA_CLOCK_RUNNING, clock.running)
                    putString(EXTRA_CLOCK_SHOWN_TIME, clock.shownTime)
                    putString(EXTRA_CLOCK_DETAILS, clock.details.joinToString("\n"))
                }
                group?.let { putString(EXTRA_SOURCE_GROUP, it) }
                shortcutId?.let { putString(EXTRA_SOURCE_SHORTCUT_ID, it) }
            }
        }

        val SMALL_ICON = from(
            8,
            VT.ICON,
            { it.notification.smallIcon },
            { builder, value, _ ->
                Refine.unsafeCast<NotificationHidden.Builder>(builder)
                    .setSmallIcon(value) }
        )

        val LARGE_ICON = from(
            9,
            VT.BITMAP,
            { it.notification.largeIcon },
            { builder, value, _ -> builder.setLargeIcon(value) }
        )

        val ACTIONS = fromArray(
            10,
            VT.NOTIFICATION_ACTION,
            {
                it.notification.actions
                    ?.map(SerializedNotificationAction::fromOrPlaceholder)
                    ?.toTypedArray()
            },
            { builder, value, context -> value?.forEach { action -> builder.addAction(action.build(context)) } }
        )

        val BADGE_ICON_TYPE = from(
            11,
            VT.INT,
            { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) it.notification.badgeIconType else null },
            { builder, value, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setBadgeIconType(value) }
        )

        val SETTINGS_TEXT = from(
            12,
            VT.STRING,
            { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) it.notification.settingsText as String? else null },
            { builder, value, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setSettingsText(value) }
        )

        val GROUP_ALERT_BEHAVIOR = from(
            13,
            VT.INT,
            { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) it.notification.groupAlertBehavior else null },
            { builder, value, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setGroupAlertBehavior(value) }
        )

        val TIMEOUT = from(
            14,
            VT.LONG,
            { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) it.notification.timeoutAfter else null },
            { builder, value, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setTimeoutAfter(value) }
        )

        val ALLOW_SYSTEM_GENERATED_CONTEXTUAL_ACTIONS = from(
            15,
            VT.BOOLEAN,
            { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) it.notification.allowSystemGeneratedContextualActions else null },
            { builder, value, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setAllowSystemGeneratedContextualActions(value) }
        )

        val BUBBLE_METADATA = from(
            16,
            VT.BUBBLE_METADATA,
            {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    it.notification.bubbleMetadata?.let { bubble ->
                        SerializedBubbleMetadata.from(bubble)
                    }
                } else null
            },
            { builder, value, _ -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) value.build()?.let { builder.setBubbleMetadata(it) } }
        )


        // Explicit list instead of kotlin-reflect: keep this in sync when adding a property above.
        private val NAME_BY_ALL: Map<NotificationProperty<*>, String> by lazy {
            linkedMapOf(
                POST_TIME to "POST_TIME",
                PRIORITY to "PRIORITY",
                VISIBILITY to "VISIBILITY",
                CATEGORY to "CATEGORY",
                COLOR to "COLOR",
                NUMBER to "NUMBER",
                FLAGS to "FLAGS",
                EXTRAS to "EXTRAS",
                SMALL_ICON to "SMALL_ICON",
                LARGE_ICON to "LARGE_ICON",
                ACTIONS to "ACTIONS",
                BADGE_ICON_TYPE to "BADGE_ICON_TYPE",
                SETTINGS_TEXT to "SETTINGS_TEXT",
                GROUP_ALERT_BEHAVIOR to "GROUP_ALERT_BEHAVIOR",
                TIMEOUT to "TIMEOUT",
                ALLOW_SYSTEM_GENERATED_CONTEXTUAL_ACTIONS to "ALLOW_SYSTEM_GENERATED_CONTEXTUAL_ACTIONS",
                BUBBLE_METADATA to "BUBBLE_METADATA",
            )
        }
        val ALL by lazy { NAME_BY_ALL.keys }
        private val ALL_MAP_BY_ID by lazy { ALL.associateBy { it.id } }

        @JvmStatic
        private fun <T> from(
            id: Int,
            type: ValueType<T>,
            serialize: (StatusBarNotification) -> T?,
            deserializeBuilder: (Notification.Builder, T, Context) -> Unit
        ): NotificationProperty<T> {
            return NotificationProperty(id, type, serialize, deserializeBuilder)
        }

        @JvmStatic
        private inline fun <reified T : Any> fromArray(
            id: Int,
            type: ValueType<T>,
            noinline serialize: (StatusBarNotification) -> Array<T>?,
            noinline deserializeBuilder: (Notification.Builder, Array<T>?, Context) -> Unit
        ): NotificationProperty<Array<T>> {
            return NotificationProperty(id, ValueType.array(type), serialize, deserializeBuilder)
        }

        @JvmStatic
        fun byId(id: Int): NotificationProperty<*>? =
            ALL_MAP_BY_ID[id]
    }

    fun serializeInto(sbn: StatusBarNotification, container: NotificationPropsContainer) {
        val value = tolerating("$name of ${sbn.packageName}") { serialize(sbn) } ?: return

        container[this as NotificationProperty<Any>] = value
    }
}

@Suppress("UNCHECKED_CAST")
fun <T> Collection<NotificationPropValue<*>>.findProp(property: NotificationProperty<T>): NotificationPropValue<T>? {
    return firstOrNull { it.type == property } as? NotificationPropValue<T>
}

operator fun <T> Collection<NotificationPropValue<*>>.get(property: NotificationProperty<T>): T? {
    return findProp(property)?.value
}
