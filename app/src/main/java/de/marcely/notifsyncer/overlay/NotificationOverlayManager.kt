package de.marcely.notifsyncer.overlay

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.SyncEvent
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.network.notification.NotificationPropsContainer
import de.marcely.notifsyncer.network.notification.NotificationsContainer
import de.marcely.notifsyncer.network.notification.SerializedNotificationAction
import de.marcely.notifsyncer.sync.MessengerSyncService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

@Suppress("UNCHECKED_CAST")
private fun <T> NotificationPropsContainer.getProp(property: NotificationProperty<T>): T? {
    return get(property as NotificationProperty<Any>) as? T
}

class NotificationOverlayManager(private val context: Context) {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val app = context.applicationContext as MessengerApp

    private val appNameCache = ConcurrentHashMap<String, String>()
    private val appIconCache = ConcurrentHashMap<String, Drawable>()

    private val _rawNotifications = MutableStateFlow<Map<String, OverlayNotificationItem>>(emptyMap())
    val rawNotifications: StateFlow<Map<String, OverlayNotificationItem>> = _rawNotifications

    private val _unseenKeys = MutableStateFlow<Set<String>>(emptySet())
    val unseenKeys: StateFlow<Set<String>> = _unseenKeys

    private var lastRebindAttemptTime = 0L

    var syncService: MessengerSyncService? = null
        set(value) {
            field = value
            if (value != null) {
                checkConsistency()
            }
        }

