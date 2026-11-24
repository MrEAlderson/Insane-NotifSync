package de.marcely.notifsyncer.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import androidx.core.content.edit
import de.marcely.notifsyncer.overlay.OverlayTypeFilter
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.FloatingIconForm

class SettingsManager(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    
    private val _settingsChanged = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 64)
    val settingsChanged = _settingsChanged.asSharedFlow()

    init {
        _settingsChanged.tryEmit(Unit)
    }

    /** A stale or corrupt stored name (e.g. from a renamed constant) must not crash the app. */
    private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

    /** ALWAYS (the default) connects at startup and on every network change; MANUAL never does. */
    enum class AutoStartMode { ALWAYS, MANUAL, WIFI_WHITELIST, HOTSPOT_WHITELIST }
    enum class AppTheme { SYSTEM, LIGHT, DARK }

    var automationMaxSearchSeconds: Int
        get() = prefs.getInt("automation_max_search_seconds", 15)
        set(value) = prefs.edit().putInt("automation_max_search_seconds", value).apply()

    var autoStartMode: AutoStartMode
        get() = enumOrDefault(prefs.getString("auto_start", null), AutoStartMode.ALWAYS)
        set(value) = prefs.edit().putString("auto_start", value.name).apply()

    var appTheme: AppTheme
        get() = enumOrDefault(prefs.getString("theme", null), AppTheme.SYSTEM)
        set(value) = prefs.edit().putString("theme", value.name).apply()

    var ssidWhitelist: Set<String>
        get() = prefs.getStringSet("ssid_whitelist", emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet("ssid_whitelist", value).apply()

    fun addSsid(ssid: String) {
        val current = ssidWhitelist.toMutableSet()
        current.add(ssid)
        ssidWhitelist = current
    }

    fun removeSsid(ssid: String) {
        val current = ssidWhitelist.toMutableSet()
        current.remove(ssid)
        ssidWhitelist = current
    }

    var stealthModeEnabled: Boolean
        get() = false
        set(_) {
            prefs.edit(commit = true) { putBoolean("stealth_mode", false) }
            _settingsChanged.tryEmit(Unit)
        }

    var syncAllApps: Boolean
        get() = prefs.getBoolean("sync_all", true)
        set(value) = prefs.edit().putBoolean("sync_all", value).apply()

    var appWhitelist: Set<String>
        get() = prefs.getStringSet("whitelist", emptySet()) ?: emptySet()
        set(value) = prefs.edit().putStringSet("whitelist", value).apply()

    var showPersistentNotification: Boolean
        get() = prefs.getBoolean("show_notif", true)
        set(value) = prefs.edit().putBoolean("show_notif", value).apply()

    var swipeSyncEnabled: Boolean
        get() = prefs.getBoolean("swipe_sync", true)
        set(value) = prefs.edit().putBoolean("swipe_sync", value).apply()

    val showNotificationsFlow = MutableStateFlow(showNotifications)

    var showNotifications: Boolean
        get() = prefs.getBoolean("show_notifications", true)
        set(value) {
            prefs.edit().putBoolean("show_notifications", value).apply()
            showNotificationsFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayEnabledFlow = MutableStateFlow(overlayEnabled)
    val overlayIncludeLocalDeviceFlow = MutableStateFlow(overlayIncludeLocalDevice)
    val overlayHideNonConversationsFlow = MutableStateFlow(overlayHideNonConversations)
    val overlayAutoStartFlow = MutableStateFlow(overlayAutoStart)
    val overlayTypeFilterFlow = MutableStateFlow(overlayTypeFilter)
    val overlayPanelPositionFlow = MutableStateFlow(overlayPanelPosition)
    val overlayPanelSizePercentFlow = MutableStateFlow(overlayPanelSizePercent)
    val overlayPanelMarginDpFlow = MutableStateFlow(overlayPanelMarginDp)
    val overlaySimpleNotificationCenterFlow = MutableStateFlow(prefs.getBoolean("overlay_simple_notif_center", false))
    val overlayReplaceTextWithVoiceFlow = MutableStateFlow(prefs.getBoolean("overlay_replace_text_with_voice", false))
    val overlaySpeechLanguageFlow = MutableStateFlow(prefs.getString("overlay_speech_language", "") ?: "")
    val overlayTtsVolumeFlow = MutableStateFlow(overlayTtsVolume)

    var overlayTtsVolume: Float
        get() = prefs.getFloat("overlay_tts_volume", 1.5f)
        set(value) {
            prefs.edit().putFloat("overlay_tts_volume", value).apply()
            overlayTtsVolumeFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayHideNonConversations: Boolean
        get() = prefs.getBoolean("overlay_hide_non_conversations", true)
        set(value) {
            prefs.edit().putBoolean("overlay_hide_non_conversations", value).apply()
            overlayHideNonConversationsFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayAutoStart: Boolean
        get() = prefs.getBoolean("overlay_auto_start", true)
        set(value) {
            prefs.edit().putBoolean("overlay_auto_start", value).apply()
            overlayAutoStartFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlaySimpleNotificationCenter: Boolean
        get() = prefs.getBoolean("overlay_simple_notif_center", false)
        set(value) {
            prefs.edit().putBoolean("overlay_simple_notif_center", value).apply()
            overlaySimpleNotificationCenterFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayReplaceTextWithVoice: Boolean
        get() = prefs.getBoolean("overlay_replace_text_with_voice", false)
        set(value) {
            prefs.edit().putBoolean("overlay_replace_text_with_voice", value).apply()
            overlayReplaceTextWithVoiceFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlaySpeechLanguagesFlow = MutableStateFlow(overlaySpeechLanguages)

    var overlaySpeechLanguages: Set<String>
        get() {
            val set = prefs.getStringSet("overlay_speech_languages", null)
            if (set != null) return set
            val single = prefs.getString("overlay_speech_language", "") ?: ""
            return if (single.isNotBlank()) setOf(single) else emptySet()
        }
        set(value) {
            prefs.edit().putStringSet("overlay_speech_languages", value).apply()
            overlaySpeechLanguagesFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayEnabled: Boolean
        get() = prefs.getBoolean("overlay_enabled", false)
        set(value) {
            prefs.edit().putBoolean("overlay_enabled", value).apply()
            overlayEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIncludeLocalDevice: Boolean
        get() = prefs.getBoolean("overlay_include_local", true)
        set(value) {
            prefs.edit().putBoolean("overlay_include_local", value).apply()
            overlayIncludeLocalDeviceFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayTypeFilter: OverlayTypeFilter
        get() = try {
            OverlayTypeFilter.valueOf(prefs.getString("overlay_type_filter", OverlayTypeFilter.ALL.name)!!)
        } catch (_: Exception) {
            OverlayTypeFilter.ALL
        }
        set(value) {
            prefs.edit().putString("overlay_type_filter", value.name).apply()
            overlayTypeFilterFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayIconSizeDpFlow = MutableStateFlow(prefs.getInt("overlay_icon_size", 56))
    val overlayIconBgColorHexFlow = MutableStateFlow(prefs.getString("overlay_icon_bg_color", "#1C1E26") ?: "#1C1E26")
    val overlayIconOpacityFlow = MutableStateFlow(prefs.getFloat("overlay_icon_opacity", 1.0f))
    val overlayIconFormFlow = MutableStateFlow(try { FloatingIconForm.valueOf(prefs.getString("overlay_icon_form", FloatingIconForm.CIRCLE.name)!!) } catch (_: Exception) { FloatingIconForm.CIRCLE })
    val overlaySwipeToCloseEnabledFlow = MutableStateFlow(prefs.getBoolean("overlay_swipe_to_close", true))
    val overlayDismissOnlyInOverlayFlow = MutableStateFlow(overlayDismissOnlyInOverlay)

    var overlayDismissOnlyInOverlay: Boolean
        get() = prefs.getBoolean("overlay_dismiss_only_in_overlay", false)
        set(value) {
            prefs.edit().putBoolean("overlay_dismiss_only_in_overlay", value).apply()
            overlayDismissOnlyInOverlayFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayHeadsUpEnabledFlow = MutableStateFlow(overlayHeadsUpEnabled)
    val overlayDuckAudioFlow = MutableStateFlow(overlayDuckAudio)

    /** Pop up a banner (Android Auto style heads-up) when a new message arrives while the panel is closed. */
    var overlayHeadsUpEnabled: Boolean
        get() = prefs.getBoolean("overlay_heads_up_enabled", true)
        set(value) {
            prefs.edit().putBoolean("overlay_heads_up_enabled", value).apply()
            overlayHeadsUpEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Lower (duck) other audio such as music while messages are read aloud or a voice reply is recorded. */
    var overlayDuckAudio: Boolean
        get() = prefs.getBoolean("overlay_duck_audio", true)
        set(value) {
            prefs.edit().putBoolean("overlay_duck_audio", value).apply()
            overlayDuckAudioFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayHeaderReversedFlow = MutableStateFlow(overlayHeaderReversed)

    /** Mirrors the notification center header: close button on the left, title on the right. */
    var overlayHeaderReversed: Boolean
        get() = prefs.getBoolean("overlay_header_reversed", false)
        set(value) {
            prefs.edit().putBoolean("overlay_header_reversed", value).apply()
            overlayHeaderReversedFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayDelayedCounterResetFlow = MutableStateFlow(overlayDelayedCounterReset)
    val overlayCounterResetDelaySecFlow = MutableStateFlow(overlayCounterResetDelaySec)

    /** When true, unseen notifications are only counted as seen once the overlay stayed open for [overlayCounterResetDelaySec]. */
    var overlayDelayedCounterReset: Boolean
        get() = prefs.getBoolean("overlay_delayed_counter_reset", false)
        set(value) {
            prefs.edit().putBoolean("overlay_delayed_counter_reset", value).apply()
            overlayDelayedCounterResetFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayCounterResetDelaySec: Int
        get() = prefs.getInt("overlay_counter_reset_delay_sec", 2)
        set(value) {
            prefs.edit().putInt("overlay_counter_reset_delay_sec", value).apply()
            overlayCounterResetDelaySecFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIconSizeDp: Int
        get() = prefs.getInt("overlay_icon_size", 56)
        set(value) {
            prefs.edit().putInt("overlay_icon_size", value).apply()
            overlayIconSizeDpFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayPanelPosition: OverlayPanelPosition
        get() = try {
            OverlayPanelPosition.valueOf(prefs.getString("overlay_panel_position", OverlayPanelPosition.BOTTOM_RIGHT.name)!!)
        } catch (_: Exception) {
            OverlayPanelPosition.BOTTOM_RIGHT
        }
        set(value) {
            prefs.edit().putString("overlay_panel_position", value.name).apply()
            overlayPanelPositionFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayPanelSizePercent: Int
        get() = prefs.getInt("overlay_panel_size_percent", 75)
        set(value) {
            prefs.edit().putInt("overlay_panel_size_percent", value).apply()
            overlayPanelSizePercentFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayPanelMarginDp: Int
        get() = prefs.getInt("overlay_panel_margin_dp", 0)
        set(value) {
            prefs.edit().putInt("overlay_panel_margin_dp", value).apply()
            overlayPanelMarginDpFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIconX: Int
        get() = prefs.getInt("overlay_icon_x", -1)
        set(value) = prefs.edit().putInt("overlay_icon_x", value).apply()

    var overlayIconY: Int
        get() = prefs.getInt("overlay_icon_y", -1)
        set(value) = prefs.edit().putInt("overlay_icon_y", value).apply()

    var overlayIconBgColorHex: String
        get() = prefs.getString("overlay_icon_bg_color", "#1C1E26") ?: "#1C1E26"
        set(value) {
            prefs.edit().putString("overlay_icon_bg_color", value).apply()
            overlayIconBgColorHexFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIconForm: FloatingIconForm
        get() = try {
            FloatingIconForm.valueOf(prefs.getString("overlay_icon_form", FloatingIconForm.CIRCLE.name)!!)
        } catch (_: Exception) {
            FloatingIconForm.CIRCLE
        }
        set(value) {
            prefs.edit().putString("overlay_icon_form", value.name).apply()
            overlayIconFormFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlaySwipeToCloseEnabled: Boolean
        get() = prefs.getBoolean("overlay_swipe_to_close", true)
        set(value) {
            prefs.edit().putBoolean("overlay_swipe_to_close", value).apply()
            overlaySwipeToCloseEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIconOpacity: Float
        get() = prefs.getFloat("overlay_icon_opacity", 1.0f)
        set(value) {
            prefs.edit().putFloat("overlay_icon_opacity", value).apply()
            overlayIconOpacityFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val destinationSharingEnabledFlow = MutableStateFlow(destinationSharingEnabled)
    val destinationSharingTimeoutMinutesFlow = MutableStateFlow(destinationSharingTimeoutMinutes)

    var destinationSharingEnabled: Boolean
        get() = prefs.getBoolean("destination_sharing_enabled", true)
        set(value) {
            prefs.edit().putBoolean("destination_sharing_enabled", value).apply()
            destinationSharingEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var destinationSharingTimeoutMinutes: Int
        get() = prefs.getInt("destination_sharing_timeout_minutes", 20)
        set(value) {
            prefs.edit().putInt("destination_sharing_timeout_minutes", value).apply()
            destinationSharingTimeoutMinutesFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }
}
