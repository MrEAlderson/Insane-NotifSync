package de.marcely.notifsyncer.ui

import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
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
            val appInfos = withContext(Dispatchers.Default) {
                val installedApps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                val myPackageName = getApplication<Application>().packageName
                
                installedApps
                    .asSequence()
                    .filter { app ->
                        val isSystem = (app.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                        val isNotMe = app.packageName != myPackageName
                        
                        val requestsNotifications = try {
                            val info = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
                            val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                android.Manifest.permission.POST_NOTIFICATIONS
                            } else {
                                "android.permission.POST_NOTIFICATIONS"
                            }
                            info.requestedPermissions?.contains(permission) == true
                        } catch (_: Exception) {
                            false
                        }
                        val hasLauncher = pm.getLaunchIntentForPackage(app.packageName) != null

                        !isSystem && isNotMe && (requestsNotifications || hasLauncher)
                    }
                    .map { app ->
                        AppInfo(
                            packageName = app.packageName,
                            appName = app.loadLabel(pm).toString(),
                            icon = drawableToSmallBitmap(app.loadIcon(pm))
                        )
                    }
                    .sortedBy { it.appName.lowercase() }
                    .toList()
            }
            
            _allApps.value = appInfos
            _isLoading.value = false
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
