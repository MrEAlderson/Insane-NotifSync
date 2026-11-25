package de.marcely.notifsyncer.carapps

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.notification.AppBranding
import org.xmlpull.v1.XmlPullParser

/** How an app takes part in Android Auto (the `<uses name="…"/>` entries of its car descriptor). */
enum class CarAppKind {
    /** Notification-based messaging (WhatsApp, Telegram, Signal …): AA only shows its notifications. */
    MESSAGING,
    /** A MediaBrowserService (Spotify, podcast players …). */
    MEDIA,
    /** Car App Library templates (navigation, parking, charging …). Needs a real AA host. */
    TEMPLATE;

    companion object {
        /** Maps the `name` values of `<uses>` in automotive_app_desc.xml; unknown ones are dropped. */
        fun fromUses(names: Iterable<String>): Set<CarAppKind> = names.mapNotNullTo(LinkedHashSet()) { name ->
            when (name.trim().lowercase()) {
                "notification", "sms" -> MESSAGING
                "media" -> MEDIA
                "template" -> TEMPLATE
                else -> null
            }
        }

        fun fromNames(names: Iterable<String>): Set<CarAppKind> =
            names.mapNotNullTo(LinkedHashSet()) { name -> entries.firstOrNull { it.name == name } }
    }
}

/**
 * Finds the apps on this device that support Android Auto. Runs only on request (the other device
 * opened its Apps view, or this one did with its own notifications included), never in the background.
 */
class CarAppCatalog(private val context: Context) {

    companion object {
        private const val TAG = "CarAppCatalog"
        private const val CAR_APP_META_DATA = "com.google.android.gms.car.application"
        private const val MEDIA_BROWSER_ACTION = "android.media.browse.MediaBrowserService"
        private const val CAR_APP_SERVICE_ACTION = "androidx.car.app.CarAppService"
    }

    /** Blocking (PackageManager, XML parsing, icons): call it off the main thread. */
    fun load(): List<NetPacket.CarAppInfo> {
        val pm = context.packageManager
        val kinds = LinkedHashMap<String, MutableSet<CarAppKind>>()

        val apps = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't list installed apps", e)
            emptyList()
        }
        for (info in apps) {
            if (!info.enabled || info.packageName == context.packageName) continue
            val resId = info.metaData?.getInt(CAR_APP_META_DATA, 0) ?: 0
            if (resId == 0) continue
            val uses = readUses(pm, info, resId)
            // An app that declares AA support but whose descriptor can't be read is still listed;
            // the intent queries below may still tell what it is.
            kinds.getOrPut(info.packageName) { LinkedHashSet() } += CarAppKind.fromUses(uses)
        }

        // Some apps declare their services without (readable) car meta-data.
        addServices(pm, MEDIA_BROWSER_ACTION, CarAppKind.MEDIA, kinds)
        addServices(pm, CAR_APP_SERVICE_ACTION, CarAppKind.TEMPLATE, kinds)

        return kinds.mapNotNull { (pkg, set) ->
            if (set.isEmpty()) return@mapNotNull null
            try {
                NetPacket.CarAppInfo(AppBranding.from(pkg, context), set.map { it.name })
            } catch (e: Exception) {
                Log.w(TAG, "Skipping $pkg", e)
                null
            }
        }
    }

    private fun readUses(pm: PackageManager, info: ApplicationInfo, resId: Int): List<String> {
        val names = ArrayList<String>()
        try {
            val parser = pm.getResourcesForApplication(info).getXml(resId)
            try {
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && parser.name == "uses") {
                        parser.getAttributeValue(null, "name")?.let { names += it }
                    }
                    event = parser.next()
                }
            } finally {
                parser.close()
            }
        } catch (e: Exception) {
            Log.d(TAG, "Couldn't read the car descriptor of ${info.packageName}: ${e.message}")
        }
        return names
    }

    private fun addServices(pm: PackageManager, action: String, kind: CarAppKind, into: MutableMap<String, MutableSet<CarAppKind>>) {
        val services = try {
            pm.queryIntentServices(Intent(action), 0)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't query $action", e)
            return
        }
        for (service in services) {
            val pkg = service.serviceInfo?.packageName ?: continue
            if (pkg == context.packageName) continue
            // Without car meta-data, only apps you can open count: system components (Bluetooth
            // audio, the media resumption service …) declare these services too.
            if (pkg !in into && pm.getLaunchIntentForPackage(pkg) == null) continue
            into.getOrPut(pkg) { LinkedHashSet() } += kind
        }
    }
}
