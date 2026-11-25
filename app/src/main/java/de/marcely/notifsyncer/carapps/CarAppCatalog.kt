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
        /**
         * Maps the `name` values of `<uses>` in automotive_app_desc.xml; unknown ones are dropped.
         *
         * "notification" alone doesn't make a messenger: navigation apps declare it for their
         * alerts next to "projection" (Google Maps) or "template" (Waze). Those only count as
         * messengers if they also declare "sms" (Google Messages).
         */
        fun fromUses(names: Iterable<String>): Set<CarAppKind> {
            val uses = names.mapTo(HashSet()) { it.trim().lowercase() }
            val kinds = LinkedHashSet<CarAppKind>()
            val navigationLike = "projection" in uses || "template" in uses
            if ("sms" in uses || ("notification" in uses && !navigationLike)) kinds += MESSAGING
            if ("media" in uses) kinds += MEDIA
            if ("template" in uses) kinds += TEMPLATE
            return kinds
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
        // Like Android Auto, only apps that declare car support count, by what they declare. A
        // MediaBrowserService alone says little: messengers use one for voice notes (Signal), and
        // system or private ones can't even be bound (Samsung's interpreter, insurance apps).
        // Apps that merely play something still show up while they play (their media session).
        val unreadable = HashSet<String>()
        for (info in apps) {
            if (!info.enabled || info.packageName == context.packageName) continue
            val resId = info.metaData?.getInt(CAR_APP_META_DATA, 0) ?: 0
            if (resId == 0) continue
            val uses = readUses(pm, info, resId)
            if (uses == null) unreadable += info.packageName
            kinds.getOrPut(info.packageName) { LinkedHashSet() } += CarAppKind.fromUses(uses.orEmpty())
        }

        // A declaration that couldn't be read: the app's services tell what it is.
        if (unreadable.isNotEmpty()) {
            addServices(pm, MEDIA_BROWSER_ACTION, CarAppKind.MEDIA, kinds, onlyFor = unreadable)
            addServices(pm, CAR_APP_SERVICE_ACTION, CarAppKind.TEMPLATE, kinds, onlyFor = unreadable)
        }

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

    /** The `<uses>` names of the car descriptor, or null if it can't be read. */
    private fun readUses(pm: PackageManager, info: ApplicationInfo, resId: Int): List<String>? {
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
            return null
        }
        return names
    }

    private fun addServices(
        pm: PackageManager,
        action: String,
        kind: CarAppKind,
        into: MutableMap<String, MutableSet<CarAppKind>>,
        onlyFor: Set<String>
    ) {
        val services = try {
            pm.queryIntentServices(Intent(action), 0)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't query $action", e)
            return
        }
        for (service in services) {
            val info = service.serviceInfo ?: continue
            if (info.packageName !in onlyFor) continue
            // Only services other apps may bind to: private or permission-protected ones fail.
            if (!info.exported || info.permission != null) continue
            into.getOrPut(info.packageName) { LinkedHashSet() } += kind
        }
    }
}
