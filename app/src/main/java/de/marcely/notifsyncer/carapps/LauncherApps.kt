package de.marcely.notifsyncer.carapps

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import de.marcely.notifsyncer.overlay.OverlayNotificationItem

/** A tile in the overlay's Apps view. */
data class LauncherApp(
    val packageName: String,
    val name: String,
    /** From a catalog (remote apps arrive as bitmaps). */
    val iconBitmap: Bitmap? = null,
    /** From a notification, for apps that aren't in any catalog. */
    val iconDrawable: Drawable? = null,
    /** Notifications of this app in the notification center right now. */
    val notificationCount: Int = 0,
    /** Opens the Now Playing page. */
    val isMedia: Boolean = false,
    val isPlaying: Boolean = false,
    /** Installed on the connected device / on this one (both: the page lets you pick). */
    val onOtherDevice: Boolean = true,
    val onThisDevice: Boolean = false,
    /** A Car App Library app (navigation, parking …): needs a real Android Auto host. */
    val unsupported: Boolean = false
) {
    val onBothDevices: Boolean get() = onOtherDevice && onThisDevice
}

/**
 * The apps the Apps view shows:
 * - messaging apps that declare Android Auto support, plus any other app that has (or recently
 *   had, [recent]) a conversation with a reply button: that's all Android Auto needs from a messenger;
 * - with [includeMedia], media apps that declare it (or have a media browser), plus any app with a
 *   media session right now;
 * - with [includeUnsupported], template apps, marked [LauncherApp.unsupported], after the others.
 */
fun buildLauncherApps(
    catalog: List<CarAppEntry>,
    notifications: List<OverlayNotificationItem>,
    media: Map<String, MediaUiState> = emptyMap(),
    includeMedia: Boolean = false,
    recent: List<OverlayNotificationItem> = emptyList(),
    includeUnsupported: Boolean = false
): List<LauncherApp> {
    val apps = LinkedHashMap<String, LauncherApp>()
    val unsupported = LinkedHashMap<String, LauncherApp>()

    fun LauncherApp.seenOn(isLocal: Boolean) =
        if (isLocal) copy(onThisDevice = true) else copy(onOtherDevice = true)

    fun add(pkg: String, isLocal: Boolean, create: () -> LauncherApp, merge: (LauncherApp) -> LauncherApp = { it }) {
        val existing = apps[pkg]
        apps[pkg] = if (existing == null) create() else merge(existing).seenOn(isLocal)
    }

    for (entry in catalog) {
        val messaging = CarAppKind.MESSAGING in entry.kinds
        val isMedia = includeMedia && CarAppKind.MEDIA in entry.kinds
        if (!messaging && !isMedia) {
            if (includeUnsupported && CarAppKind.TEMPLATE in entry.kinds && entry.packageName !in apps) {
                val existing = unsupported[entry.packageName]
                unsupported[entry.packageName] = existing?.seenOn(entry.isLocal) ?: LauncherApp(
                    entry.packageName, entry.name, iconBitmap = entry.icon, unsupported = true,
                    onOtherDevice = !entry.isLocal, onThisDevice = entry.isLocal
                )
            }
            continue
        }
        add(entry.packageName, entry.isLocal,
            create = {
                LauncherApp(entry.packageName, entry.name, iconBitmap = entry.icon, isMedia = isMedia,
                    onOtherDevice = !entry.isLocal, onThisDevice = entry.isLocal)
            },
            merge = { it.copy(isMedia = it.isMedia || isMedia, iconBitmap = it.iconBitmap ?: entry.icon) }
        )
    }
    for (item in notifications + recent) {
        if (!RecentConversations.qualifies(item)) continue
        add(item.packageName, !item.isRemote,
            create = {
                LauncherApp(item.packageName, item.appName, iconDrawable = item.appIcon,
                    onOtherDevice = item.isRemote, onThisDevice = !item.isRemote)
            }
        )
    }
    if (includeMedia) {
        for ((pkg, state) in media) {
            // A messenger playing a voice note (Signal, WhatsApp …) stays a messenger.
            val existing = apps[pkg]
            if (existing != null && !existing.isMedia) continue
            add(pkg, state.isLocal,
                create = { LauncherApp(pkg, state.appName, isMedia = true, onOtherDevice = !state.isLocal, onThisDevice = state.isLocal) },
                merge = { it.copy(isMedia = true) }
            )
        }
    }
    val counts = notifications.groupingBy { it.packageName }.eachCount()
    val usable = apps.values
        .map {
            it.copy(
                notificationCount = counts[it.packageName] ?: 0,
                isPlaying = media[it.packageName]?.isPlaying == true
            )
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    val rest = unsupported.values
        .filter { it.packageName !in apps }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    return usable + rest
}
