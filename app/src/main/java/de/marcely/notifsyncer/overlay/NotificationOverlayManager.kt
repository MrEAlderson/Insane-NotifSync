package de.marcely.notifsyncer.overlay

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import android.util.Log
import android.util.LruCache
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.notification.NotificationImages
import de.marcely.notifsyncer.network.notification.NotificationProperty
import de.marcely.notifsyncer.network.notification.NotificationPropsContainer
import de.marcely.notifsyncer.network.notification.NotificationsContainer
import de.marcely.notifsyncer.network.notification.SerializedBundle
import de.marcely.notifsyncer.network.notification.SerializedNotificationAction
import de.marcely.notifsyncer.sync.MessengerSyncService
import de.marcely.notifsyncer.utils.Utils
import de.marcely.notifsyncer.utils.supervisedScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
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

/** A MessagingStyle participant as read from local (android.app.Person) or synced extras. */
private data class ParsedPerson(val name: String?, val key: String?, val avatar: Bitmap?)

class NotificationOverlayManager(private val context: Context) {
    private val scope = supervisedScope("NotificationOverlayManager", Dispatchers.Default)
    private val app = context.applicationContext as MessengerApp

    private val appNameCache = ConcurrentHashMap<String, String>()
    private val appIconCache = LruCache<String, Drawable>(60)

    private val _rawNotifications = MutableStateFlow<Map<String, OverlayNotificationItem>>(emptyMap())
    val rawNotifications: StateFlow<Map<String, OverlayNotificationItem>> = _rawNotifications

    private val _unseenKeys = MutableStateFlow<Set<String>>(emptySet())
    val unseenKeys: StateFlow<Set<String>> = _unseenKeys

    private val _isOverlayOpen = MutableStateFlow(false)
    val isOverlayOpen: StateFlow<Boolean> = _isOverlayOpen

    /**
     * Read marks per conversation (see [OverlayNotificationItem.getConversationKey]): the latest
     * incoming message time the user has played or replied to. Newer messages make it unread again.
     */
    private val _readMarks = MutableStateFlow<Map<String, Long>>(emptyMap())
    val readMarks: StateFlow<Map<String, Long>> = _readMarks

    /**
     * Conversations that get the "not seen" dot in the open notification center: the ones still
     * unseen (per the counter, so "Delayed Counter Reset" applies) when it was opened, plus the
     * ones that arrived while it was open. Recomputed on every open.
     */
    private val _notSeenConversations = MutableStateFlow<Set<String>>(emptySet())
    val notSeenConversations: StateFlow<Set<String>> = _notSeenConversations

    /**
     * Replies sent from the overlay, per conversation, so they stay in the conversation's history
     * (the card and the panel come and go; this doesn't).
     */
    private val _sentReplies = MutableStateFlow<Map<String, List<OverlayConversationMessage>>>(emptyMap())
    val sentReplies: StateFlow<Map<String, List<OverlayConversationMessage>>> = _sentReplies

    /** When you last replied to a conversation (conversation key -> time). */
    private val lastReplyAt = ConcurrentHashMap<String, Long>()

    /** How long replies sent from the overlay are kept in a conversation's history. */
    private val replyRetentionMs = 30 * 60_000L

    /**
     * When the overlay last acted on a conversation in the source app (reply or mark-as-read),
     * conversation key -> time. Messengers clear their notification in response; such a removal
     * was caused by us, not by the user, so the card stays.
     */
    private val lastOverlayActionAt = ConcurrentHashMap<String, Long>()

    /** A removal this soon after the overlay acted on the conversation counts as caused by it. */
    private val selfCausedRemovalWindowMs = 60_000L

    /** Conversation currently shown as a heads-up banner, or null. */
    private val _headsUp = MutableStateFlow<OverlayNotificationItem?>(null)
    val headsUp: StateFlow<OverlayNotificationItem?> = _headsUp

    /** Items dismissed in the overlay but not yet dismissed for real, so they can still be undone. */
    private val _pendingDismissals = MutableStateFlow<List<OverlayNotificationItem>>(emptyList())
    val pendingDismissals: StateFlow<List<OverlayNotificationItem>> = _pendingDismissals
    private var pendingDismissJob: Job? = null

    /** Conversation the user asked to reply to from outside the panel (heads-up); the panel's card picks it up. */
    private val _replyRequest = MutableStateFlow<String?>(null)
    val replyRequest: StateFlow<String?> = _replyRequest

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

