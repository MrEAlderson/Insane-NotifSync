package de.marcely.notifsyncer.assistant

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.util.Log
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.network.NetPacket
import kotlinx.coroutines.runBlocking
import java.security.MessageDigest

/**
 * Where DriveBy-Auto on this device hands over its assistant's alarms, timers and text messages
 * for the connected phone ([AssistantActionsManager.forward]). Only DriveBy-Auto may: signed with
 * our key, or with the key it had when "Assistant Actions" was turned on here (or first used).
 *
 * Methods: `status` (enabled, connected, device), `run` (an action as DriveBy-Auto's
 * PhoneAction.toBundle; answers result and device) and `messages` (enabled, conversations: the
 * overlay's unread conversations, see [AssistantMessages]). Blocking: callers wait on their own thread.
 */
class AssistantActionsProvider : ContentProvider() {

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context ?: return null
        val app = ctx.applicationContext as? MessengerApp ?: return null
        // This call may be what started the app.
        if (Looper.myLooper() != Looper.getMainLooper() && !app.awaitReady(READY_WAIT_MS)) {
            Log.w(TAG, "Called before the app was ready")
            return null
        }
        // Anyone else: as if there were nothing here.
        if (!fromDriveByAuto(ctx)) throw SecurityException("Only DriveBy-Auto may hand over assistant actions")
        return when (method) {
            METHOD_STATUS -> Bundle().apply {
                putBoolean(KEY_ENABLED, app.settingsManager.canForwardAssistantActions)
                val device = app.assistantActionsManager.connectedDeviceName()
                putBoolean(KEY_CONNECTED, device != null)
                putString(KEY_DEVICE, device)
            }
            METHOD_RUN -> {
                val (result, device) = when {
                    !app.settingsManager.canForwardAssistantActions -> AssistantActionResultCode.BRIDGE_DISABLED to null
                    !trusted(ctx, app) -> AssistantActionResultCode.NOT_TRUSTED to null
                    else -> {
                        val action = actionOf(extras)
                        if (action == null) AssistantActionResultCode.FAILED to null
                        else runBlocking { app.assistantActionsManager.forward(action) }
                    }
                }
                Bundle().apply {
                    putString(KEY_RESULT, result.name)
                    putString(KEY_DEVICE, device)
                }
            }
            // The overlay's unread conversations, for the assistant to read out and answer.
            METHOD_MESSAGES -> Bundle().apply {
                val available = AssistantMessages.available(app) && trusted(ctx, app)
                putBoolean(KEY_ENABLED, available)
                if (available) putParcelableArrayList(KEY_CONVERSATIONS, AssistantMessages.snapshot(app))
            }
            // The phone's timers and alarms, so the assistant can stop or snooze them.
            METHOD_CLOCK -> Bundle().apply {
                val available = AssistantMessages.available(app) && trusted(ctx, app)
                putBoolean(KEY_ENABLED, available)
                if (available) putParcelableArrayList(KEY_CLOCK, AssistantClock.snapshot(app))
            }
            else -> null
        }
    }

    private fun fromDriveByAuto(ctx: Context): Boolean =
        ctx.packageManager.getPackagesForUid(Binder.getCallingUid())?.contains(DRIVE_BY_AUTO) == true

    /**
     * Our own key is trusted as is. Another one only if it is the one DriveBy-Auto had when the
     * feature was turned on: an app that took its name later is not. Unknown until then: the first
     * caller is remembered.
     */
    private fun trusted(ctx: Context, app: MessengerApp): Boolean {
        val pm = ctx.packageManager
        if (pm.checkSignatures(Process.myUid(), Binder.getCallingUid()) == PackageManager.SIGNATURE_MATCH) return true
        val cert = certDigest(ctx, DRIVE_BY_AUTO) ?: return false
        val known = app.settingsManager.trustedDriveByAutoCert
        if (known == null) {
            app.settingsManager.trustedDriveByAutoCert = cert
            return true
        }
        if (known != cert) Log.w(TAG, "DriveBy-Auto is signed with another key than when assistant actions were turned on")
        return known == cert
    }

    private fun actionOf(b: Bundle?): NetPacket.AssistantActionData? {
        b ?: return null
        val kind = b.getString("kind") ?: return null
        fun text(key: String) = b.getString(key)?.trim()?.takeIf { it.isNotEmpty() }
        return when (kind) {
            "alarm" -> NetPacket.AssistantActionData(kind, hour = b.getInt("hour", -1), minute = b.getInt("minute", -1),
                days = b.getIntegerArrayList("days").orEmpty().filter { it in 1..7 }, message = text("message"))
            "timer" -> NetPacket.AssistantActionData(kind, seconds = b.getInt("seconds"), message = text("message"))
            "sms" -> NetPacket.AssistantActionData(kind, to = text("to") ?: return null, text = text("text") ?: return null)
            "stop_timer", "stop_alarm", "snooze_alarm" -> NetPacket.AssistantActionData(
                kind, minute = b.getInt("minutes"),
                targetPackage = text("target_package"),
                targetId = if (b.containsKey("target_id")) b.getInt("target_id") else null,
            )
            else -> null
        }
    }

    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        private const val TAG = "AssistantActions"
        private const val READY_WAIT_MS = 10_000L
        const val DRIVE_BY_AUTO = "de.marcely.testauto"
        private const val METHOD_STATUS = "status"
        private const val METHOD_RUN = "run"
        private const val METHOD_MESSAGES = "messages"
        private const val KEY_CONVERSATIONS = "conversations"
        private const val METHOD_CLOCK = "clock"
        private const val KEY_CLOCK = "clock"
        private const val KEY_RESULT = "result"
        private const val KEY_DEVICE = "device"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_CONNECTED = "connected"

        /** SHA-256 of [pkg]'s signing certificates; null if it isn't installed. */
        fun certDigest(ctx: Context, pkg: String): String? = try {
            val pm = ctx.packageManager
            @Suppress("DEPRECATION")
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                if (info == null) null
                // The current key only: a past one in its history doesn't make it another app.
                else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory?.takeLast(1)?.toTypedArray()
            } else {
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
            }
            val digest = MessageDigest.getInstance("SHA-256")
            signatures?.sortedBy { it.toCharsString() }?.forEach { digest.update(it.toByteArray()) }
            if (signatures.isNullOrEmpty()) null else digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }
}
