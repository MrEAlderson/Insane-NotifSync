package de.marcely.notifsyncer.overlay

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.NetPacket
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

    private val _isOverlayOpen = MutableStateFlow(false)
    val isOverlayOpen: StateFlow<Boolean> = _isOverlayOpen

    private val pendingOpenReceipts = ConcurrentHashMap<String, Long>()

    private var lastRebindAttemptTime = 0L

    @Volatile
    var syncService: MessengerSyncService? = null
        set(value) {
            field = value
            if (value != null) {
                checkConsistency()
            }
        }

    init {
        // Overlay notifications are maintained independently of system shade notifications toggle
    }

    val filteredNotifications: StateFlow<List<OverlayNotificationItem>> = combine(
        _rawNotifications,
        app.settingsManager.overlayIncludeLocalDeviceFlow,
        app.settingsManager.overlayTypeFilterFlow,
        app.settingsManager.overlayHideNonConversationsFlow
    ) { notifications, includeLocal, typeFilter, hideNonConvos ->
        filterNotifications(notifications.values, includeLocal, typeFilter, hideNonConvos)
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
        hideNonConvos: Boolean
    ): List<OverlayNotificationItem> {
        val visible = items.filter { item -> item.isRemote || includeLocal }
        val conversations = visible.filter { it.isConversation }

        val list = visible.filter { item ->
            if (!item.isConversation && isCoveredByConversation(item, visible, conversations)) {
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
            val dedupeKey = item.getDedupeId()
            val existing = deduplicated[dedupeKey]
            if (existing == null) {
                deduplicated[dedupeKey] = item
            } else if (item.isConversation != existing.isConversation) {
                // Same notification classified differently (e.g. local vs. remote copy): keep the conversation.
                if (item.isConversation) deduplicated[dedupeKey] = item
            } else {
                if (item.isRemote && !existing.isRemote) {
                    deduplicated[dedupeKey] = item
                } else {
                    val currentHasReply = item.actions.any { it.isReply }
                    val existingHasReply = existing.actions.any { it.isReply }
                    if (currentHasReply && !existingHasReply) {
                        deduplicated[dedupeKey] = item
                    }
                }
            }
        }

        return deduplicated.values.sortedByDescending { it.postTime }
    }

    /**
     * A regular (non-conversation) notification is redundant when a conversation already shows its
     * content: the app's group summary ("3 new messages") next to its conversation children, or a
     * plain copy of a message that a conversation item of the same app already contains.
     */
    private fun isCoveredByConversation(
        item: OverlayNotificationItem,
        visible: List<OverlayNotificationItem>,
        conversations: List<OverlayNotificationItem>
    ): Boolean {
        val sameApp = conversations.filter { it.packageName == item.packageName }
        if (sameApp.isEmpty()) return false

        if (item.isGroupSummary &&
            visible.any { it !== item && it.packageName == item.packageName && it.isRemote == item.isRemote }) {
            return true
        }

        val text = item.text.normalizedForMatch()
        val title = item.title.normalizedForMatch()
        if (text.isEmpty()) return false

        return sameApp.any { convo ->
            val convoTitle = convo.title.normalizedForMatch()
            val messageTexts = convo.messages.map { it.text.normalizedForMatch() }.ifEmpty {
                listOf(convo.text.normalizedForMatch())
            }.filter { it.isNotEmpty() }

            messageTexts.any { msg ->
                text == msg ||
                    text.endsWith(": $msg") ||
                    ((title == convoTitle || convo.messages.any { m -> m.sender?.normalizedForMatch() == title }) &&
                        text.contains(msg))
            }
        }
    }

    private fun String.normalizedForMatch(): String = trim().lowercase().replace(Regex("\\s+"), " ")

    fun isFromShowNotificationsFeature(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == context.packageName) return true
        val extras = sbn.notification.extras ?: Bundle()
        if (extras.getBoolean("de.marcely.notifsyncer.IS_MIRRORED", false)) return true
        if (extras.getBoolean(de.marcely.notifsyncer.sync.MirrorRenderer.EXTRA_IS_MIRRORED, false)) return true

        val service = syncService
        val notifId = de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(sbn)
        if (service != null && service.receiveProcessor.contains(sbn.packageName, notifId)) {
            return true
        }

        if (_rawNotifications.value.values.any { it.isRemote && it.packageName == sbn.packageName && it.notificationId == notifId }) {
            return true
        }

        return false
    }

    fun checkConsistency() {
        scope.launch(Dispatchers.Default) {
            performConsistencyCheck()
        }
    }

    // Not @Synchronized: the activeNotifications binder call and per-item bitmap work must not run
    // under the lock that UI calls on Main (setOverlayOpen, markAllAsSeen) also need. Only the
    // map updates take the lock.
    private fun performConsistencyCheck() {
        val includeLocal = app.settingsManager.overlayIncludeLocalDevice
        val service = syncService

        if (includeLocal) {
            if (service != null) {
                try {
                    val snapshotTime = System.currentTimeMillis()
                    val activeLocal = service.activeNotifications
                    if (activeLocal != null) {
                        val activeKeys = mutableSetOf<String>()
                        for (sbn in activeLocal) {
                            if (isFromShowNotificationsFeature(sbn)) continue

                            val key = "local_${sbn.key}"
                            activeKeys.add(key)

                            onLocalNotificationPosted(sbn)
                        }

                        synchronized(this) {
                            val updatedMap = _rawNotifications.value.toMutableMap()
                            var changed = false
                            val iterator = updatedMap.entries.iterator()
                            while (iterator.hasNext()) {
                                val entry = iterator.next()
                                // Items posted after the snapshot are legitimately missing from it.
                                if (!entry.value.isRemote && !activeKeys.contains(entry.key) && entry.value.postTime <= snapshotTime) {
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
        } else synchronized(this) {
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
    }

    /** Items are built outside the lock; only this commit step takes it. */
    private fun commitItem(key: String, item: OverlayNotificationItem) {
        synchronized(this) {
            val existing = _rawNotifications.value[key]
            val updatedMap = _rawNotifications.value.toMutableMap()
            updatedMap[key] = item
            _rawNotifications.value = updatedMap
            // Consistency checks and remote deltas re-commit items the user already knows about.
            // Only genuinely new content may affect the unseen state.
            if (existing == null || hasNewContent(existing, item)) {
                handleIncomingNotificationKey(key)
            }
        }
    }

    private fun hasNewContent(old: OverlayNotificationItem, new: OverlayNotificationItem): Boolean {
        if (new.postTime < old.postTime) return false
        if (new.title != old.title || new.text != old.text) return true
        val oldLatest = old.messages.lastOrNull()
        val newLatest = new.messages.lastOrNull()
        return newLatest != null && (oldLatest == null ||
                newLatest.timestamp != oldLatest.timestamp || newLatest.text != oldLatest.text)
    }

    /** Incremented on every open/close so delayed "mark as seen" jobs from a previous open session do nothing. */
    private var openSession = 0L

    private val counterResetDelayMs: Long
        get() = app.settingsManager.overlayCounterResetDelaySec.coerceAtLeast(1) * 1000L

    @Synchronized
    fun setOverlayOpen(open: Boolean) {
        if (open) {
            _isOverlayOpen.value = true
            val session = ++openSession

            if (!app.settingsManager.overlayDelayedCounterReset) {
                markAllAsSeen()
                return
            }

            // Delayed reset: only what was unseen at open time is cleared, and only if the overlay
            // is still open (same session) once the delay has passed.
            val keysAtOpen = _unseenKeys.value
            if (keysAtOpen.isEmpty()) return
            scope.launch {
                kotlinx.coroutines.delay(counterResetDelayMs)
                markKeysSeenIfStillOpen(session, keysAtOpen)
            }
        } else {
            _isOverlayOpen.value = false
            openSession++
            // Anything that arrived while open and wasn't visible long enough stays unseen.
            if (pendingOpenReceipts.isNotEmpty()) {
                val unseen = _unseenKeys.value.toMutableSet()
                unseen.addAll(pendingOpenReceipts.keys.filter { _rawNotifications.value.containsKey(it) })
                _unseenKeys.value = unseen
                pendingOpenReceipts.clear()
            }
        }
    }

    @Synchronized
    private fun markKeysSeenIfStillOpen(session: Long, keys: Set<String>) {
        if (!_isOverlayOpen.value || openSession != session) return
        val unseen = _unseenKeys.value.toMutableSet()
        if (unseen.removeAll(keys)) {
            _unseenKeys.value = unseen
        }
    }

    @Synchronized
    fun markAllAsSeen() {
        _unseenKeys.value = emptySet()
        pendingOpenReceipts.clear()
    }

    @Synchronized
    private fun handleIncomingNotificationKey(key: String) {
        if (!_isOverlayOpen.value) {
            pendingOpenReceipts.remove(key)
            val unseen = _unseenKeys.value.toMutableSet()
            unseen.add(key)
            _unseenKeys.value = unseen
            return
        }

        // Overlay is open, so the user can see the notification right away.
        if (!app.settingsManager.overlayDelayedCounterReset) return

        // Delayed reset: it only counts as seen once it was visible for the configured delay.
        val now = System.currentTimeMillis()
        val session = openSession
        pendingOpenReceipts[key] = now
        scope.launch {
            kotlinx.coroutines.delay(counterResetDelayMs)
            synchronized(this@NotificationOverlayManager) {
                if (openSession == session && _isOverlayOpen.value && pendingOpenReceipts[key] == now) {
                    pendingOpenReceipts.remove(key)
                }
            }
        }
    }

    @Suppress("DEPRECATION", "UNCHECKED_CAST")
    private fun extractConversationMessages(
        extras: Bundle,
        defaultSender: String,
        defaultTime: Long
    ): List<OverlayConversationMessage> {
        val result = mutableListOf<OverlayConversationMessage>()
        try {
            val messagesList = (extras.get("android.messages") as? List<*>)
                ?: (extras.getParcelableArrayList<Bundle>("android.messages"))
                ?: (extras.getParcelableArray("android.messages")?.toList())

            messagesList?.forEach { msgObj ->
                val b = msgObj as? Bundle
                if (b != null) {
                    val text = b.getCharSequence("text")?.toString() ?: ""
                    val time = b.getLong("time", defaultTime)
                    var sender: String? = b.getCharSequence("sender")?.toString()
                    if (sender.isNullOrBlank()) {
                        val personBundle = b.getBundle("sender_person")
                        sender = personBundle?.getCharSequence("name")?.toString()
                    }
                    if (text.isNotBlank()) {
                        val isFromUser = sender == null || sender.equals("You", ignoreCase = true) || sender.equals("Me", ignoreCase = true)
                        result.add(
                            OverlayConversationMessage(
                                sender = sender ?: defaultSender,
                                text = text,
                                timestamp = if (time > 0) time else defaultTime,
                                isFromUser = isFromUser
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {}
        return result.distinctBy { "${if (it.isFromUser) "user" else (it.sender ?: "")}_${it.text.trim()}_${it.timestamp}" }
    }

    fun onLocalNotificationPosted(sbn: StatusBarNotification) {
        if (!app.settingsManager.overlayIncludeLocalDevice) return
        if (isFromShowNotificationsFeature(sbn)) return

        val extras = sbn.notification.extras ?: Bundle()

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
        val avatarBitmap: Bitmap? = try {
            val icon = extras.getParcelable<android.graphics.drawable.Icon>(Notification.EXTRA_LARGE_ICON)
            val drawable = icon?.let { de.marcely.notifsyncer.utils.Utils.loadDrawableSafely(it, context) }
            if (drawable is BitmapDrawable) {
                drawable.bitmap
            } else if (drawable != null) {
                de.marcely.notifsyncer.utils.Utils.asBitmap(drawable)
            } else {
                (extras.get(Notification.EXTRA_LARGE_ICON) as? Bitmap)
                    ?: (extras.get(Notification.EXTRA_PICTURE) as? Bitmap)
            }
        } catch (_: Exception) {
            null
        }

        val messages = extractConversationMessages(extras, title.ifBlank { getAppName(sbn.packageName) }, sbn.postTime)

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
            actions = actions
        )

        val notifId = de.marcely.notifsyncer.utils.Utils.getNotificationUniqueId(sbn)
        val item = OverlayNotificationItem(
            key = key,
            packageName = sbn.packageName,
            notificationId = notifId,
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
            isGroupSummary = isGroupSummary(flags),
            actions = actions,
            messages = if (isConversation) messages else emptyList(),
            sbn = sbn,
            remoteState = null
        )

        commitItem(key, item)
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
                            NetPacket.NotificationActionRequest(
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
            actions = actions
        )

        val appIcon: Drawable? = try {
            val brandingBitmap = state.branding.icon
            if (brandingBitmap != null) {
                BitmapDrawable(context.resources, brandingBitmap)
            } else {
                getAppIcon(state.branding.pkgName)
            }
        } catch (_: Exception) {
            getAppIcon(state.branding.pkgName)
        }

        val avatarBitmap: Bitmap? = try {
            state.props.getProp(NotificationProperty.LARGE_ICON)
                ?: (extras.get(Notification.EXTRA_LARGE_ICON) as? Bitmap)
                ?: (extras.get(Notification.EXTRA_PICTURE) as? Bitmap)
                ?: (extras.getByteArray(Notification.EXTRA_LARGE_ICON)?.let { de.marcely.notifsyncer.utils.Utils.asBitmap(it) })
                ?: (extras.getByteArray(Notification.EXTRA_PICTURE)?.let { de.marcely.notifsyncer.utils.Utils.asBitmap(it) })
        } catch (_: Exception) {
            null
        }

        val messages = extractConversationMessages(extras, title.ifBlank { state.branding.name }, postTime)

        val item = OverlayNotificationItem(
            key = key,
            packageName = state.branding.pkgName,
            notificationId = state.id,
            appName = state.branding.name,
            appIcon = appIcon,
            avatarBitmap = avatarBitmap,
            title = title,
            text = text,
            subText = subText,
            postTime = postTime,
            isRemote = true,
            remoteDeviceName = peerName,
            isSocialMedia = isSocial,
            isConversation = isConversation,
            isGroupSummary = isGroupSummary(flags),
            actions = actions,
            messages = if (isConversation) messages else emptyList(),
            sbn = null,
            remoteState = state
        )

        commitItem(key, item)
    }

    @Synchronized
    fun onRemoteNotificationRemoved(pkgName: String, id: Int) {
        val key = "remote_${pkgName}_${id}"
        removeKey(key)
    }

    @Synchronized
    private fun removeKey(key: String) {
        pendingOpenReceipts.remove(key)
        val updatedMap = _rawNotifications.value.toMutableMap()
        if (updatedMap.remove(key) != null) {
            _rawNotifications.value = updatedMap
            val unseen = _unseenKeys.value.toMutableSet()
            unseen.remove(key)
            _unseenKeys.value = unseen
        }
    }

    // Not @Synchronized: the cancel calls below are binder calls and this runs on Main.
    fun dismissNotification(item: OverlayNotificationItem) {
        removeKey(item.key)

        if (app.settingsManager.overlayDismissOnlyInOverlay) {
            return
        }

        val service = syncService
        if (!item.isRemote && item.sbn != null) {
            try {
                if (service != null) {
                    service.cancelNotification(item.sbn.key)
                } else {
                    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.cancel(item.sbn.tag, item.sbn.id)
                }
            } catch (e: Exception) {
                Log.e("NotificationOverlayManager", "Failed to cancel local notification", e)
            }
        } else if (item.isRemote) {
            if (service != null && item.remoteState != null) {
                try {
                    service.renderer.cancel(item.remoteState.branding.pkgName, item.remoteState.id)
                } catch (_: Exception) {}
            }
            // The peer resolves this "remote_<pkg>_<id>" key against its active notifications
            // (see MessengerSyncService.handleSwipeRequest).
            app.connectionManager.sendEvent(NetPacket.NotificationSwipeRequest(item.key))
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
        actions: List<OverlayNotificationAction>
    ): Boolean {
        if (isGroupSummary(flags)) {
            return false
        }

        // MessagingStyle is the canonical marker for a conversation (it's also what Android Auto relies on).
        val template = extras.getString(Notification.EXTRA_TEMPLATE)
        if (template != null && template.endsWith("\$MessagingStyle")) return true

        val messages = extras.get(Notification.EXTRA_MESSAGES)
        val hasMessages = when (messages) {
            is Array<*> -> messages.isNotEmpty()
            is Collection<*> -> messages.isNotEmpty()
            else -> false
        }
        if (hasMessages || extras.containsKey("android.messagingStyleUser")) return true

        if (category == Notification.CATEGORY_MESSAGE) return true

        // Without MessagingStyle or the message category, only a reply action from a known messenger
        // counts. A reply action alone (mail, calendar, ...) or a social app's likes/follows/posts
        // are regular notifications, not conversations.
        val hasReplyAction = actions.any { it.isReply }
        return hasReplyAction && isMessengerPackage(packageName)
    }

    private fun isMessengerPackage(packageName: String): Boolean =
        messengerPackages.contains(packageName.lowercase())

    private val messengerPackages = setOf(
        "com.whatsapp", "com.whatsapp.w4b",
        "org.telegram.messenger", "org.telegram.plus", "org.thunderdog.challegram",
        "com.facebook.orca", "com.facebook.mlite",
        "com.discord",
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms",
        "com.viber.voip", "com.skype.raider",
        "org.thoughtcrime.securesms", "com.signal.app",
        "com.tencent.mm", "jp.naver.line.android", "com.kakao.talk",
        "im.vector.app", "chat.schildi.android", "com.Slack", "com.microsoft.teams",
        "ch.threema.app", "com.wire"
    )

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