    init {
        scope.launch {
            app.settingsManager.showNotificationsFlow.collect { enabled ->
                if (!enabled) {
                    val updatedMap = _rawNotifications.value.toMutableMap()
                    var changed = false
                    val iterator = updatedMap.entries.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (entry.value.isRemote) {
                            iterator.remove()
                            changed = true
                        }
                    }
                    if (changed) {
                        _rawNotifications.value = updatedMap
                        val unseen = _unseenKeys.value.toMutableSet()
                        unseen.retainAll(updatedMap.keys)
                        _unseenKeys.value = unseen
                    }
                }
            }
        }
    }

    val filteredNotifications: StateFlow<List<OverlayNotificationItem>> = combine(
        _rawNotifications,
        app.settingsManager.overlayIncludeLocalDeviceFlow,
        app.settingsManager.overlayTypeFilterFlow,
        app.settingsManager.overlayHideNonConversationsFlow,
        app.settingsManager.showNotificationsFlow
    ) { notifications, includeLocal, typeFilter, hideNonConvos, showNotifications ->
        filterNotifications(notifications.values, includeLocal, typeFilter, hideNonConvos, showNotifications)
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val unseenCount: StateFlow<Int> = combine(
        filteredNotifications,
        _unseenKeys
    ) { filtered, unseen ->
        val filteredKeys = filtered.map { it.key }.toSet()
        unseen.count { filteredKeys.contains(it) }
    }.stateIn(scope, SharingStarted.Eagerly, 0)

    private fun filterNotifications(
        items: Collection<OverlayNotificationItem>,
        includeLocal: Boolean,
        typeFilter: OverlayTypeFilter,
        hideNonConvos: Boolean,
        showNotifications: Boolean
    ): List<OverlayNotificationItem> {
        val list = items.filter { item ->
            if (item.isRemote && !showNotifications) {
                return@filter false
            }
            if (!item.isRemote && !includeLocal) {
                return@filter false
            }
            if (hideNonConvos && !item.isConversation) {
                return@filter false
            }
            when (typeFilter) {
                OverlayTypeFilter.ALL -> true
                OverlayTypeFilter.MESSAGES_SOCIAL_ONLY -> item.isSocialMedia || item.isConversation
            }
        }

        val deduplicated = mutableMapOf<String, OverlayNotificationItem>()
        for (item in list.sortedByDescending { it.postTime }) {
            val dedupeKey = "${item.packageName}_${item.title.trim()}"
            val existing = deduplicated[dedupeKey]
            if (existing == null) {
                deduplicated[dedupeKey] = item
            } else {
                val currentHasReply = item.actions.any { it.isReply }
                val existingHasReply = existing.actions.any { it.isReply }
                if (currentHasReply && !existingHasReply) {
                    deduplicated[dedupeKey] = item
                }
            }
        }

        return deduplicated.values.sortedByDescending { it.postTime }
    }

    fun checkConsistency() {
        scope.launch(Dispatchers.Default) {
            performConsistencyCheck()
        }
    }

    @Synchronized
    private fun performConsistencyCheck() {
        val includeLocal = app.settingsManager.overlayIncludeLocalDevice
        val service = syncService

        if (includeLocal) {
            if (service != null) {
                try {
                    val activeLocal = service.activeNotifications
                    if (activeLocal != null) {
                        val activeKeys = mutableSetOf<String>()
                        for (sbn in activeLocal) {
                            if (sbn.packageName == context.packageName) continue
                            if (sbn.id == MessengerSyncService.STATUS_NOTIFICATION_ID) continue
                            val extras = sbn.notification.extras ?: Bundle()
                            if (extras.getBoolean("de.marcely.notifsyncer.IS_MIRRORED", false)) continue

                            val key = "local_${sbn.key}"
                            activeKeys.add(key)

                            onLocalNotificationPosted(sbn)
                        }

                        val updatedMap = _rawNotifications.value.toMutableMap()
                        var changed = false
                        val iterator = updatedMap.entries.iterator()
                        while (iterator.hasNext()) {
                            val entry = iterator.next()
                            if (!entry.value.isRemote && !activeKeys.contains(entry.key)) {
                                iterator.remove()
                                changed = true
                            }
                        }
                        if (changed) {
                            _rawNotifications.value = updatedMap
                            val unseen = _unseenKeys.value.toMutableSet()
                            unseen.retainAll(updatedMap.keys)
                            _unseenKeys.value = unseen
                        }
                    }
                } catch (e: Exception) {
                    Log.e("NotificationOverlayManager", "Error checking active local notification consistency", e)
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastRebindAttemptTime > 3000L) {
                        lastRebindAttemptTime = currentTime
                        try {
                            android.service.notification.NotificationListenerService.requestRebind(
                                android.content.ComponentName(context, MessengerSyncService::class.java)
                            )
                        } catch (re: Exception) {
                            Log.e("NotificationOverlayManager", "Failed to request rebind for MessengerSyncService", re)
                        }
                    }
                }
            } else {
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastRebindAttemptTime > 3000L) {
                    lastRebindAttemptTime = currentTime
                    try {
                        android.service.notification.NotificationListenerService.requestRebind(
                            android.content.ComponentName(context, MessengerSyncService::class.java)
                        )
                    } catch (e: Exception) {
                        Log.e("NotificationOverlayManager", "Failed to request rebind for MessengerSyncService", e)
                    }
                }
            }
        } else {
            val updatedMap = _rawNotifications.value.toMutableMap()
            var changed = false
            val iterator = updatedMap.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!entry.value.isRemote) {
                    iterator.remove()
                    changed = true
                }
            }
            if (changed) {
                _rawNotifications.value = updatedMap
                val unseen = _unseenKeys.value.toMutableSet()
                unseen.retainAll(updatedMap.keys)
                _unseenKeys.value = unseen
            }
        }

        _rawNotifications.value = _rawNotifications.value.toMap()
    }

    fun markAllAsSeen() {
        _unseenKeys.value = emptySet()
    }

    @Synchronized
    fun onLocalNotificationPosted(sbn: StatusBarNotification) {
        if (!app.settingsManager.overlayIncludeLocalDevice) return
        if (sbn.packageName == context.packageName) return
        if (sbn.id == MessengerSyncService.STATUS_NOTIFICATION_ID) return

        val extras = sbn.notification.extras ?: Bundle()
        if (extras.getBoolean("de.marcely.notifsyncer.IS_MIRRORED", false)) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
            ?: getAppName(sbn.packageName)

        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()
            ?: sbn.notification.tickerText?.toString()
            ?: ""

        if (title.isBlank() && text.isBlank()) return
        if (title.equals("You", ignoreCase = true) || title.equals("Me", ignoreCase = true)) return

        val key = "local_${sbn.key}"
        val isSocial = isSocialMediaApp(sbn.packageName, sbn.notification.category, extras)
        val appIcon = getAppIcon(sbn.packageName)
        val avatarBitmap: android.graphics.Bitmap? = try {
            val icon = extras.getParcelable<android.graphics.drawable.Icon>(Notification.EXTRA_LARGE_ICON)
            icon?.loadDrawable(context)?.let {
                if (it is android.graphics.drawable.BitmapDrawable) it.bitmap else null
            } ?: extras.getParcelable<android.graphics.Bitmap>(Notification.EXTRA_PICTURE)
        } catch (_: Exception) {
            null
        }

        val actions = mutableListOf<OverlayNotificationAction>()
        sbn.notification.actions?.forEachIndexed { _, action ->
            val isReply = action.remoteInputs?.any { it.resultKey != null } == true
            actions.add(
                OverlayNotificationAction(
                    title = action.title?.toString() ?: "Action",
                    isReply = isReply,
                    onPerform = { replyText ->
                        executeLocalAction(sbn, action, replyText)
                    }
                )
            )
        }

        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val flags = sbn.notification.flags
        val isConversation = isConversationNotification(
            packageName = sbn.packageName,
            category = sbn.notification.category,
            flags = flags,
            extras = extras,
            actions = actions,
            title = title,
            text = text
        )

        val item = OverlayNotificationItem(
            key = key,
            packageName = sbn.packageName,
            notificationId = sbn.id,
            appName = getAppName(sbn.packageName),
            appIcon = appIcon,
            avatarBitmap = avatarBitmap,
            title = title,
            text = text,
            subText = subText,
            postTime = sbn.postTime,
            isRemote = false,
            remoteDeviceName = null,
            isSocialMedia = isSocial,
            isConversation = isConversation,
            actions = actions,
            sbn = sbn,
            remoteState = null
        )

        val updatedMap = _rawNotifications.value.toMutableMap()
        val isNew = !updatedMap.containsKey(key)
        updatedMap[key] = item
        _rawNotifications.value = updatedMap

        if (isNew) {
            val unseen = _unseenKeys.value.toMutableSet()
            unseen.add(key)
            _unseenKeys.value = unseen
        }
    }

    @Synchronized
    fun onLocalNotificationRemoved(sbnKey: String) {
        val key = "local_${sbnKey}"
        removeKey(key)
        val entry = _rawNotifications.value.entries.find { it.value.sbn?.key == sbnKey }
        if (entry != null) {
            removeKey(entry.key)
        }
    }

    @Synchronized
    fun onRemoteNotificationUpdated(state: NotificationsContainer.NotificationState) {
        val key = "remote_${state.branding.pkgName}_${state.id}"
        val extras: Bundle = state.props.getProp(NotificationProperty.EXTRAS) ?: Bundle()

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: state.branding.name
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: ""

        val postTime: Long = state.props.getProp(NotificationProperty.POST_TIME) ?: System.currentTimeMillis()
        val category: String? = state.props.getProp(NotificationProperty.CATEGORY)
        val isSocial = isSocialMediaApp(state.branding.pkgName, category, extras)

        val actions = mutableListOf<OverlayNotificationAction>()
        val serializedActions: Array<SerializedNotificationAction>? = state.props.getProp(NotificationProperty.ACTIONS)
        serializedActions?.forEachIndexed { index, action ->
            val isReply = action.remoteInputs?.any { it.resultKey != null } == true
            actions.add(
                OverlayNotificationAction(
                    title = action.title,
                    isReply = isReply,
                    onPerform = { replyText ->
                        app.connectionManager.sendEvent(
                            SyncEvent.NotificationActionRequest(
                                state.branding.pkgName,
                                state.id,
                                index,
                                replyText
                            )
                        )
                    }
                )
            )
        }

        val peerId = app.connectionManager.currentPeerId
        val peerInfo = app.securityManager.getAuthorizedDevices().find { it.id == peerId }
        val peerName = peerInfo?.name ?: "Remote Device"

        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val flags: Int = state.props.getProp(NotificationProperty.FLAGS) ?: 0
        val isConversation = isConversationNotification(
            packageName = state.branding.pkgName,
            category = category,
            flags = flags,
            extras = extras,
            actions = actions,
            title = title,
            text = text
        )

        val item = OverlayNotificationItem(
            key = key,
            packageName = state.branding.pkgName,
            notificationId = state.id,
            appName = state.branding.name,
            appIcon = getAppIcon(state.branding.pkgName),
            title = title,
            text = text,
            subText = subText,
            postTime = postTime,
            isRemote = true,
            remoteDeviceName = peerName,
            isSocialMedia = isSocial,
            isConversation = isConversation,
            actions = actions,
            sbn = null,
            remoteState = state
        )

        val updatedMap = _rawNotifications.value.toMutableMap()
        val isNew = !updatedMap.containsKey(key)
        updatedMap[key] = item
        _rawNotifications.value = updatedMap

        if (isNew) {
            val unseen = _unseenKeys.value.toMutableSet()
            unseen.add(key)
            _unseenKeys.value = unseen
        }
    }

    @Synchronized
    fun onRemoteNotificationRemoved(pkgName: String, id: Int) {
        val key = "remote_${pkgName}_${id}"
        removeKey(key)
    }

    private fun removeKey(key: String) {
        val updatedMap = _rawNotifications.value.toMutableMap()
        if (updatedMap.remove(key) != null) {
            _rawNotifications.value = updatedMap
            val unseen = _unseenKeys.value.toMutableSet()
            unseen.remove(key)
            _unseenKeys.value = unseen
        }
    }

    fun dismissNotification(item: OverlayNotificationItem) {
        removeKey(item.key)

        if (app.settingsManager.overlayDismissOnlyInOverlay) {
            return
        }

        if (!item.isRemote && item.sbn != null) {
            try {
                if (syncService != null) {
                    syncService?.cancelNotification(item.sbn.key)
                } else {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.cancel(item.sbn.tag, item.sbn.id)
                }
            } catch (e: Exception) {
                Log.e("NotificationOverlayManager", "Failed to cancel local notification", e)
            }
        } else if (item.isRemote) {
            app.connectionManager.sendEvent(SyncEvent.NotificationSwipeRequest(item.key))
        }
    }

    fun clearAllNotifications() {
        val currentFiltered = filteredNotifications.value
        currentFiltered.forEach { dismissNotification(it) }
    }

    private fun executeLocalAction(sbn: StatusBarNotification, action: Notification.Action, replyText: String?) {
        try {
            if (!replyText.isNullOrBlank() && action.remoteInputs != null) {
                val remoteInput = action.remoteInputs.find { it.resultKey != null }
                if (remoteInput != null) {
                    val bundle = Bundle().apply { putCharSequence(remoteInput.resultKey, replyText) }
                    val intent = Intent()
                    android.app.RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
                    action.actionIntent.send(context, 0, intent)
                    return
                }
            }
            action.actionIntent.send()
        } catch (e: Exception) {
            Log.e("NotificationOverlayManager", "Failed to execute local action", e)
        }
    }

    private fun isGroupSummary(flags: Int): Boolean {
        return (flags and Notification.FLAG_GROUP_SUMMARY) != 0
    }

    private fun isConversationNotification(
        packageName: String,
        category: String?,
        flags: Int,
        extras: Bundle,
        actions: List<OverlayNotificationAction>,
        title: String,
        text: String
    ): Boolean {
        if (isGroupSummary(flags)) {
            return false
        }

        val hasMessagingStyle = extras.containsKey(Notification.EXTRA_MESSAGES) ||
                extras.containsKey("android.messagingStyleUser") ||
                extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) != null ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES))

        if (hasMessagingStyle) return true

        val hasReplyAction = actions.any { it.isReply }
        if (hasReplyAction) return true

        if (category == Notification.CATEGORY_MESSAGE) return true

        if (isSocialMediaApp(packageName, category, extras) && title.isNotBlank() && text.isNotBlank()) {
            return true
        }

        return false
    }

    private fun isSocialMediaApp(packageName: String, category: String?, extras: Bundle): Boolean {
        if (category == Notification.CATEGORY_MESSAGE || category == Notification.CATEGORY_SOCIAL) {
            return true
        }
        if (extras.containsKey(Notification.EXTRA_MESSAGES) || extras.containsKey(Notification.EXTRA_CONVERSATION_TITLE)) {
            return true
        }
        val socialPackages = setOf(
            "com.whatsapp", "com.whatsapp.w4b",
            "org.telegram.messenger", "org.telegram.plus",
            "com.instagram.android",
            "com.facebook.orca", "com.facebook.katana", "com.facebook.lite",
            "com.twitter.android", "com.snapchat.android",
            "com.discord",
            "com.google.android.apps.messaging", "com.samsung.android.messaging",
            "com.reddit.frontpage",
            "com.viber.voip", "com.skype.raider",
            "com.signal.app",
            "com.tencent.mm", "jp.naver.line.android",
            "com.linkedin.android", "com.tiktok.m2.app"
        )
        return socialPackages.contains(packageName.lowercase())
    }

    private fun getAppName(packageName: String): String {
        return appNameCache.getOrPut(packageName) {
            try {
                val pm = context.packageManager
                val info = pm.getApplicationInfo(packageName, 0)
                pm.getApplicationLabel(info).toString()
            } catch (_: Exception) {
                packageName
            }
        }
    }

    private fun getAppIcon(packageName: String): Drawable? {
        val cached = appIconCache[packageName]
        if (cached != null) return cached

        return try {
            val icon = context.packageManager.getApplicationIcon(packageName)
            appIconCache[packageName] = icon
            icon
        } catch (_: Exception) {
            null
        }
    }
}
