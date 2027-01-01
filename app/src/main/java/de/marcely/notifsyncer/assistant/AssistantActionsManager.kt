package de.marcely.notifsyncer.assistant

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.ConnectionManager
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.overlay.isClockPackage
import de.marcely.notifsyncer.overlay.isRingingAlarm
import de.marcely.notifsyncer.utils.supervisedScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** How carrying out an action went; the names are shared with DriveBy-Auto. Only add new ones. */
/** Clock apps' button titles that stop a timer, English and German. */
private val STOP_TIMER_WORDS = setOf("cancel", "stop", "dismiss", "reset", "delete", "abbrechen", "stopp", "stoppen", "beenden", "verwerfen", "löschen", "zurücksetzen")

enum class AssistantActionResultCode {
    DONE, TAP_NOTIFICATION, NO_APP, NO_PERMISSION, DISABLED, BRIDGE_DISABLED, PHONE_DISABLED,
    NOT_INSTALLED, NOT_CONNECTED, PHONE_OUTDATED, NOT_TRUSTED, TIMEOUT, FAILED;

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: FAILED
    }
}

/**
 * DriveBy-Auto's assistant sets alarms and timers and sends text messages on the device that has
 * the user's SIM and clock. On the car's device, DriveBy-Auto hands them to us
 * ([AssistantActionsProvider]) and we [forward] them; the connected phone carries them out
 * ([handleRequest]) and answers.
 */
