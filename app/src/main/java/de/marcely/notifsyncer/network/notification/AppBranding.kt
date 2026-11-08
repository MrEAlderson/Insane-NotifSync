package de.marcely.notifsyncer.network.notification

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.util.LruCache
import de.marcely.notifsyncer.utils.Utils
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Serializable
data class AppBranding(
    val pkgName: String,
    val name: String,
    val icon: @Contextual Bitmap?
) {

    companion object {
        private val cache = LruCache<String, AppBranding>(50)

        @JvmStatic
        fun from(pkg: String, context: Context): AppBranding {
            cache.get(pkg)?.let { return it }

            val pm = context.packageManager

            val appName = try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) { pkg }

            val icon = try {
                Utils.asBitmap(pm.getApplicationIcon(pkg))
            } catch (_: Exception) { null }

            val branding = AppBranding(pkg, appName, icon)
            cache.put(pkg, branding)
            return branding
        }

        fun clearCache() {
            cache.evictAll()
        }
    }
}
