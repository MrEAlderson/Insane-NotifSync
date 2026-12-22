package de.marcely.notifsyncer.ui

import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.marcely.notifsyncer.network.notification.tolerating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppInfo(
    val packageName: String,
    val appName: String,
    val icon: Bitmap?,
)

class AppListViewModel(application: Application) : AndroidViewModel(application) {
    private val _allApps = MutableStateFlow<List<AppInfo>>(emptyList())
    private val _searchQuery = MutableStateFlow(value = "")
    val searchQuery = _searchQuery.asStateFlow()

    val apps = combine(_allApps, _searchQuery) { apps, query ->
        if (query.isBlank()) apps
        else apps.filter { it.appName.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true) }
    }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    private val _isLoading = MutableStateFlow(value = false)
    val isLoading = _isLoading.asStateFlow()

    init {
        loadApps()
    }

    fun loadApps() {
        viewModelScope.launch {
            _isLoading.value = true
            val pm = getApplication<Application>().packageManager

            // Run expensive operations in background
            val appInfos = try {
                withContext(Dispatchers.Default) { queryApps(pm) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("AppListViewModel", "Couldn't list the installed apps", e)
                _allApps.value
            } finally {
                _isLoading.value = false
            }

            _allApps.value = appInfos
        }
    }

    private fun queryApps(pm: PackageManager): List<AppInfo> {
        val installedApps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val myPackageName = getApplication<Application>().packageName

        return installedApps
            .asSequence()
            .filter { app ->
                if (app.packageName == myPackageName) return@filter false
                val hasLauncher = pm.getLaunchIntentForPackage(app.packageName) != null
                val isSystem = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                // Preinstalled apps users talk through (SMS, Phone, mail on many OEM builds) are
                // system apps; list those that have a launcher entry, skip the invisible plumbing.
                if (isSystem) return@filter hasLauncher

                // Cheap check first, the permission lookup is comparatively expensive
                hasLauncher || requestsNotifications(pm, app.packageName)
            }
            .map { app ->
                // Other apps' resources: one that is broken must not cost the whole list.
                AppInfo(
                    packageName = app.packageName,
                    appName = tolerating("the name of ${app.packageName}") { app.loadLabel(pm).toString() } ?: app.packageName,
                    icon = tolerating("the icon of ${app.packageName}") { drawableToSmallBitmap(app.loadIcon(pm)) }
                )
            }
            .sortedBy { it.appName.lowercase() }
            .toList()
    }

    private fun requestsNotifications(pm: PackageManager, packageName: String): Boolean {
        return try {
            val info = pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                android.Manifest.permission.POST_NOTIFICATIONS
            } else {
                "android.permission.POST_NOTIFICATIONS"
            }
            info.requestedPermissions?.contains(permission) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun drawableToSmallBitmap(drawable: Drawable): Bitmap {
        val size = 96 // 96x96 is plenty for list icons
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        return bitmap
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }
}