class AssistantActionsManager(private val app: MessengerApp) {
    private val scope = supervisedScope(TAG, Dispatchers.IO)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<AssistantActionResultCode>>()
    private val random = SecureRandom()
    /** Answers already given, should a request come again: an alarm or message must not happen twice. */
    private val answered = object : LinkedHashMap<Long, AssistantActionResultCode>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, AssistantActionResultCode>?) = size > 32
    }

    private val _available = MutableStateFlow(false)

    /**
     * Whether the feature has a use at all: DriveBy-Auto is on this device, or on a paired device
     * (as it said once connected). While it has none, it stays off and can't be turned on.
     */
    val available: StateFlow<Boolean> = _available.asStateFlow()

    /** Watches the connections for devices with DriveBy-Auto. Once, at app start. */
    fun start() {
        refreshAvailability()
        // Not through the notification listener: this works without notification access.
        scope.launch {
            app.connectionManager.incomingEvents.collect { event ->
                when (event) {
                    is NetPacket.AssistantActionRequest -> handleRequest(event)
                    is NetPacket.AssistantActionResult -> handleResult(event)
                    else -> {}
                }
            }
        }
        scope.launch {
            app.connectionManager.connectedPeers.collect { peers ->
                val known = app.settingsManager.driveByAutoPeers.toMutableSet()
                for (peer in peers) {
                    if (app.connectionManager.peerSupports(ConnectionManager.FEATURE_HAS_DRIVEBY_AUTO)) known.add(peer)
                    // Only a version that would say so counts as saying no.
                    else if (app.connectionManager.peerSupports(ConnectionManager.FEATURE_ASSISTANT_ACTIONS)) known.remove(peer)
                }
                if (known != app.settingsManager.driveByAutoPeers) app.settingsManager.driveByAutoPeers = known
                refreshAvailability()
            }
        }
    }

    fun driveByAutoHere(): Boolean = try {
        app.packageManager.getPackageInfo(AssistantActionsProvider.DRIVE_BY_AUTO, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** Looks again (DriveBy-Auto may have been installed or removed, a device unpaired). */
    fun refreshAvailability() {
        // Not known yet isn't none: that would turn the feature off for good.
        if (!app.securityManager.isLoaded) return
        val paired = app.securityManager.getAuthorizedDevices().map { it.id }.toSet()
        val available = driveByAutoHere() || app.settingsManager.driveByAutoPeers.any { it in paired }
        _available.value = available
        if (!available && app.settingsManager.assistantActionsEnabled) {
            Log.i(TAG, "No DriveBy-Auto here or on a paired device: assistant actions off")
            app.settingsManager.assistantActionsEnabled = false
            app.settingsManager.trustedDriveByAutoCert = null
        }
    }

    /** The device connected now, if any: its name. */
    fun connectedDeviceName(): String? =
        app.connectionManager.currentPeerId?.takeIf { it in app.connectionManager.connectedPeers.value }
            ?.let { app.securityManager.getDeviceName(it) }

    /** Passes [action] to the connected device and waits for its answer. Not on the main thread. */
    suspend fun forward(action: NetPacket.AssistantActionData): Pair<AssistantActionResultCode, String?> {
        if (!app.settingsManager.canForwardAssistantActions) return AssistantActionResultCode.BRIDGE_DISABLED to null
        val connection = app.connectionManager
        // A connection being made right now still counts.
        if (connection.connectedPeers.value.isEmpty()) {
            withTimeoutOrNull(CONNECT_WAIT_MS) { connection.connectedPeers.first { it.isNotEmpty() } }
                ?: return AssistantActionResultCode.NOT_CONNECTED to null
        }
        val device = connectedDeviceName()
        if (!connection.peerSupports(ConnectionManager.FEATURE_ASSISTANT_ACTIONS)) {
            return AssistantActionResultCode.PHONE_OUTDATED to device
        }
        var id: Long
        do { id = random.nextLong() } while (id == 0L || pending.containsKey(id))
        val answer = CompletableDeferred<AssistantActionResultCode>()
        pending[id] = answer
        try {
            Log.i(TAG, "Passing on ${action.kind} to $device")
            connection.sendEvent(NetPacket.AssistantActionRequest(id, action))
            val result = withTimeoutOrNull(ANSWER_WAIT_MS) { answer.await() } ?: AssistantActionResultCode.TIMEOUT
            return result to device
        } finally {
            pending.remove(id)
        }
    }

    fun handleResult(event: NetPacket.AssistantActionResult) {
        pending.remove(event.requestId)?.complete(AssistantActionResultCode.of(event.result))
    }

    fun handleRequest(event: NetPacket.AssistantActionRequest) {
        scope.launch {
            val result = try {
                val again = synchronized(answered) { answered[event.requestId] }
                when {
                    again != null -> again
                    !app.settingsManager.canReceiveAssistantActions -> AssistantActionResultCode.PHONE_DISABLED
                    else -> carryOut(event.action).also { synchronized(answered) { answered[event.requestId] = it } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Carrying out ${event.action.kind} failed", e)
                AssistantActionResultCode.FAILED
            }
            Log.i(TAG, "${event.action.kind}: $result")
            app.connectionManager.sendEvent(NetPacket.AssistantActionResult(event.requestId, result.name))
        }
    }

    private fun carryOut(action: NetPacket.AssistantActionData): AssistantActionResultCode = when (action.kind) {
        "alarm" -> {
            if (action.hour !in 0..23 || action.minute !in 0..59) AssistantActionResultCode.FAILED
            else {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM)
                    .putExtra(AlarmClock.EXTRA_HOUR, action.hour)
                    .putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                action.message?.take(MAX_LABEL)?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                val days = action.days.filter { it in 1..7 }.distinct()
                if (days.isNotEmpty()) intent.putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(days))
                startClock(intent, app.getString(R.string.assistant_set_alarm, "%02d:%02d".format(action.hour, action.minute)))
            }
        }
        "timer" -> {
            if (action.seconds !in 1..MAX_TIMER_S) AssistantActionResultCode.FAILED
            else {
                val intent = Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, action.seconds)
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                action.message?.take(MAX_LABEL)?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
                startClock(intent, app.getString(R.string.assistant_start_timer, length(action.seconds)))
            }
        }
        "sms" -> sendSms(action.to.orEmpty(), action.text.orEmpty())
        // Stopping and snoozing: the clock app's own button on its notification, which works for a
        // running timer too; else as the assistant itself asks a clock app (only a ringing one).
        // What the car took for a timer may be an alarm ringing: that is what to stop then.
        "stop_timer" -> if (namedIsRingingAlarm(action)) carryOut(action.copy(kind = "stop_alarm"))
        else pressTimerButton(STOP_TIMER_WORDS, action)
            ?: startClock(Intent(AlarmClock.ACTION_DISMISS_TIMER), app.getString(R.string.assistant_stop_timer))
        // Alarms: Android's own commands, which stop the ringing itself (Samsung's "Dismiss" button
        // in the notification doesn't).
        "stop_alarm" -> startClock(
            Intent(AlarmClock.ACTION_DISMISS_ALARM).putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_NEXT),
            app.getString(R.string.assistant_stop_alarm),
        )
        // As long as the alarm is set to snooze (Samsung Clock ignores a length of its own).
        "snooze_alarm" -> startClock(
            Intent(AlarmClock.ACTION_SNOOZE_ALARM).apply {
                if (action.minute in 1..60) putExtra(AlarmClock.EXTRA_ALARM_SNOOZE_DURATION, action.minute)
            },
            app.getString(R.string.assistant_snooze_alarm),
        )
        else -> AssistantActionResultCode.FAILED
    }

    private fun namedIsRingingAlarm(action: NetPacket.AssistantActionData): Boolean {
        if (action.targetPackage == null) return false
        val sbn = try {
            app.overlayManager.syncService?.activeNotifications
        } catch (e: Exception) {
            null
        }?.firstOrNull { it.packageName == action.targetPackage && it.id == action.targetId } ?: return false
        return !isTimer(sbn.notification) && isRingingAlarm(sbn.notification, sbn.packageName, hasClockLayout = false)
    }

    /** What the notification says decides, then its channel and category ("firing_alarm_and_timer" names both). */
    private fun isTimer(n: android.app.Notification): Boolean {
        val said = listOf(android.app.Notification.EXTRA_TITLE, android.app.Notification.EXTRA_TEXT)
            .joinToString(" ") { n.extras.getCharSequence(it)?.toString().orEmpty() }.lowercase()
        if ("timer" in said) return true
        if ("alarm" in said || "wecker" in said) return false
        return "timer" in aboutOf(n)
    }

    private fun aboutOf(n: android.app.Notification): String =
        listOf(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.channelId else null, n.category, n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString())
            .joinToString(" ") { it.orEmpty().lowercase() }

    /**
     * Presses the button of a clock app's timer notification whose title is one
     * of [words]; null if there is none (or we can't see the notifications). The one [action] names
     * (its notification) if it is still there, else one that rings, else the newest.
     */
    private fun pressTimerButton(words: Set<String>, action: NetPacket.AssistantActionData): AssistantActionResultCode? {
        val service = app.overlayManager.syncService ?: return null
        val active = try {
            service.activeNotifications
        } catch (e: Exception) {
            Log.w(TAG, "Can't read the notifications", e)
            null
        } ?: return null
        // One that rings first (an alarm or a timer going off), then the newest.
        fun ringing(n: android.app.Notification) = n.fullScreenIntent != null || n.category == android.app.Notification.CATEGORY_ALARM
        val named = active.filter { it.packageName == action.targetPackage && it.id == action.targetId }
        val candidates = named.ifEmpty { active.toList() }
        for (sbn in candidates.sortedWith(compareByDescending<android.service.notification.StatusBarNotification> { ringing(it.notification) }.thenByDescending { it.postTime })) {
            if (!isClockPackage(sbn.packageName)) continue
            val n = sbn.notification
            val about = aboutOf(n)
            if ("stopwatch" in about || "stoppuhr" in about) continue
            if (!isTimer(n)) continue
            val button = n.actions?.firstOrNull { it.title?.toString()?.trim()?.lowercase() in words } ?: continue
            return try {
                button.actionIntent.send()
                Log.i(TAG, "Pressed \"${button.title}\" of ${sbn.packageName}")
                AssistantActionResultCode.DONE
            } catch (e: Exception) {
                Log.w(TAG, "Pressing \"${button.title}\" failed", e)
                null
            }
        }
        return null
    }

    private fun length(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { app.getString(R.string.duration_hours, it) },
            m.takeIf { it > 0 }?.let { app.getString(R.string.duration_minutes, it) },
            s.takeIf { it > 0 }?.let { app.getString(R.string.duration_seconds, it.toString()) }
        )
            .joinToString(" ")
    }

    /**
     * Starts the clock app. From the background Android only lets that through with "Display over
     * other apps"; without it, a notification offers it with a tap.
     */
    private fun startClock(intent: Intent, what: String): AssistantActionResultCode {
        if (intent.resolveActivity(app.packageManager) == null) return AssistantActionResultCode.NO_APP
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Settings.canDrawOverlays(app)) {
            try {
                app.startActivity(intent)
                return AssistantActionResultCode.DONE
            } catch (e: Exception) {
                Log.w(TAG, "Starting the clock app failed", e)
            }
        }
        offerAsNotification(intent, what)
        return AssistantActionResultCode.TAP_NOTIFICATION
    }

    private fun offerAsNotification(intent: Intent, what: String) {
        val manager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, app.getString(R.string.settings_assistant), NotificationManager.IMPORTANCE_HIGH))
        }
        val id = NOTIFICATION_BASE + notificationCount.getAndIncrement() % 20
        val open = PendingIntent.getActivity(app, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(id, NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(what)
            .setContentText(app.getString(R.string.assistant_tap_to_finish))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build())
    }

    private val notificationCount = AtomicInteger()

    private fun sendSms(to: String, text: String): AssistantActionResultCode {
        val number = to.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        if (number.isEmpty() || number.length > 32 || text.isBlank() || text.length > MAX_TEXT) return AssistantActionResultCode.FAILED
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return AssistantActionResultCode.NO_PERMISSION
        }
        val sms: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) app.getSystemService(SmsManager::class.java)
        else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = sms.divideMessage(text)
        val action = "$SMS_SENT.${random.nextLong()}"
        val left = CountDownLatch(parts.size)
        val failed = AtomicBoolean()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (resultCode != android.app.Activity.RESULT_OK) failed.set(true)
                left.countDown()
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val sent = ArrayList(parts.indices.map { i ->
                PendingIntent.getBroadcast(app, i, Intent(action).setPackage(app.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            })
            sms.sendMultipartTextMessage(number, null, parts, sent, null)
            // Still on its way after that: the radio has it, so it counts as sent.
            left.await(SMS_WAIT_S, TimeUnit.SECONDS)
            return if (failed.get()) AssistantActionResultCode.FAILED else AssistantActionResultCode.DONE
        } catch (e: Exception) {
            Log.w(TAG, "Sending the message failed", e)
            return AssistantActionResultCode.FAILED
        } finally {
            runCatching { app.unregisterReceiver(receiver) }
        }
    }

    companion object {
        private const val TAG = "AssistantActions"
        private const val CONNECT_WAIT_MS = 5_000L
        private const val ANSWER_WAIT_MS = 25_000L
        private const val SMS_WAIT_S = 15L
        private const val MAX_TIMER_S = 24 * 3600
        private const val MAX_TEXT = 5000
        private const val MAX_LABEL = 200
        private const val CHANNEL_ID = "assistant_actions"
        private const val NOTIFICATION_BASE = 300
        private const val SMS_SENT = "de.marcely.notifsyncer.ASSISTANT_SMS_SENT"
    }
}
