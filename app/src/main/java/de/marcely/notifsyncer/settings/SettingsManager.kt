package de.marcely.notifsyncer.settings

import android.content.Context
import android.content.SharedPreferences
import de.marcely.notifsyncer.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import androidx.core.content.edit
import de.marcely.notifsyncer.overlay.OverlayTypeFilter
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.BubblePosition
import de.marcely.notifsyncer.overlay.FloatingIconForm
import de.marcely.notifsyncer.overlay.OverlayOtherAudioMode
import de.marcely.notifsyncer.overlay.OverlaySoundChannel
import de.marcely.notifsyncer.overlay.SpeechEngineType
import de.marcely.notifsyncer.overlay.WhisperModelSize
import de.marcely.notifsyncer.utils.Utils.round

class SettingsManager(private val context: Context) {
    companion object {
        /** The floating icon's background color until the user picks another. */
        const val DEFAULT_ICON_BG_COLOR = "#1C1E26"

        /** Highest search duration. Stands for searching constantly, see [isSearchConstant]. */
        const val CONSTANT_SEARCH_SECONDS = 180

        /** Marks an exported settings file (see exportJson). */
        private const val EXPORT_FORMAT = "insane-notif-sync-settings"
    }

    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        .also(::removeUnreadable)

    /** Before anything is read: a value of a wrong type would crash the app at every start. */
    private fun removeUnreadable(prefs: SharedPreferences) {
        val bad = prefs.all.filter { (key, value) -> SettingsSchema.isUnreadable(key, value) }.keys
        if (bad.isEmpty()) return
        android.util.Log.w("SettingsManager", "Resetting settings of a wrong type: $bad")
        prefs.edit { bad.forEach { remove(it) } }
    }

    
    private val _settingsChanged = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 64)
    val settingsChanged = _settingsChanged.asSharedFlow()

    init {
        _settingsChanged.tryEmit(Unit)
    }

    /** A stale or corrupt stored name (e.g. from a renamed constant) must not crash the app. */
    private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

    /**
     * ALWAYS (the default) connects at startup and on every network change; MANUAL never searches
     * on its own. MANUAL is shown as "Off"; the name stays because it is what's stored.
     */
    enum class AutoStartMode { ALWAYS, MANUAL, WIFI_WHITELIST, HOTSPOT_WHITELIST }
    enum class AppTheme { SYSTEM, LIGHT, DARK }
    enum class DestinationSharingDirection { BOTH, RECEIVE, SEND }

    var automationMaxSearchSeconds: Int
        get() = prefs.getInt("automation_max_search_seconds", 15)
        set(value) {
            if (value == automationMaxSearchSeconds) return
            prefs.edit().putInt("automation_max_search_seconds", value).apply()
        }

    /** Automatic searches follow each other without a pause. */
    val isSearchConstant: Boolean get() = automationMaxSearchSeconds >= CONSTANT_SEARCH_SECONDS

    /** Whitelist modes only: no automatic searching while their condition isn't met. */
    var stopSearchWhenAway: Boolean
        get() = prefs.getBoolean("stop_search_when_away", false)
        set(value) {
            if (value == stopSearchWhenAway) return
            prefs.edit().putBoolean("stop_search_when_away", value).apply()
        }

    var autoStartMode: AutoStartMode
        get() = enumOrDefault(prefs.getString("auto_start", null), AutoStartMode.ALWAYS)
        set(value) {
            if (value == autoStartMode) return
            prefs.edit().putString("auto_start", value.name).apply()
        }

    /** Look for a newer release when the user opens the app; never in the background. */
    var updateCheckOnOpen: Boolean
        get() = prefs.getBoolean("update_check_on_open", true)
        set(value) {
            if (value == updateCheckOnOpen) return
            prefs.edit().putBoolean("update_check_on_open", value).apply()
        }

    /** The app's and the overlay's light or dark look. */
    val appThemeFlow by lazy { MutableStateFlow(appTheme) }

    var appTheme: AppTheme
        get() = enumOrDefault(prefs.getString("theme", null), AppTheme.SYSTEM)
        set(value) {
            if (value == appTheme) return
            prefs.edit().putString("theme", value.name).apply()
            appThemeFlow.value = value
        }

    var ssidWhitelist: Set<String>
        get() = prefs.getStringSet("ssid_whitelist", emptySet()) ?: emptySet()
        set(value) {
            if (value == ssidWhitelist) return
            prefs.edit().putStringSet("ssid_whitelist", value).apply()
        }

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

    /**
     * The paired devices "Hotspot Detection" is limited to. Empty means all of them.
     */
    var hotspotWhitelist: Set<String>
        get() = prefs.getStringSet("hotspot_whitelist", emptySet()) ?: emptySet()
        set(value) {
            if (value == hotspotWhitelist) return
            prefs.edit().putStringSet("hotspot_whitelist", value).apply()
        }

    var stealthModeEnabled: Boolean
        get() = de.marcely.notifsyncer.xposed.StealthMode.IS_AVAILABLE && prefs.getBoolean("stealth_mode", false)
        set(value) {
            prefs.edit { putBoolean("stealth_mode", value && de.marcely.notifsyncer.xposed.StealthMode.IS_AVAILABLE) }
            _settingsChanged.tryEmit(Unit)
        }

    /** "Sync all apps" or the app whitelist changed: the service re-evaluates what the peer gets. */
    val syncFilterChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    var syncAllApps: Boolean
        get() = prefs.getBoolean("sync_all", true)
        set(value) {
            if (value == syncAllApps) return
            prefs.edit().putBoolean("sync_all", value).apply()
            syncFilterChanged.tryEmit(Unit)
        }

    var appWhitelist: Set<String>
        get() = prefs.getStringSet("whitelist", emptySet()) ?: emptySet()
        set(value) {
            if (value == appWhitelist) return
            prefs.edit().putStringSet("whitelist", value).apply()
            syncFilterChanged.tryEmit(Unit)
        }

    var showPersistentNotification: Boolean
        get() = prefs.getBoolean("show_notif", true)
        set(value) {
            if (value == showPersistentNotification) return
            prefs.edit().putBoolean("show_notif", value).apply()
            _settingsChanged.tryEmit(Unit)
        }

    var swipeSyncEnabled: Boolean
        get() = prefs.getBoolean("swipe_sync", true)
        set(value) {
            if (value == swipeSyncEnabled) return
            prefs.edit().putBoolean("swipe_sync", value).apply()
        }

    val showNotificationsFlow = MutableStateFlow(showNotifications)

    var showNotifications: Boolean
        get() = prefs.getBoolean("show_notifications", false)
        set(value) {
            if (value == showNotifications) return
            prefs.edit().putBoolean("show_notifications", value).apply()
            showNotificationsFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayEnabledFlow = MutableStateFlow(overlayEnabled)
    val overlayIncludeLocalDeviceFlow = MutableStateFlow(overlayIncludeLocalDevice)
    val overlayAutoStartFlow = MutableStateFlow(overlayAutoStart)
    val overlayTypeFilterFlow = MutableStateFlow(overlayTypeFilter)

    /**
     * Kinds of notifications the notification center shows. Without a stored value it follows the
     * former single choice ([overlayTypeFilter]), with timers and alarms added.
     */
    val overlayContentTypesFlow = MutableStateFlow(overlayContentTypes)

    var overlayContentTypes: Set<de.marcely.notifsyncer.overlay.OverlayContentType>
        get() {
            val stored = prefs.getString("overlay_content_types", null)
            if (stored != null) {
                return stored.split(',').mapNotNullTo(LinkedHashSet()) { name ->
                    de.marcely.notifsyncer.overlay.OverlayContentType.entries.firstOrNull { it.name == name.trim() }
                }
            }
            return when (overlayTypeFilter) {
                OverlayTypeFilter.ALL -> de.marcely.notifsyncer.overlay.OverlayContentType.entries.toSet()
                OverlayTypeFilter.MESSAGES_SOCIAL_ONLY -> setOf(
                    de.marcely.notifsyncer.overlay.OverlayContentType.CONVERSATIONS,
                    de.marcely.notifsyncer.overlay.OverlayContentType.TIMERS_ALARMS
                )
                OverlayTypeFilter.CONVERSATIONS_ONLY -> setOf(
                    de.marcely.notifsyncer.overlay.OverlayContentType.CONVERSATIONS,
                    de.marcely.notifsyncer.overlay.OverlayContentType.TIMERS_ALARMS
                )
            }
        }
        set(value) {
            if (value == overlayContentTypes && prefs.contains("overlay_content_types")) return
            prefs.edit().putString("overlay_content_types", value.joinToString(",") { it.name }).apply()
            overlayContentTypesFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }
    val overlayPanelPositionFlow = MutableStateFlow(overlayPanelPosition)
    val overlayPanelSizePercentFlow = MutableStateFlow(overlayPanelSizePercent)
    val overlayPanelMarginDpFlow = MutableStateFlow(overlayPanelMarginDp)
    val overlaySimpleNotificationCenterFlow = MutableStateFlow(prefs.getBoolean("overlay_simple_notif_center", true))
    val overlayReplaceTextWithVoiceFlow = MutableStateFlow(prefs.getBoolean("overlay_replace_text_with_voice", true))
    val overlaySpeechLanguageFlow = MutableStateFlow(prefs.getString("overlay_speech_language", "") ?: "")
    val overlayTtsVolumeFlow = MutableStateFlow(overlayTtsVolume)

    /** The short tones when the microphone opens and closes for a voice reply. */
    val overlaySoundEnabledFlow = MutableStateFlow(prefs.getBoolean("overlay_sound_enabled", true))

    var overlaySoundEnabled: Boolean
        get() = prefs.getBoolean("overlay_sound_enabled", true)
        set(value) {
            if (value == overlaySoundEnabled) return
            prefs.edit().putBoolean("overlay_sound_enabled", value).apply()
            overlaySoundEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Loudness of those tones; 1.0 is how loud they always were. */
    val overlaySoundVolumeFlow = MutableStateFlow(prefs.getFloat("overlay_sound_volume", 1f))

    var overlaySoundVolume: Float
        get() = prefs.getFloat("overlay_sound_volume", 1f)
        set(value) {
            if (value == overlaySoundVolume) return
            prefs.edit().putFloat("overlay_sound_volume", value).apply()
            overlaySoundVolumeFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlaySoundChannelFlow = MutableStateFlow(overlaySoundChannel)

    /** Audio stream messages are read aloud on (Voice = navigation guidance, as before). */
    val overlayTtsChannelFlow = MutableStateFlow(overlayTtsChannel)

    var overlayTtsChannel: OverlaySoundChannel
        get() = enumOrDefault(prefs.getString("overlay_tts_channel", null), OverlaySoundChannel.NAVIGATION)
        set(value) {
            if (value == overlayTtsChannel) return
            prefs.edit().putString("overlay_tts_channel", value.name).apply()
            overlayTtsChannelFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Name of the text-to-speech voice for reading aloud; empty = the engine's default for the language. */
    val overlayTtsVoiceFlow = MutableStateFlow(prefs.getString("overlay_tts_voice", "") ?: "")

    var overlayTtsVoice: String
        get() = prefs.getString("overlay_tts_voice", "") ?: ""
        set(value) {
            if (value == overlayTtsVoice) return
            prefs.edit().putString("overlay_tts_voice", value).apply()
            overlayTtsVoiceFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Read texts in the language they are written in, instead of everything in the primary one. */
    val overlayTtsDetectLanguageFlow = MutableStateFlow(prefs.getBoolean("overlay_tts_detect_language", true))

    var overlayTtsDetectLanguage: Boolean
        get() = prefs.getBoolean("overlay_tts_detect_language", true)
        set(value) {
            if (value == overlayTtsDetectLanguage) return
            prefs.edit().putBoolean("overlay_tts_detect_language", value).apply()
            overlayTtsDetectLanguageFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlaySoundChannel: OverlaySoundChannel
        get() = enumOrDefault(prefs.getString("overlay_sound_channel", null), OverlaySoundChannel.NOTIFICATION)
        set(value) {
            if (value == overlaySoundChannel) return
            prefs.edit().putString("overlay_sound_channel", value.name).apply()
            overlaySoundChannelFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    // ---- Export / import ---------------------------------------------------------------------

    /**
     * All settings as JSON, for a backup file. Pairings and this device's identity live in other
     * stores and are deliberately not part of it (restoring them elsewhere would break pairing).
     */
    fun exportJson(): String {
        val values = org.json.JSONObject()
        for ((key, value) in prefs.all) {
            val entry = org.json.JSONObject()
            when (value) {
                is Boolean -> entry.put("type", "boolean").put("value", value)
                is Int -> entry.put("type", "int").put("value", value)
                is Long -> entry.put("type", "long").put("value", value)
                is Float -> entry.put("type", "float").put("value", value.toDouble())
                is String -> entry.put("type", "string").put("value", value)
                is Set<*> -> entry.put("type", "stringSet").put("value", org.json.JSONArray(value.map { it.toString() }))
                else -> continue
            }
            values.put(key, entry)
        }
        return org.json.JSONObject()
            .put("format", EXPORT_FORMAT)
            .put("version", 1)
            .put("exportedAt", System.currentTimeMillis())
            .put("settings", values)
            .toString(2)
    }

    /**
     * Replaces all settings with those in [json] (from [exportJson]) and returns how many were
     * read. Written synchronously; the caller restarts the app so every part picks them up.
     * Leaves out what isn't a setting of this version, or not a possible value for it.
     * Throws IllegalArgumentException if it isn't such a file.
     */
    fun importJson(json: String): Int {
        val root = try {
            org.json.JSONObject(json)
        } catch (e: Exception) {
            throw IllegalArgumentException(context.getString(R.string.backup_not_settings))
        }
        if (root.optString("format") != EXPORT_FORMAT) throw IllegalArgumentException(context.getString(R.string.backup_not_ours))
        val values = root.optJSONObject("settings") ?: throw IllegalArgumentException(context.getString(R.string.backup_empty))
        val accepted = LinkedHashMap<String, Any>()
        for (key in values.keys()) {
            val entry = values.optJSONObject(key) ?: continue
            val value: Any? = try {
                when (entry.optString("type")) {
                    "boolean" -> entry.getBoolean("value")
                    "int" -> entry.getInt("value")
                    "float" -> entry.getDouble("value").toFloat()
                    "string" -> entry.getString("value")
                    "stringSet" -> entry.getJSONArray("value").let { a -> (0 until a.length()).mapTo(HashSet()) { a.getString(it) } }
                    else -> null
                }
            } catch (_: org.json.JSONException) {
                null
            }
            SettingsSchema.accept(key, value)?.let { accepted[key] = it }
        }
        if (accepted.isEmpty()) throw IllegalArgumentException(context.getString(R.string.backup_empty))

        val editor = prefs.edit().clear()
        for ((key, value) in accepted) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, value.mapTo(HashSet()) { it.toString() })
            }
        }
        editor.commit()
        // The speech model isn't in the backup: fetch it once the app runs with these settings.
        importState.edit().putBoolean("redownload_speech_model", true).commit()
        return accepted.size
    }

    /** Kept apart from the settings, so it's neither exported nor replaced by an import. */
    private val importState get() = context.getSharedPreferences("import_state", Context.MODE_PRIVATE)

    /** True once after an import (see [importJson]): the selected speech model should be downloaded. */
    fun consumeModelRedownloadAfterImport(): Boolean {
        if (!importState.getBoolean("redownload_speech_model", false)) return false
        importState.edit().remove("redownload_speech_model").apply()
        return true
    }

    /** Speed of messages read aloud: 1.0 is Android's normal rate; 1.2 was the fixed rate before. */
    val overlayTtsSpeechRateFlow = MutableStateFlow(prefs.getFloat("overlay_tts_speech_rate", 1.2f))

    var overlayTtsSpeechRate: Float
        get() = prefs.getFloat("overlay_tts_speech_rate", 1.2f)
        set(value) {
            if (value == overlayTtsSpeechRate) return
            prefs.edit().putFloat("overlay_tts_speech_rate", value).apply()
            overlayTtsSpeechRateFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayTtsVolume: Float
        get() = prefs.getFloat("overlay_tts_volume", 1.5f)
        set(value) {
            if (value == overlayTtsVolume) return
            prefs.edit().putFloat("overlay_tts_volume", value).apply()
            overlayTtsVolumeFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayAutoStart: Boolean
        get() = prefs.getBoolean("overlay_auto_start", true)
        set(value) {
            if (value == overlayAutoStart) return
            prefs.edit().putBoolean("overlay_auto_start", value).apply()
            overlayAutoStartFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Never show the remote device's name on cards (it's shown only with more than one paired device anyway). */
    val overlayHideRemoteDeviceNameFlow = MutableStateFlow(prefs.getBoolean("overlay_hide_remote_device_name", false))

    var overlayHideRemoteDeviceName: Boolean
        get() = prefs.getBoolean("overlay_hide_remote_device_name", false)
        set(value) {
            if (value == overlayHideRemoteDeviceName) return
            prefs.edit().putBoolean("overlay_hide_remote_device_name", value).apply()
            overlayHideRemoteDeviceNameFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Floating icon without its background plate: only the bell and the count. */
    val overlayIconHideBackgroundFlow = MutableStateFlow(prefs.getBoolean("overlay_icon_hide_background", false))

    var overlayIconHideBackground: Boolean
        get() = prefs.getBoolean("overlay_icon_hide_background", false)
        set(value) {
            if (value == overlayIconHideBackground) return
            prefs.edit().putBoolean("overlay_icon_hide_background", value).apply()
            overlayIconHideBackgroundFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Show pictures and stickers in the overlay, and sync them to the other device. */
    val overlayShowImagesFlow = MutableStateFlow(prefs.getBoolean("overlay_show_images", true))

    var overlayShowImages: Boolean
        get() = prefs.getBoolean("overlay_show_images", true)
        set(value) {
            if (value == overlayShowImages) return
            prefs.edit().putBoolean("overlay_show_images", value).apply()
            overlayShowImagesFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlaySimpleNotificationCenter: Boolean
        get() = prefs.getBoolean("overlay_simple_notif_center", true)
        set(value) {
            if (value == overlaySimpleNotificationCenter) return
            prefs.edit().putBoolean("overlay_simple_notif_center", value).apply()
            overlaySimpleNotificationCenterFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayReplaceTextWithVoice: Boolean
        get() = prefs.getBoolean("overlay_replace_text_with_voice", true)
        set(value) {
            if (value == overlayReplaceTextWithVoice) return
            prefs.edit().putBoolean("overlay_replace_text_with_voice", value).apply()
            overlayReplaceTextWithVoiceFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlaySpeechLanguagesFlow = MutableStateFlow(overlaySpeechLanguages)

    /**
     * Speech languages (BCP-47 tags), primary first; empty means the device language. Stored as an
     * ordered string: a StringSet would lose which language is the primary one.
     */
    var overlaySpeechLanguages: List<String>
        get() {
            prefs.getString("overlay_speech_languages_ordered", null)?.let { stored ->
                return stored.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            }
            // Older versions: an unordered set (its iteration order was the effective one), or one language.
            val set = prefs.getStringSet("overlay_speech_languages", null)
            if (set != null) return set.filter { it.isNotBlank() }.distinct()
            val single = prefs.getString("overlay_speech_language", "") ?: ""
            return if (single.isNotBlank()) listOf(single) else emptyList()
        }
        set(value) {
            val cleaned = value.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (cleaned == overlaySpeechLanguages && prefs.contains("overlay_speech_languages_ordered")) return
            prefs.edit().putString("overlay_speech_languages_ordered", cleaned.joinToString(",")).apply()
            overlaySpeechLanguagesFlow.value = cleaned
            _settingsChanged.tryEmit(Unit)
        }

    var overlayEnabled: Boolean
        get() = prefs.getBoolean("overlay_enabled", false)
        set(value) {
            if (value == overlayEnabled) return
            prefs.edit().putBoolean("overlay_enabled", value).apply()
            overlayEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIncludeLocalDevice: Boolean
        get() = prefs.getBoolean("overlay_include_local", true)
        set(value) {
            if (value == overlayIncludeLocalDevice) return
            prefs.edit().putBoolean("overlay_include_local", value).apply()
            overlayIncludeLocalDeviceFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /**
     * Which notifications the notification center shows. Replaces the former "Notification Types"
     * choice and the "Hide Non-Conversations" switch; without a stored value it is derived from
     * those (the switch was on by default, which meant conversations only).
     */
    var overlayTypeFilter: OverlayTypeFilter
        get() {
            prefs.getString("overlay_content_filter", null)?.let { stored ->
                return try { OverlayTypeFilter.valueOf(stored) } catch (_: Exception) { OverlayTypeFilter.CONVERSATIONS_ONLY }
            }
            if (prefs.getBoolean("overlay_hide_non_conversations", true)) return OverlayTypeFilter.CONVERSATIONS_ONLY
            return try {
                OverlayTypeFilter.valueOf(prefs.getString("overlay_type_filter", OverlayTypeFilter.ALL.name)!!)
            } catch (_: Exception) {
                OverlayTypeFilter.ALL
            }
        }
        set(value) {
            if (value == overlayTypeFilter) return
            prefs.edit().putString("overlay_content_filter", value.name).apply()
            overlayTypeFilterFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayIconSizeDpFlow = MutableStateFlow(prefs.getInt("overlay_icon_size", 56))
    val overlayIconBgColorHexFlow = MutableStateFlow(prefs.getString("overlay_icon_bg_color", DEFAULT_ICON_BG_COLOR) ?: DEFAULT_ICON_BG_COLOR)
    val overlayIconOpacityFlow = MutableStateFlow(prefs.getFloat("overlay_icon_opacity", 1.0f))
    val overlayIconFormFlow = MutableStateFlow(try { FloatingIconForm.valueOf(prefs.getString("overlay_icon_form", FloatingIconForm.CIRCLE.name)!!) } catch (_: Exception) { FloatingIconForm.CIRCLE })
    val overlaySwipeToCloseEnabledFlow = MutableStateFlow(prefs.getBoolean("overlay_swipe_to_close", true))
    val overlayDismissOnlyInOverlayFlow = MutableStateFlow(overlayDismissOnlyInOverlay)

    var overlayDismissOnlyInOverlay: Boolean
        get() = prefs.getBoolean("overlay_dismiss_only_in_overlay", true)
        set(value) {
            if (value == overlayDismissOnlyInOverlay) return
            prefs.edit().putBoolean("overlay_dismiss_only_in_overlay", value).apply()
            overlayDismissOnlyInOverlayFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayHeadsUpEnabledFlow = MutableStateFlow(overlayHeadsUpEnabled)
    val overlayOtherAudioModeFlow = MutableStateFlow(overlayOtherAudioMode)
    val overlayPanelHeightPercentFlow = MutableStateFlow(overlayPanelHeightPercent)
    val overlayMaxConversationMessagesFlow = MutableStateFlow(overlayMaxConversationMessages)
    val overlayCollapsedConversationMessagesFlow = MutableStateFlow(overlayCollapsedConversationMessages)
    val overlayTapToExpandFlow = MutableStateFlow(overlayTapToExpand)
    val experimentalLanguageDetectionFlow = MutableStateFlow(prefs.getBoolean("experimental_language_detection", false))

    /** Experimental: tell the spoken language with a model of its own (several speech languages). */
    var experimentalLanguageDetection: Boolean
        get() = prefs.getBoolean("experimental_language_detection", false)
        set(value) {
            if (value == experimentalLanguageDetection) return
            prefs.edit().putBoolean("experimental_language_detection", value).apply()
            experimentalLanguageDetectionFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** The language last understood by the language detection (ISO 639-1), or "". */
    var overlayLastHeardLanguage: String
        get() = prefs.getString("overlay_last_heard_language", "") ?: ""
        set(value) { prefs.edit().putString("overlay_last_heard_language", value).apply() }

    val overlaySpeechEngineFlow = MutableStateFlow(overlaySpeechEngine)
    val overlayWhisperModelFlow = MutableStateFlow(overlayWhisperModel)

    /** Speech recognizer for voice replies. */
    var overlaySpeechEngine: SpeechEngineType
        get() = enumOrDefault(prefs.getString("overlay_speech_engine", null), SpeechEngineType.GOOGLE)
        set(value) {
            if (value == overlaySpeechEngine) return
            prefs.edit().putString("overlay_speech_engine", value.name).apply()
            overlaySpeechEngineFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Model size used when [overlaySpeechEngine] is Whisper. */
    var overlayWhisperModel: WhisperModelSize
        get() = enumOrDefault(prefs.getString("overlay_whisper_model", null), WhisperModelSize.BASE)
        set(value) {
            if (value == overlayWhisperModel) return
            prefs.edit().putString("overlay_whisper_model", value.name).apply()
            overlayWhisperModelFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** How many messages of a conversation a collapsed card shows. */
    var overlayCollapsedConversationMessages: Int
        get() = prefs.getInt("overlay_collapsed_conversation_messages", 2)
        set(value) {
            if (value == overlayCollapsedConversationMessages) return
            prefs.edit().putInt("overlay_collapsed_conversation_messages", value).apply()
            overlayCollapsedConversationMessagesFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Tapping a card expands it (instead of reading it aloud); no long press needed. */
    var overlayTapToExpand: Boolean
        get() = prefs.getBoolean("overlay_tap_to_expand", true)
        set(value) {
            if (value == overlayTapToExpand) return
            prefs.edit().putBoolean("overlay_tap_to_expand", value).apply()
            overlayTapToExpandFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Height of the notification center as a share of the usable screen height. */
    var overlayPanelHeightPercent: Int
        get() = prefs.getInt("overlay_panel_height_percent", 100)
        set(value) {
            if (value == overlayPanelHeightPercent) return
            prefs.edit().putInt("overlay_panel_height_percent", value).apply()
            overlayPanelHeightPercentFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** How many messages of a conversation an expanded card shows. */
    var overlayMaxConversationMessages: Int
        get() = prefs.getInt("overlay_max_conversation_messages", 4)
        set(value) {
            if (value == overlayMaxConversationMessages) return
            prefs.edit().putInt("overlay_max_conversation_messages", value).apply()
            overlayMaxConversationMessagesFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /**
     * What happens to other audio (music) while messages are read aloud. Defaults from the former
     * on/off "overlay_duck_audio" switch.
     */
    var overlayOtherAudioMode: OverlayOtherAudioMode
        get() {
            val stored = prefs.getString("overlay_other_audio_mode", null)
            if (stored != null) {
                return try { OverlayOtherAudioMode.valueOf(stored) } catch (_: Exception) { OverlayOtherAudioMode.LOWER }
            }
            return if (prefs.getBoolean("overlay_duck_audio", true)) OverlayOtherAudioMode.LOWER else OverlayOtherAudioMode.OFF
        }
        set(value) {
            if (value == overlayOtherAudioMode) return
            prefs.edit().putString("overlay_other_audio_mode", value.name).apply()
            overlayOtherAudioModeFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Pop up a banner (Android Auto style heads-up) when a new message arrives while the panel is closed. */
    /** Pop-up when an alarm goes off or a timer runs out (shown only with Timers & Alarms on). */
    val overlayClockHeadsUpEnabledFlow = MutableStateFlow(prefs.getBoolean("overlay_clock_heads_up_enabled", true))

    var overlayClockHeadsUpEnabled: Boolean
        get() = prefs.getBoolean("overlay_clock_heads_up_enabled", true)
        set(value) {
            if (value == overlayClockHeadsUpEnabled) return
            prefs.edit().putBoolean("overlay_clock_heads_up_enabled", value).apply()
            overlayClockHeadsUpEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** A tap outside the open notification center closes it. */
    val overlayCloseOnOutsideTapFlow = MutableStateFlow(prefs.getBoolean("overlay_close_on_outside_tap", true))

    var overlayCloseOnOutsideTap: Boolean
        get() = prefs.getBoolean("overlay_close_on_outside_tap", true)
        set(value) {
            if (value == overlayCloseOnOutsideTap) return
            prefs.edit().putBoolean("overlay_close_on_outside_tap", value).apply()
            overlayCloseOnOutsideTapFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Keeps a history of the places paired devices sent, with a button for it in the notification center. */
    val locationHistoryEnabledFlow = MutableStateFlow(prefs.getBoolean("location_history_enabled", false))

    var locationHistoryEnabled: Boolean
        get() = prefs.getBoolean("location_history_enabled", false)
        set(value) {
            if (value == locationHistoryEnabled) return
            prefs.edit().putBoolean("location_history_enabled", value).apply()
            locationHistoryEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** How many days a place stays in the history. */
    val locationHistoryDaysFlow = MutableStateFlow(prefs.getInt("location_history_days", 14))

    var locationHistoryDays: Int
        get() = prefs.getInt("location_history_days", 14)
        set(value) {
            if (value == locationHistoryDays) return
            prefs.edit().putInt("location_history_days", value).apply()
            locationHistoryDaysFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /**
     * Experimental: an "Apps" view in the notification center that lists the Android Auto apps of
     * the other device (and of this one, when its notifications are included). Off by default; while
     * off, the overlay looks and behaves exactly as before and no catalog is requested.
     */
    val experimentalCarAppsEnabledFlow = MutableStateFlow(prefs.getBoolean("experimental_car_apps", false))

    var experimentalCarAppsEnabled: Boolean
        get() = prefs.getBoolean("experimental_car_apps", false)
        set(value) {
            if (value == experimentalCarAppsEnabled) return
            prefs.edit().putBoolean("experimental_car_apps", value).apply()
            experimentalCarAppsEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /**
     * Experimental car apps, on the device that has the apps: the connected device may list this
     * device's apps, see and control its media and browse its media apps. Off by default; while
     * off, such requests are answered with "sharing is off" and nothing is scanned or watched.
     */
    val carAppsShareEnabledFlow = MutableStateFlow(prefs.getBoolean("car_apps_share", false))

    var carAppsShareEnabled: Boolean
        get() = prefs.getBoolean("car_apps_share", false)
        set(value) {
            if (value == carAppsShareEnabled) return
            prefs.edit().putBoolean("car_apps_share", value).apply()
            carAppsShareEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Experimental car apps: media apps' pictures may be downloaded over mobile data. */
    val carAppsImagesOnMobileDataFlow = MutableStateFlow(prefs.getBoolean("car_apps_images_mobile_data", true))

    var carAppsImagesOnMobileData: Boolean
        get() = prefs.getBoolean("car_apps_images_mobile_data", true)
        set(value) {
            if (value == carAppsImagesOnMobileData) return
            prefs.edit().putBoolean("car_apps_images_mobile_data", value).apply()
            carAppsImagesOnMobileDataFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayHeadsUpEnabled: Boolean
        get() = prefs.getBoolean("overlay_heads_up_enabled", true)
        set(value) {
            if (value == overlayHeadsUpEnabled) return
            prefs.edit().putBoolean("overlay_heads_up_enabled", value).apply()
            overlayHeadsUpEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayHeaderReversedFlow = MutableStateFlow(overlayHeaderReversed)

    /** Mirrors the notification center header: close button on the left, title on the right. */
    var overlayHeaderReversed: Boolean
        get() = prefs.getBoolean("overlay_header_reversed", false)
        set(value) {
            if (value == overlayHeaderReversed) return
            prefs.edit().putBoolean("overlay_header_reversed", value).apply()
            overlayHeaderReversedFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayDelayedCounterResetFlow = MutableStateFlow(overlayDelayedCounterReset)
    val overlayCounterResetDelaySecFlow = MutableStateFlow(overlayCounterResetDelaySec)

    /** When true, unseen notifications are only counted as seen once the overlay stayed open for [overlayCounterResetDelaySec]. */
    var overlayDelayedCounterReset: Boolean
        get() = prefs.getBoolean("overlay_delayed_counter_reset", true)
        set(value) {
            if (value == overlayDelayedCounterReset) return
            prefs.edit().putBoolean("overlay_delayed_counter_reset", value).apply()
            overlayDelayedCounterResetFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayCounterResetDelaySec: Float
        get() = prefs.getFloat("overlay_counter_reset_delay_secf", 0.3F)
        set(value) {
            if (value == overlayCounterResetDelaySec) return
            prefs.edit().putFloat("overlay_counter_reset_delay_secf", value).apply()
            overlayCounterResetDelaySecFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIconSizeDp: Int
        get() = prefs.getInt("overlay_icon_size", 56)
        set(value) {
            if (value == overlayIconSizeDp) return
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
            if (value == overlayPanelPosition) return
            prefs.edit().putString("overlay_panel_position", value.name).apply()
            overlayPanelPositionFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayPanelSizePercent: Int
        get() = prefs.getInt("overlay_panel_size_percent", 75)
        set(value) {
            if (value == overlayPanelSizePercent) return
            prefs.edit().putInt("overlay_panel_size_percent", value).apply()
            overlayPanelSizePercentFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayPanelMarginDp: Int
        get() = prefs.getInt("overlay_panel_margin_dp", 0)
        set(value) {
            if (value == overlayPanelMarginDp) return
            prefs.edit().putInt("overlay_panel_margin_dp", value).apply()
            overlayPanelMarginDpFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val overlayIconX: Int
        get() = prefs.getInt("overlay_icon_x", BubblePosition.UNSET)

    val overlayIconY: Int
        get() = prefs.getInt("overlay_icon_y", BubblePosition.UNSET)

    /** Both coordinates at once, so the bubble never jumps to a half-updated position. */
    val overlayIconPositionFlow = MutableStateFlow(overlayIconX to overlayIconY)

    fun setOverlayIconPosition(x: Int, y: Int) {
        // A chosen position must not look like an unset one.
        val newX = if (x == BubblePosition.UNSET) 0 else x
        val newY = if (y == BubblePosition.UNSET) 0 else y
        if (newX == overlayIconX && newY == overlayIconY) return
        prefs.edit().putInt("overlay_icon_x", newX).putInt("overlay_icon_y", newY).apply()
        overlayIconPositionFlow.value = newX to newY
    }

    fun resetOverlayIconPosition() {
        prefs.edit().remove("overlay_icon_x").remove("overlay_icon_y").apply()
        overlayIconPositionFlow.value = BubblePosition.UNSET to BubblePosition.UNSET
    }

    var overlayIconBgColorHex: String
        get() = prefs.getString("overlay_icon_bg_color", DEFAULT_ICON_BG_COLOR) ?: DEFAULT_ICON_BG_COLOR
        set(value) {
            if (value == overlayIconBgColorHex) return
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
            if (value == overlayIconForm) return
            prefs.edit().putString("overlay_icon_form", value.name).apply()
            overlayIconFormFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlaySwipeToCloseEnabled: Boolean
        get() = prefs.getBoolean("overlay_swipe_to_close", true)
        set(value) {
            if (value == overlaySwipeToCloseEnabled) return
            prefs.edit().putBoolean("overlay_swipe_to_close", value).apply()
            overlaySwipeToCloseEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var overlayIconOpacity: Float
        get() = prefs.getFloat("overlay_icon_opacity", 1.0f)
        set(value) {
            if (value == overlayIconOpacity) return
            prefs.edit().putFloat("overlay_icon_opacity", value).apply()
            overlayIconOpacityFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val destinationSharingEnabledFlow = MutableStateFlow(destinationSharingEnabled)
    val destinationSharingTimeoutMinutesFlow = MutableStateFlow(destinationSharingTimeoutMinutes)

    var destinationSharingEnabled: Boolean
        get() = prefs.getBoolean("destination_sharing_enabled", false)
        set(value) {
            if (value == destinationSharingEnabled) return
            prefs.edit().putBoolean("destination_sharing_enabled", value).apply()
            destinationSharingEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var destinationSharingDirection: DestinationSharingDirection
        get() = enumOrDefault(prefs.getString("destination_sharing_direction", null), DestinationSharingDirection.BOTH)
        set(value) {
            if (value == destinationSharingDirection) return
            prefs.edit().putString("destination_sharing_direction", value.name).apply()
            _settingsChanged.tryEmit(Unit)
        }

    val canSendDestinations: Boolean
        get() = destinationSharingEnabled && destinationSharingDirection != DestinationSharingDirection.RECEIVE

    val canReceiveDestinations: Boolean
        get() = destinationSharingEnabled && destinationSharingDirection != DestinationSharingDirection.SEND

    val destinationSharingRootLaunchFlow = MutableStateFlow(destinationSharingRootLaunch)

    /** Root only: open received destinations on the virtual display that already runs the maps/navigation app. */
    var destinationSharingRootLaunch: Boolean
        get() = prefs.getBoolean("destination_sharing_root_launch", false)
        set(value) {
            if (value == destinationSharingRootLaunch) return
            prefs.edit().putBoolean("destination_sharing_root_launch", value).apply()
            destinationSharingRootLaunchFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    var destinationSharingTimeoutMinutes: Int
        get() = prefs.getInt("destination_sharing_timeout_minutes", 20)
        set(value) {
            if (value == destinationSharingTimeoutMinutes) return
            prefs.edit().putInt("destination_sharing_timeout_minutes", value).apply()
            destinationSharingTimeoutMinutesFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    // ── Assistant actions (DriveBy-Auto) ───────────────────────────────────

    val assistantActionsEnabledFlow = MutableStateFlow(assistantActionsEnabled)

    /** Alarms, timers and text messages of DriveBy-Auto's assistant pass between the devices. Off until turned on. */
    var assistantActionsEnabled: Boolean
        get() = prefs.getBoolean("assistant_actions_enabled", false)
        set(value) {
            if (value == assistantActionsEnabled) return
            prefs.edit().putBoolean("assistant_actions_enabled", value).apply()
            assistantActionsEnabledFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val assistantActionsForwardFlow = MutableStateFlow(assistantActionsForward)

    /** DriveBy-Auto on this device may pass them to the connected device. */
    var assistantActionsForward: Boolean
        get() = prefs.getBoolean("assistant_actions_forward", true)
        set(value) {
            if (value == assistantActionsForward) return
            prefs.edit().putBoolean("assistant_actions_forward", value).apply()
            assistantActionsForwardFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    val assistantActionsReceiveFlow = MutableStateFlow(assistantActionsReceive)

    /** Those the connected device passes on are carried out on this device. */
    var assistantActionsReceive: Boolean
        get() = prefs.getBoolean("assistant_actions_receive", true)
        set(value) {
            if (value == assistantActionsReceive) return
            prefs.edit().putBoolean("assistant_actions_receive", value).apply()
            assistantActionsReceiveFlow.value = value
            _settingsChanged.tryEmit(Unit)
        }

    /** Paired devices that said (once verified) that DriveBy-Auto is installed on them. */
    var driveByAutoPeers: Set<String>
        get() = prefs.getStringSet("assistant_actions_driveby_peers", null).orEmpty()
        set(value) {
            prefs.edit().putStringSet("assistant_actions_driveby_peers", value).apply()
        }

    val canForwardAssistantActions: Boolean get() = assistantActionsEnabled && assistantActionsForward
    val canReceiveAssistantActions: Boolean get() = assistantActionsEnabled && assistantActionsReceive

    /**
     * SHA-256 of the signing certificate of the DriveBy-Auto that may pass actions on, taken when
     * the feature was turned on (or on its first use). Null: not yet known.
     */
    var trustedDriveByAutoCert: String?
        get() = prefs.getString("assistant_actions_trusted_cert", null)
        set(value) {
            prefs.edit().putString("assistant_actions_trusted_cert", value).apply()
        }
}