    val filteredNotifications: StateFlow<List<OverlayNotificationItem>> = combine(
        _rawNotifications,
        app.settingsManager.overlayIncludeLocalDeviceFlow,
        app.settingsManager.overlayContentTypesFlow,
        _pendingDismissals
    ) { notifications, includeLocal, contentTypes, pending ->
        val hiddenKeys = pending.mapTo(HashSet()) { it.key }
        val candidates = notifications.values.filter { it.key !in hiddenKeys }
        try {
            filterNotifications(candidates, includeLocal, contentTypes)
        } catch (e: Exception) {
            // Thrown further, the notification center would never change again.
            Log.e("NotificationOverlayManager", "Failed to filter the notifications", e)
            candidates.filter { it.isRemote || includeLocal }.sortedByDescending { it.postTime }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val unseenCount: StateFlow<Int> = combine(
        filteredNotifications,
        _unseenKeys,
        _rawNotifications
    ) { filtered, unseen, raw ->
        // Copies of one conversation (local + remote, or several notification IDs) are shown as a
        // single card, so they also count once.
        val unseenConversations = unseen.mapNotNullTo(HashSet()) { raw[it]?.getConversationKey() }
        filtered.count { it.getConversationKey() in unseenConversations }
    }.stateIn(scope, SharingStarted.Eagerly, 0)

    private fun currentFilteredNotifications(map: Map<String, OverlayNotificationItem>): List<OverlayNotificationItem> {
        val hiddenKeys = _pendingDismissals.value.mapTo(HashSet()) { it.key }
        return filterNotifications(
            map.values.filter { it.key !in hiddenKeys },
            app.settingsManager.overlayIncludeLocalDevice,
            app.settingsManager.overlayContentTypes
        )
    }

    private fun filterNotifications(
        items: Collection<OverlayNotificationItem>,
        includeLocal: Boolean,
        contentTypes: Set<OverlayContentType>
    ): List<OverlayNotificationItem> {
        val visible = items.filter { item -> item.isRemote || includeLocal }
        val conversations = visible.filter { it.isConversation }

        // A ringing timer comes as an extra, empty notification next to the timer's own (which
        // then counts past zero with its buttons): the timer card says it all.
        val timerCards = visible.filter { it.kind == OverlayItemKind.TIMER && !it.clock.ringing }
            .mapTo(HashSet()) { it.isRemote to it.packageName }

        // Groups that have a notification of their own to show: their summary adds nothing.
        val groupsWithChildren = visible.filter { !it.isGroupSummary && it.groupKey != null }
            .mapTo(HashSet()) { Triple(it.isRemote, it.packageName, it.groupKey) }

        val list = visible.filter { item ->
            if (!item.isConversation && isCoveredByConversation(item, visible, conversations)) {
                return@filter false
            }
            if (item.isGroupSummary && Triple(item.isRemote, item.packageName, item.groupKey) in groupsWithChildren) {
                return@filter false
            }
            if (item.clock.ringing && !item.clock.running && item.kind == OverlayItemKind.TIMER && (item.isRemote to item.packageName) in timerCards) {
                return@filter false
            }
            val type = when {
                item.kind != OverlayItemKind.NORMAL -> OverlayContentType.TIMERS_ALARMS
                item.isConversation -> OverlayContentType.CONVERSATIONS
                else -> OverlayContentType.OTHER
            }
            type in contentTypes
        }

        // One card per notification, and for conversations one card per conversation (like Android
        // Auto), even if it exists on both devices or under several notification IDs.
        val deduplicated = mutableMapOf<String, OverlayNotificationItem>()
        for (item in list.sortedByDescending { it.postTime }) {
            val dedupeKey = item.getConversationKey()
            val existing = deduplicated[dedupeKey]
            if (existing == null || isBetterCopy(item, existing)) {
                deduplicated[dedupeKey] = item
            }
        }

        return deduplicated.values.sortedByDescending { it.postTime }
    }

    private fun isBetterCopy(candidate: OverlayNotificationItem, current: OverlayNotificationItem): Boolean {
        if (candidate.isConversation != current.isConversation) return candidate.isConversation
        val candidateLatest = candidate.getLatestIncomingTime()
        val currentLatest = current.getLatestIncomingTime()
        if (candidateLatest != currentLatest) return candidateLatest > currentLatest
        if (candidate.messages.size != current.messages.size) return candidate.messages.size > current.messages.size
        val candidateHasReply = candidate.actions.any { it.isReply }
        val currentHasReply = current.actions.any { it.isReply }
        if (candidateHasReply != currentHasReply) return candidateHasReply
        return candidate.isRemote && !current.isRemote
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

        if (item.isGroupSummary) {
            val siblings = visible.filter { it !== item && it.packageName == item.packageName && it.isRemote == item.isRemote }
            // With a known group key, only children of the same group make the summary redundant.
            val relevant = if (item.groupKey != null) siblings.filter { it.groupKey == null || it.groupKey == item.groupKey } else siblings
            if (relevant.isNotEmpty()) return true
        }

        val text = item.text.normalizedForMatch()
        val title = item.title.normalizedForMatch()
        if (text.isEmpty()) return false

        return sameApp.any { convo ->
            val convoTitle = (convo.conversationTitle ?: convo.title).normalizedForMatch()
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

    private fun String.normalizedForMatch(): String = trim().lowercase().replace(whitespaceRun, " ")

    fun isFromShowNotificationsFeature(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == context.packageName) return true
        val extras = sbn.notification.extras ?: Bundle()
        if (extras.getBoolean("de.marcely.notifsyncer.IS_MIRRORED", false)) return true
        // Only the marker: the same app and ID on both devices are two different notifications.
        return extras.getBoolean(de.marcely.notifsyncer.sync.MirrorRenderer.EXTRA_IS_MIRRORED, false)
    }

    /** Asked for from many places at once: one check after another, and one for all that wait. */
    private val checkRequests = Channel<Unit>(Channel.CONFLATED)

    fun checkConsistency() {
        checkRequests.trySend(Unit)
    }

    /**
     * Held while local notifications are read and put in, from the look at the system's list until
     * the last one: otherwise one removed or updated meanwhile would come back as it was. Never
     * taken on the main thread, nor while holding this manager's own lock.
     */
    private val localUpdates = Any()

    // Not @Synchronized: the activeNotifications binder call and per-item bitmap work must not run
    // under the lock that UI calls on Main (setOverlayOpen, markAllAsSeen) also need. Only the
    // map updates take the lock.
    private fun performConsistencyCheck() {
        val includeLocal = app.settingsManager.overlayIncludeLocalDevice
        val service = syncService

        if (includeLocal) {
            if (service != null) {
                try { synchronized(localUpdates) {
                    val snapshotTime = System.currentTimeMillis()
                    val activeLocal = service.activeNotifications
                    if (activeLocal != null) {
                        val activeKeys = mutableSetOf<String>()
                        for (sbn in activeLocal) {
                            if (isFromShowNotificationsFeature(sbn)) continue

                            val key = "local_${sbn.key}"
                            activeKeys.add(key)

                            // Already showing on the device: load it without a pop-up.
                            onLocalNotificationPosted(sbn, isLive = false)
                        }

                        synchronized(this) {
                            val updatedMap = _rawNotifications.value.toMutableMap()
                            var changed = false
                            val iterator = updatedMap.entries.iterator()
                            while (iterator.hasNext()) {
                                val entry = iterator.next()
                                // Items posted after the snapshot are legitimately missing from it.
                                if (!entry.value.isRemote && !entry.value.isRetained && !activeKeys.contains(entry.key) && entry.value.postTime <= snapshotTime) {
                                    iterator.remove()
                                    changed = true
                                }
                            }
                            if (changed) {
                                _rawNotifications.value = updatedMap
                                val unseen = _unseenKeys.value.toMutableSet()
                                unseen.retainAll(updatedMap.keys)
                                _unseenKeys.value = unseen
                                dropHeadsUpIfGone(updatedMap)
                            }
                        }
                    }
                } } catch (e: Exception) {
                    Log.e("NotificationOverlayManager", "Error checking active local notification consistency", e)
                    requestListenerRebind()
                }
            } else {
                requestListenerRebind()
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
                dropHeadsUpIfGone(updatedMap)
            }
        }
    }

    private fun requestListenerRebind() {
        val currentTime = System.currentTimeMillis()
        if (currentTime - lastRebindAttemptTime <= 3000L) return
        lastRebindAttemptTime = currentTime
        try {
            android.service.notification.NotificationListenerService.requestRebind(
                android.content.ComponentName(context, MessengerSyncService::class.java)
            )
        } catch (e: Exception) {
            Log.e("NotificationOverlayManager", "Failed to request rebind for MessengerSyncService", e)
        }
    }

    /** Items are built outside the lock; only this commit step takes it. */
    private fun commitItem(key: String, item: OverlayNotificationItem, allowHeadsUp: Boolean = true) {
        synchronized(this) {
            val existing = _rawNotifications.value[key]
            val updatedMap = _rawNotifications.value.toMutableMap()
            updatedMap[key] = item
            // A live copy of a conversation supersedes the copies kept after their removal.
            if (item.isConversation) {
                val conversationKey = item.getConversationKey()
                updatedMap.entries.removeAll { (k, v) -> k != key && v.isRetained && v.getConversationKey() == conversationKey }
            }
            _rawNotifications.value = updatedMap
            // Consistency checks and remote deltas re-commit items the user already knows about.
            // Only genuinely new content may affect the unseen state or pop up a heads-up.
            val isNew = existing == null || hasNewContent(existing, item)
            if (isNew) {
                handleIncomingNotificationKey(key)
            }
            updateHeadsUp(item, isNew && allowHeadsUp, updatedMap)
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

    // ---- Heads-up -------------------------------------------------------------------------------

    /** When the current connection to the other device was established. */
    @Volatile
    private var connectedSince = 0L

    init {
        scope.launch {
            for (request in checkRequests) {
                try {
                    performConsistencyCheck()
                } catch (e: Exception) {
                    Log.e("NotificationOverlayManager", "Consistency check failed", e)
                } catch (e: LinkageError) {
                    Log.e("NotificationOverlayManager", "Consistency check failed", e)
                }
            }
        }
        scope.launch {
            var previous: ConnectionStatus? = null
            app.connectionManager.connectionStatus.collect { status ->
                // A new connection, or another peer.
                if (status is ConnectionStatus.Connected && status != previous) {
                    connectedSince = System.currentTimeMillis()
                }
                previous = status
            }
        }
    }

    /**
     * Whether a remote notification just arrived (may pop up) rather than having existed already.
     * After connecting, the other device sends all its notifications once; this version of the
     * app marks those (EXTRA_INITIAL_SYNC). An older sender can't, so for it the notification's
     * own time is compared with the moment of connecting instead.
     */
    private fun isRemoteArrival(extras: Bundle, item: OverlayNotificationItem): Boolean {
        if (extras.getBoolean(NotificationProperty.EXTRA_SYNC_METADATA, false)) {
            return !extras.getBoolean(NotificationProperty.EXTRA_INITIAL_SYNC, false)
        }
        return item.getLatestIncomingTime() >= connectedSince
    }

    /** Set by the heads-up UI while the user plays or replies in it; it then isn't replaced. */
    @Volatile
    var isHeadsUpBusy = false

    /** Only messages that arrived this recently pop up; older ones are backlog (e.g. on startup). */
    private val headsUpMaxAgeMs = 60_000L

    /**
     * Key of the ringing notification that opened the current pop-up: the pop-up stays while it
     * rings and goes once it stops (that notification goes away).
     */
    @Volatile
    private var headsUpRingingKey: String? = null

    /** An alarm going off or a timer running out pops up (and stays) like Android's alarm screen. */
    private fun showRingingHeadsUp(item: OverlayNotificationItem, map: Map<String, OverlayNotificationItem>) {
        if (!app.settingsManager.overlayEnabled || !app.settingsManager.overlayClockHeadsUpEnabled || _isOverlayOpen.value) return
        // Only what the notification center would show (Timers & Alarms switched on there).
        val shown = currentFilteredNotifications(map)
        val target = if (item.kind == OverlayItemKind.TIMER && !item.clock.running) {
            // The timer's own card (live overtime, its buttons) rather than the empty "ringing" one.
            shown.firstOrNull { it.kind == OverlayItemKind.TIMER && !it.clock.ringing && it.isRemote == item.isRemote && it.packageName == item.packageName }
                ?: shown.firstOrNull { it.key == item.key }
        } else {
            shown.firstOrNull { it.key == item.key }
        } ?: return
        headsUpRingingKey = item.key
        isHeadsUpBusy = false
        _headsUp.value = target
    }

    private fun updateHeadsUp(item: OverlayNotificationItem, isNew: Boolean, map: Map<String, OverlayNotificationItem>) {
        val current = _headsUp.value
        if (isNew && item.clock.ringing) {
            showRingingHeadsUp(item, map)
            return
        }
        // A ringing alarm's pop-up isn't replaced by a message's.
        val ringingShown = headsUpRingingKey?.let { map.containsKey(it) } == true && current != null
        val isNewIncomingMessage = isNew && item.isConversation &&
                item.messages.lastOrNull()?.isFromUser != true &&
                System.currentTimeMillis() - item.getLatestIncomingTime() < headsUpMaxAgeMs

        if (!isNewIncomingMessage) {
            // Keep the banner's content fresh (e.g. the user's reply shows up in it).
            if (current != null && current.getConversationKey() == item.getConversationKey()) {
                _headsUp.value = currentFilteredNotifications(map).firstOrNull { it.getConversationKey() == current.getConversationKey() } ?: current
            }
            return
        }
        if (!app.settingsManager.overlayEnabled || !app.settingsManager.overlayHeadsUpEnabled || _isOverlayOpen.value) return
        if (isHeadsUpBusy && current != null && current.getConversationKey() != item.getConversationKey()) return
        if (ringingShown) return
        headsUpRingingKey = null

        // Only conversations the notification center would show, as the copy it would show.
        val shown = currentFilteredNotifications(map).firstOrNull { it.getConversationKey() == item.getConversationKey() } ?: return
        _headsUp.value = shown
    }

    /** The user swiped the banner away: that conversation doesn't count as unseen in the icon's counter. */
    @Synchronized
    fun dismissHeadsUpAsSeen() {
        val current = _headsUp.value
        if (current != null) {
            val conversationKey = current.getConversationKey()
            val sameConversation = _rawNotifications.value.values
                .filter { it.getConversationKey() == conversationKey }.mapTo(HashSet()) { it.key }
            sameConversation.add(current.key)
            sameConversation.forEach { pendingOpenReceipts.remove(it) }
            if (_unseenKeys.value.any { it in sameConversation }) {
                _unseenKeys.value = _unseenKeys.value - sameConversation
            }
        }
        dismissHeadsUp()
    }

    fun dismissHeadsUp() {
        _headsUp.value = null
        isHeadsUpBusy = false
        headsUpRingingKey = null
    }

    private fun dropHeadsUpIfGone(map: Map<String, OverlayNotificationItem>) {
        val current = _headsUp.value ?: return
        // A ringing pop-up goes when the ringing stops, even if the timer's card stays.
        val ringingStopped = headsUpRingingKey?.let { !map.containsKey(it) } == true
        if (!map.containsKey(current.key) || ringingStopped) {
            _headsUp.value = null
            headsUpRingingKey = null
        }
    }

    /** Opens the conversation for a (typed) reply in the notification center; see [replyRequest]. */
    fun requestReply(item: OverlayNotificationItem) {
        _replyRequest.value = item.getConversationKey()
    }

    fun consumeReplyRequest(conversationKey: String) {
        if (_replyRequest.value == conversationKey) _replyRequest.value = null
    }

    /** Conversation to show expanded when the notification center opens from the heads-up. */
    private val _expandRequest = MutableStateFlow<String?>(null)
    val expandRequest: StateFlow<String?> = _expandRequest

    fun requestExpand(item: OverlayNotificationItem) {
        _expandRequest.value = item.getConversationKey()
    }

    fun consumeExpandRequest(conversationKey: String) {
        if (_expandRequest.value == conversationKey) _expandRequest.value = null
    }

    /** Conversation whose sent places the notification center is to offer (heads-up "Navigate"). */
    private val _navigationRequest = MutableStateFlow<String?>(null)
    val navigationRequest: StateFlow<String?> = _navigationRequest

    fun requestNavigation(item: OverlayNotificationItem) {
        _navigationRequest.value = item.getConversationKey()
    }

    fun consumeNavigationRequest(conversationKey: String) {
        if (_navigationRequest.value == conversationKey) _navigationRequest.value = null
    }

    // ---- Read state -----------------------------------------------------------------------------

    /**
     * Whether a card shows the "not seen" dot: it must be in [notSeen] (see [notSeenConversations])
     * and must not have been played or replied to since its latest message.
     */
    fun isUnread(
        item: OverlayNotificationItem,
        marks: Map<String, Long> = _readMarks.value,
        notSeen: Set<String> = _notSeenConversations.value
    ): Boolean {
        val conversationKey = item.getConversationKey()
        if (conversationKey !in notSeen) return false
        val mark = marks[conversationKey] ?: return true
        return item.getLatestIncomingTime() > mark
    }

    /**
     * Sends [text] through [action] of [item]. False if it couldn't be sent: then nothing is
     * recorded, and the user has to be told. True means it is on its way; should the other device
     * fail to deliver it, [onActionResult] tells the user.
     */
    fun sendReply(item: OverlayNotificationItem, action: OverlayNotificationAction, text: String): Boolean {
        val conversationKey = item.getConversationKey()
        // Before sending: the messenger may clear its notification right away, and the card has to
        // stay then (see removeOrRetain).
        val before = lastOverlayActionAt.put(conversationKey, System.currentTimeMillis())
        val isSent = try {
            action.onPerform(text)
        } catch (e: Exception) {
            Log.e("NotificationOverlayManager", "Failed to send a reply", e)
            false
        }
        if (!isSent) {
            if (before != null) lastOverlayActionAt[conversationKey] = before else lastOverlayActionAt.remove(conversationKey)
            return false
        }
        recordSentReply(item, text)
        return true
    }

    private class PendingReply(val text: String, val sentAt: Long)

    /** Replies the other device hasn't confirmed yet, by request ID. */
    private val pendingReplies = ConcurrentHashMap<Long, PendingReply>()
    private val lastRequestId = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())

    /** Presses a button of a remote notification, or replies with [replyText]. False if it isn't connected. */
    private fun performRemoteAction(pkgName: String, notificationId: Int, index: Int, replyText: String?): Boolean {
        val wantsResult = replyText != null && app.connectionManager.peerSupports(ConnectionManager.FEATURE_ACTION_RESULT)
        val requestId = if (wantsResult) lastRequestId.incrementAndGet() else 0L
        if (replyText != null && wantsResult) pendingReplies[requestId] = PendingReply(replyText, System.currentTimeMillis())
        val isSent = app.connectionManager.sendEvent(
            NetPacket.NotificationActionRequest(pkgName, notificationId, index, replyText, requestId = requestId)
        )
        if (!isSent) {
            pendingReplies.remove(requestId)
        } else if (wantsResult) {
            scope.launch {
                delay(REPLY_RESULT_WAIT_MS)
                if (pendingReplies.remove(requestId) != null) {
                    tellUser(R.string.reply_not_confirmed)
                }
            }
        }
        return isSent
    }

    /** The other device answered whether it could send a reply. */
    fun onActionResult(result: NetPacket.NotificationActionResult) {
        val reply = pendingReplies.remove(result.requestId) ?: return
        if (result.success) return
        synchronized(this) {
            // It isn't part of the conversation after all.
            _sentReplies.value = _sentReplies.value.mapValues { (_, replies) ->
                val index = replies.indexOfLast { it.text == reply.text && it.timestamp >= reply.sentAt }
                if (index < 0) replies else replies.filterIndexed { i, _ -> i != index }
            }
        }
        tellUser(R.string.reply_not_sent_gone)
    }

    private fun tellUser(@androidx.annotation.StringRes message: Int) {
        scope.launch(Dispatchers.Main) {
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Records a reply sent from the overlay: it is shown in the conversation's history, the
     * conversation counts as read here, and it is kept even if the app removes its notification.
     * The app's own mark-as-read is not used: messengers clear their notification with it.
     */
    private fun recordSentReply(item: OverlayNotificationItem, text: String) {
        val conversationKey = item.getConversationKey()
        val now = System.currentTimeMillis()
        lastReplyAt[conversationKey] = now
        lastOverlayActionAt[conversationKey] = now
        synchronized(this) {
            val current = _sentReplies.value
            val cutoff = now - replyRetentionMs
            // Replies stay while their conversation is still shown, otherwise for a while.
            val shown = _rawNotifications.value.values.mapTo(HashSet()) { it.getConversationKey() }
            val updated = current.filterKeys { it in shown || (lastReplyAt[it] ?: 0L) >= cutoff }.toMutableMap()
            updated[conversationKey] = (current[conversationKey].orEmpty() + OverlayConversationMessage(
                sender = "You",
                text = text,
                timestamp = now,
                isFromUser = true
            )).takeLast(20)
            _sentReplies.value = updated
        }
        markAsRead(item, notifySource = false)
    }

    /** Drops the times of replies and actions that no longer make a difference. */
    private fun forgetOldActions() {
        val now = System.currentTimeMillis()
        lastOverlayActionAt.values.removeAll { it < now - selfCausedRemovalWindowMs }
        lastReplyAt.values.removeAll { it < now - replyRetentionMs }
    }

    /** The overlay just replied to or marked this conversation read in the source app. */
    private fun wasActedOnRecently(item: OverlayNotificationItem): Boolean =
        item.isConversation &&
            (lastOverlayActionAt[item.getConversationKey()] ?: 0L) >= System.currentTimeMillis() - selfCausedRemovalWindowMs

    /**
     * The app removed a notification: drop it, unless the removal was caused by the overlay itself
     * (it replied to the conversation or marked it read, and the messenger cleared its notification
     * in response). Then it stays, marked as retained, until the user swipes it away or a newer
     * notification of the conversation replaces it.
     */
    @Synchronized
    private fun removeOrRetain(key: String) {
        val item = _rawNotifications.value[key] ?: return
        if (!item.isRetained && wasActedOnRecently(item)) {
            val updatedMap = _rawNotifications.value.toMutableMap()
            updatedMap[key] = item.copy(isRetained = true)
            _rawNotifications.value = updatedMap
            pendingOpenReceipts.remove(key)
            if (key in _unseenKeys.value) _unseenKeys.value = _unseenKeys.value - key
            return
        }
        removeKey(key)
    }

    /**
     * Marks the conversation as read in the overlay and, like Android Auto, in the source app
     * through its mark-as-read action (if it has one). Called after Play finished or a reply.
     */
    fun markAsRead(item: OverlayNotificationItem, notifySource: Boolean = true) {
        synchronized(this) {
            // The app runs for weeks: only the latest marks are kept, or those still needed.
            val marks = _readMarks.value.toMutableMap()
            marks.remove(item.getConversationKey())
            marks[item.getConversationKey()] = item.getLatestIncomingTime()
            if (marks.size > MAX_READ_MARKS) {
                val shown = _rawNotifications.value.values.mapTo(HashSet()) { it.getConversationKey() }
                for (key in marks.keys.toList()) {
                    if (marks.size <= MAX_READ_MARKS) break
                    if (key !in shown && key != item.getConversationKey()) marks.remove(key)
                }
            }
            _readMarks.value = marks
            forgetOldActions()

            val unseen = _unseenKeys.value
            val conversationKey = item.getConversationKey()
            val sameConversation = _rawNotifications.value.values.filter { it.getConversationKey() == conversationKey }.mapTo(HashSet()) { it.key }
            if (unseen.any { it in sameConversation }) {
                _unseenKeys.value = unseen - sameConversation
            }
        }
        if (notifySource) {
            val markAsRead = item.actions.firstOrNull { it.isMarkAsRead } ?: return
            // The messenger usually clears its notification now; the card must stay (see removeOrRetain).
            lastOverlayActionAt[item.getConversationKey()] = System.currentTimeMillis()
            try {
                if (!markAsRead.onPerform(null)) Log.w("NotificationOverlayManager", "Couldn't mark it as read in the app")
            } catch (e: Exception) {
                Log.e("NotificationOverlayManager", "Failed to perform mark-as-read action", e)
            }
        }
    }

    // ---- Seen / unseen counter ------------------------------------------------------------------

    /** Incremented on every open/close so delayed "mark as seen" jobs from a previous open session do nothing. */
    private var openSession = 0L

    private val counterResetDelayMs: Long
        get() = (app.settingsManager.overlayCounterResetDelaySec.coerceAtLeast(0.1f) * 1000F).toLong()

    @Synchronized
    fun setOverlayOpen(open: Boolean) {
        if (open) {
            // Snapshot before the counter is reset below: what wasn't seen yet keeps its dot for
            // this open session. With a delayed reset, things closed too early are still unseen
            // and so get the dot again next time.
            val raw = _rawNotifications.value
            _notSeenConversations.value = _unseenKeys.value.mapNotNullTo(HashSet()) { raw[it]?.getConversationKey() }

            _isOverlayOpen.value = true
            _headsUp.value = null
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
                delay(counterResetDelayMs)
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
            // The undo bar disappears with the panel, so pending dismissals become final.
            scope.launch(Dispatchers.Main) { commitPendingDismissals() }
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

        // It appeared while the notification center was open: dot it for this session.
        _rawNotifications.value[key]?.getConversationKey()?.let { conversationKey ->
            _notSeenConversations.value = _notSeenConversations.value + conversationKey
        }

        // Overlay is open, so the user can see the notification right away.
        if (!app.settingsManager.overlayDelayedCounterReset) return

        // Delayed reset: it only counts as seen once it was visible for the configured delay.
        val now = System.currentTimeMillis()
        val session = openSession
        pendingOpenReceipts[key] = now
        scope.launch {
            delay(counterResetDelayMs)
            synchronized(this@NotificationOverlayManager) {
                if (openSession == session && _isOverlayOpen.value && pendingOpenReceipts[key] == now) {
                    pendingOpenReceipts.remove(key)
                }
            }
        }
    }

    // ---- Parsing --------------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun readPerson(bundle: Bundle?, key: String): ParsedPerson? {
        if (bundle == null) return null

        // Local notifications: a real android.app.Person.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val person = try { bundle.get(key) as? android.app.Person } catch (_: Exception) { null }
            if (person != null) {
                val avatar = try {
                    person.icon?.let { Utils.loadDrawableSafely(it, context) }?.let { drawable ->
                        if (drawable is BitmapDrawable) drawable.bitmap else Utils.asBitmap(drawable)
                    }
                } catch (_: Exception) { null }
                return ParsedPerson(person.name?.toString(), person.key ?: person.uri, avatar)
            }
        }

        // Synced notifications: the name, plus a sibling bundle with the person's data.
        val data = try { bundle.getBundle(key + SerializedBundle.PERSON_DATA_SUFFIX) } catch (_: Exception) { null }
        if (data != null) {
            val avatar = try { data.getByteArray("icon")?.let { Utils.asBitmap(it) } } catch (_: Exception) { null }
            return ParsedPerson(data.getString("name"), data.getString("key") ?: data.getString("uri"), avatar)
        }
        val name = try { bundle.getCharSequence(key)?.toString() } catch (_: Exception) { null }
        return name?.let { ParsedPerson(it, null, null) }
    }

    @Suppress("DEPRECATION")
    private fun extractConversationMessages(
        extras: Bundle,
        defaultSender: String,
        defaultTime: Long
    ): List<OverlayConversationMessage> {
        // Who "the user" is in this conversation (MessagingStyle's user / self display name).
        val self = readPerson(extras, Notification.EXTRA_MESSAGING_PERSON)
        val selfName = (extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)?.toString() ?: self?.name)
            ?.trim()?.takeIf { it.isNotEmpty() }
        val selfKey = self?.key

        val result = mutableListOf<OverlayConversationMessage>()
        try {
            val messagesList = (extras.get(Notification.EXTRA_MESSAGES) as? List<*>)
                ?: (extras.getParcelableArrayList<Bundle>(Notification.EXTRA_MESSAGES))
                ?: (extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.toList())

            messagesList?.forEach { msgObj ->
                val b = msgObj as? Bundle ?: return@forEach
                val text = b.getCharSequence("text")?.toString() ?: ""
                // Images and stickers: bytes sent by the other device, or the app's own URI here.
                val imageMime = b.getString("type")?.takeIf { NotificationImages.isImageMime(it) }
                val imageBytes = if (imageMime != null) b.getByteArray(NotificationImages.MESSAGE_IMAGE_KEY) else null
                @Suppress("DEPRECATION")
                val imageUri = if (imageMime != null && imageBytes == null) b.get("uri") as? android.net.Uri else null
                if (text.isBlank() && imageBytes == null && imageUri == null) return@forEach
                val time = b.getLong("time", defaultTime)
                val person = readPerson(b, "sender_person")
                val sender = b.getCharSequence("sender")?.toString()?.takeIf { it.isNotBlank() } ?: person?.name

                // MessagingStyle: a message without a sender is the user's own. Otherwise compare
                // with the user's identity; the English "You"/"Me" check is a last resort only.
                val isFromUser = when {
                    sender == null && person == null -> true
                    selfKey != null && person?.key == selfKey -> true
                    selfName != null && sender != null -> sender.trim().equals(selfName, ignoreCase = true)
                    else -> sender.equals("You", ignoreCase = true) || sender.equals("Me", ignoreCase = true)
                }
                result.add(
                    OverlayConversationMessage(
                        sender = sender ?: defaultSender,
                        text = text,
                        timestamp = if (time > 0) time else defaultTime,
                        isFromUser = isFromUser,
                        senderKey = person?.key,
                        senderAvatar = person?.avatar,
                        imageBytes = imageBytes,
                        imageUri = imageUri,
                        imageMime = imageMime
                    )
                )
            }
        } catch (_: Exception) {}
        return result.distinctBy { "${if (it.isFromUser) "user" else (it.sender ?: "")}_${it.text.trim()}_${it.timestamp}" }
    }

    private fun isGroupConversation(extras: Bundle, messages: List<OverlayConversationMessage>): Boolean {
        if (extras.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION)) {
            return extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        }
        // Older MessagingStyle versions: a group has more than one other participant.
        return messages.filter { !it.isFromUser }.mapNotNull { it.senderKey ?: it.sender }.distinct().size > 1
    }

    /**
     * [isLive] is false when an already existing notification is loaded (startup, consistency
     * check); only live arrivals may pop up a heads-up.
     */
    @Suppress("DEPRECATION")
    fun onLocalNotificationPosted(sbn: StatusBarNotification, isLive: Boolean = true) = synchronized(localUpdates) {
        putLocalNotification(sbn, isLive)
    }

    @Suppress("DEPRECATION")
    private fun putLocalNotification(sbn: StatusBarNotification, isLive: Boolean) {
        if (!app.settingsManager.overlayIncludeLocalDevice) return
        if (isFromShowNotificationsFeature(sbn)) return
        // Android's own status notifications (USB, "app is displaying over other apps", ...) and
        // the summaries it bundles by itself (hidden FLAG_AUTOGROUP_SUMMARY) aren't messages.
        if (sbn.packageName == "android" || sbn.packageName == "com.android.systemui") return
        if (sbn.notification.flags and 0x400 != 0) return

        val extras = sbn.notification.extras ?: Bundle()

        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
        val title = rawTitle ?: getAppName(sbn.packageName)

        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString()
            ?: sbn.notification.tickerText?.toString()
            ?: ""

        // Timers / stopwatches drawn in the clock app's own layout (live time, lap counter).
        val clockLayout = ClockViews.get(context, sbn)

        // Without a title or text of its own the card would only show the app name.
        if (rawTitle.isNullOrBlank() && text.isBlank() && clockLayout == null) return
        if (title.equals("You", ignoreCase = true) || title.equals("Me", ignoreCase = true)) return

        val key = "local_${sbn.key}"
        val isSocial = isSocialMediaApp(sbn.packageName, sbn.notification.category, extras)
        val appIcon = getAppIcon(sbn.packageName)
        val avatarBitmap: Bitmap? = try {
            val icon = extras.getParcelable<android.graphics.drawable.Icon>(Notification.EXTRA_LARGE_ICON)
            val drawable = icon?.let { Utils.loadDrawableSafely(it, context) }
            if (drawable is BitmapDrawable) {
                drawable.bitmap
            } else if (drawable != null) {
                Utils.asBitmap(drawable)
            } else {
                // Not EXTRA_PICTURE: a photo cropped into the small avatar; it's shown as a picture instead.
                extras.get(Notification.EXTRA_LARGE_ICON) as? Bitmap
            }
        } catch (_: Exception) {
            null
        }
        val pictureBitmap: Bitmap? = try {
            (extras.get(Notification.EXTRA_PICTURE) as? Bitmap)
                ?: (extras.get(NotificationImages.EXTRA_PICTURE_ICON) as? android.graphics.drawable.Icon)
                    ?.let { Utils.loadDrawableSafely(it, context) }
                    ?.let { if (it is BitmapDrawable) it.bitmap else Utils.asBitmap(it) }
        } catch (_: Exception) {
            null
        }

        val messages = extractConversationMessages(extras, title.ifBlank { getAppName(sbn.packageName) }, sbn.postTime)

        val actions = mutableListOf<OverlayNotificationAction>()
        sbn.notification.actions?.forEach { action ->
            val isReply = action.remoteInputs?.any { it.resultKey != null } == true
            actions.add(
                OverlayNotificationAction(
                    title = action.title?.toString() ?: context.getString(R.string.card_action),
                    isReply = isReply,
                    semanticAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) action.semanticAction else 0,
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

        val notifId = Utils.getNotificationUniqueId(sbn)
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
            isGroupConversation = isConversation && isGroupConversation(extras, messages),
            conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
            shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) sbn.notification.shortcutId else null,
            groupKey = sbn.notification.group,
            actions = actions,
            messages = if (isConversation) messages else emptyList(),
            sbn = sbn,
            remoteState = null,
            pictureBitmap = pictureBitmap,
            clock = detectClockKind(
                packageName = sbn.packageName,
                category = sbn.notification.category,
                title = title,
                text = text,
                `when` = sbn.notification.`when`,
                usesChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false),
                countDown = extras.getBoolean("android.chronometerCountDown", false),
                layout = clockLayout,
                ringing = isRingingAlarm(sbn.notification, sbn.packageName, hasClockLayout = clockLayout != null),
                channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) sbn.notification.channelId else null
            )
        )

        commitItem(key, item, allowHeadsUp = isLive)
    }

    fun onLocalNotificationRemoved(sbnKey: String) = synchronized(localUpdates) { removeLocalNotification(sbnKey) }

    @Synchronized
    private fun removeLocalNotification(sbnKey: String) {
        val key = "local_${sbnKey}"
        removeOrRetain(key)
        val entry = _rawNotifications.value.entries.find { it.value.sbn?.key == sbnKey && !it.value.isRetained }
        if (entry != null) {
            removeOrRetain(entry.key)
        }
    }

    @Suppress("DEPRECATION")
    fun onRemoteNotificationUpdated(state: NotificationsContainer.NotificationState) {
        // The device is part of the key, so two devices' notifications with the same app and ID
        // never replace each other.
        val peerId = app.connectionManager.currentPeerId
        val key = remoteKey(peerId, state.branding.pkgName, state.id)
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
            val isReply = action.remoteInputs.any { it.resultKey != null }
            actions.add(
                OverlayNotificationAction(
                    title = action.title,
                    isReply = isReply,
                    semanticAction = action.semanticAction,
                    onPerform = { replyText -> performRemoteAction(state.branding.pkgName, state.id, index, replyText) }
                )
            )
        }

        val peerInfo = app.securityManager.getAuthorizedDevices().find { it.id == peerId }
        val peerName = peerInfo?.name ?: context.getString(R.string.device_remote)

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
                ?: (extras.getByteArray(Notification.EXTRA_LARGE_ICON)?.let { Utils.asBitmap(it) })
        } catch (_: Exception) {
            null
        }
        val pictureBytes = try { NotificationImages.pictureBytes(context, extras) } catch (_: Exception) { null }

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
            remotePeerId = peerId,
            isSocialMedia = isSocial,
            isConversation = isConversation,
            isGroupSummary = isGroupSummary(flags),
            isGroupConversation = isConversation && isGroupConversation(extras, messages),
            conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
            shortcutId = extras.getString(NotificationProperty.EXTRA_SOURCE_SHORTCUT_ID),
            groupKey = extras.getString(NotificationProperty.EXTRA_SOURCE_GROUP),
            actions = actions,
            messages = if (isConversation) messages else emptyList(),
            sbn = null,
            remoteState = state,
            pictureBytes = pictureBytes,
            clock = detectClockKind(
                packageName = state.branding.pkgName,
                category = category,
                title = title,
                text = text,
                `when` = extras.getLong(NotificationProperty.EXTRA_SOURCE_WHEN, postTime),
                usesChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false),
                countDown = extras.getBoolean("android.chronometerCountDown", false),
                layout = NotificationProperty.clockLayoutFrom(extras),
                ringing = extras.getBoolean(NotificationProperty.EXTRA_ALARM_RINGING, false),
                channelId = state.channelId
            )
        )

        commitItem(key, item, allowHeadsUp = isRemoteArrival(extras, item))
    }

    @Synchronized
    fun onRemoteNotificationRemoved(pkgName: String, id: Int) {
        // Removals come from the connected device; only its own cards are affected.
        removeOrRetain(remoteKey(app.connectionManager.currentPeerId, pkgName, id))
    }

    /** Overlay key of a remote notification: per device, app and notification ID. */
    private fun remoteKey(peerId: String?, pkgName: String, id: Int) = "remote_${peerId ?: "unknown"}_${pkgName}_${id}"

    /**
     * The remote device is gone: drop every remote card at once, including the ones kept after a
     * reply (see [removeOrRetain]). Those exist for an app that cleared its notification, not for
     * a device that can no longer be reached.
     */
    @Synchronized
    fun clearRemoteNotifications() {
        val current = _rawNotifications.value
        val remoteKeys = current.filterValues { it.isRemote }.keys
        if (remoteKeys.isEmpty()) return
        remoteKeys.forEach { pendingOpenReceipts.remove(it) }
        val updatedMap = current - remoteKeys
        _rawNotifications.value = updatedMap
        _unseenKeys.value = _unseenKeys.value - remoteKeys
        dropHeadsUpIfGone(updatedMap)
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
            dropHeadsUpIfGone(updatedMap)
        }
    }

    // ---- Dismissal (with undo) ------------------------------------------------------------------

    /** How long a dismissal can be undone before it is carried out. */
    private val undoWindowMs = 4_000L

    /**
     * Hides [items] at once but carries the dismissal out only after the undo window, so
     * [undoDismiss] can still bring them back. Must be called on Main.
     */
    fun dismissNotifications(items: List<OverlayNotificationItem>) {
        if (items.isEmpty()) return
        // A newer dismissal ends the previous undo window.
        commitPendingDismissals()
        // Kept copies of the same conversation (see removeOrRetain) go with the card, or one of
        // them would take its place.
        val conversationKeys = items.mapTo(HashSet()) { it.getConversationKey() }
        val keys = items.mapTo(HashSet()) { it.key }
        val retainedCopies = _rawNotifications.value.values.filter {
            it.isRetained && it.key !in keys && it.getConversationKey() in conversationKeys
        }
        _pendingDismissals.value = items + retainedCopies
        if (_headsUp.value?.let { h -> items.any { it.key == h.key } } == true) _headsUp.value = null
        pendingDismissJob = scope.launch(Dispatchers.Main) {
            delay(undoWindowMs)
            commitPendingDismissals()
        }
    }

    fun dismissNotification(item: OverlayNotificationItem) = dismissNotifications(listOf(item))

    fun clearAllNotifications() = dismissNotifications(filteredNotifications.value)

    fun undoDismiss() {
        pendingDismissJob?.cancel()
        pendingDismissJob = null
        _pendingDismissals.value = emptyList()
    }

    private fun commitPendingDismissals() {
        pendingDismissJob?.cancel()
        pendingDismissJob = null
        val items = _pendingDismissals.value
        if (items.isEmpty()) return
        _pendingDismissals.value = emptyList()
        items.forEach { dismissNow(it) }
    }

    // Not @Synchronized: the cancel calls below are binder calls and this runs on Main.
    private fun dismissNow(item: OverlayNotificationItem) {
        removeKey(item.key)

        // The app already removed it; there's nothing left to dismiss there.
        if (item.isRetained || app.settingsManager.overlayDismissOnlyInOverlay) {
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
            // The peer resolves a "remote_<pkg>_<id>" key (without the device: that's the peer
            // itself) against its active notifications (see MessengerSyncService.handleSwipeRequest).
            val wireKey = item.remoteState?.let { "remote_${it.branding.pkgName}_${it.id}" }
                ?: "remote_${item.packageName}_${item.notificationId}"
            app.connectionManager.sendEvent(NetPacket.NotificationSwipeRequest(wireKey))
        }
    }

    private fun executeLocalAction(sbn: StatusBarNotification, action: Notification.Action, replyText: String?): Boolean {
        try {
            if (!replyText.isNullOrBlank() && action.remoteInputs != null) {
                val remoteInput = action.remoteInputs.find { it.resultKey != null }
                if (remoteInput != null) {
                    val bundle = Bundle().apply { putCharSequence(remoteInput.resultKey, replyText) }
                    val intent = Intent()
                    android.app.RemoteInput.addResultsToIntent(arrayOf(remoteInput), intent, bundle)
                    action.actionIntent.send(context, 0, intent)
                    return true
                }
            }
            action.actionIntent.send()
            return true
        } catch (e: Exception) {
            Log.e("NotificationOverlayManager", "Failed to execute local action", e)
            return false
        }
    }

    // ---- Classification -------------------------------------------------------------------------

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

        @Suppress("DEPRECATION")
        val messages = extras.get(Notification.EXTRA_MESSAGES)
        val hasMessages = when (messages) {
            is Array<*> -> messages.isNotEmpty()
            is Collection<*> -> messages.isNotEmpty()
            else -> false
        }
        if (hasMessages || extras.containsKey("android.messagingStyleUser")) return true

        return isConversationWithoutMessagingStyle(
            category = category,
            hasReplyAction = actions.any { it.isReply },
            isMessenger = isMessengerPackage(packageName)
        )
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
        "im.vector.app", "chat.schildi.android", "com.slack", "com.microsoft.teams",
        "ch.threema.app", "com.wire"
    )

    private fun isSocialMediaApp(packageName: String, category: String?, extras: Bundle): Boolean {
        if (category == Notification.CATEGORY_MESSAGE || category == Notification.CATEGORY_SOCIAL) {
            return true
        }
        if (extras.containsKey(Notification.EXTRA_MESSAGES) || extras.containsKey(Notification.EXTRA_CONVERSATION_TITLE)) {
            return true
        }
        return socialPackages.contains(packageName.lowercase())
    }

    // Static so they exist before the eager stateIn flows above can call into the filter code
    // from another thread, and are built once instead of on every call.
    private companion object {
        /** How long the other device gets to say whether it sent a reply. */
        const val REPLY_RESULT_WAIT_MS = 15_000L
        const val MAX_READ_MARKS = 200

        /** Used by [normalizedForMatch], which runs in nested loops on every notification change. */
        val whitespaceRun = Regex("\\s+")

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
        appIconCache.get(packageName)?.let { return it }

        return try {
            val icon = context.packageManager.getApplicationIcon(packageName)
            appIconCache.put(packageName, icon)
            icon
        } catch (_: Exception) {
            null
        }
    }
}
