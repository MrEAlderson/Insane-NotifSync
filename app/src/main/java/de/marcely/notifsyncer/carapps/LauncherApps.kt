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
    val isPlaying: Boolean = false
)

/**
 * The apps the Apps view shows:
 * - messaging apps that declare Android Auto support, plus any other app that has a conversation
 *   with a reply button in the notification center (that's all Android Auto needs from a messenger);
 * - with [includeMedia], media apps that declare it (or have a media browser), plus any app with a
 *   media session right now.
 * Template (Car App Library) apps need a real Android Auto host and aren't shown.
 */
fun buildLauncherApps(
    catalog: List<CarAppEntry>,
    notifications: List<OverlayNotificationItem>,
    media: Map<String, MediaUiState> = emptyMap(),
    includeMedia: Boolean = false
): List<LauncherApp> {
    val apps = LinkedHashMap<String, LauncherApp>()
    for (entry in catalog) {
        val messaging = CarAppKind.MESSAGING in entry.kinds
        val isMedia = includeMedia && CarAppKind.MEDIA in entry.kinds
        if (!messaging && !isMedia) continue
        val existing = apps[entry.packageName]
        apps[entry.packageName] = existing?.copy(isMedia = existing.isMedia || isMedia)
            ?: LauncherApp(entry.packageName, entry.name, iconBitmap = entry.icon, isMedia = isMedia)
    }
    for (item in notifications) {
        if (item.packageName in apps) continue
        if (!item.isConversation || item.actions.none { it.isReply }) continue
        apps[item.packageName] = LauncherApp(item.packageName, item.appName, iconDrawable = item.appIcon)
    }
    if (includeMedia) {
        for ((pkg, state) in media) {
            val existing = apps[pkg]
            apps[pkg] = existing?.copy(isMedia = true) ?: LauncherApp(pkg, state.appName, isMedia = true)
        }
    }
    val counts = notifications.groupingBy { it.packageName }.eachCount()
    return apps.values
        .map {
            it.copy(
                notificationCount = counts[it.packageName] ?: 0,
                isPlaying = media[it.packageName]?.isPlaying == true
            )
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
}
