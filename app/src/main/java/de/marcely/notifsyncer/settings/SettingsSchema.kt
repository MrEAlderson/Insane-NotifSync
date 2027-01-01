package de.marcely.notifsyncer.settings

/**
 * The type of every stored setting, and the range of the numbers. A value of another type makes
 * SharedPreferences throw when it is read, which is at the start of the app: such values must
 * neither get in from a file nor stay.
 */
internal object SettingsSchema {
    private sealed interface Type
    private data object Bool : Type
    private data object Text : Type
    private data object TextSet : Type
    private data class Whole(val range: IntRange) : Type
    private data class Decimal(val min: Float, val max: Float) : Type

    private val types: Map<String, Type> = buildMap {
        for (key in listOf(
            "assistant_actions_enabled", "assistant_actions_forward", "assistant_actions_receive",
            "car_apps_images_mobile_data", "car_apps_share", "destination_sharing_enabled",
            "destination_sharing_root_launch", "experimental_car_apps", "experimental_language_detection",
            "location_history_enabled", "overlay_auto_start", "overlay_clock_heads_up_enabled",
            "overlay_close_on_outside_tap", "overlay_delayed_counter_reset", "overlay_dismiss_only_in_overlay",
            "overlay_duck_audio", "overlay_enabled", "overlay_header_reversed", "overlay_heads_up_enabled",
            "overlay_hide_non_conversations", "overlay_hide_remote_device_name", "overlay_icon_hide_background",
            "overlay_include_local", "overlay_replace_text_with_voice", "overlay_show_images",
            "overlay_simple_notif_center", "overlay_sound_enabled", "overlay_swipe_to_close",
            "overlay_tap_to_expand", "overlay_tts_detect_language", "show_notif", "show_notifications",
            "stealth_mode", "stop_search_when_away", "swipe_sync", "sync_all",
            "update_check_on_open"
        )) put(key, Bool)
        for (key in listOf(
            "assistant_actions_trusted_cert", "auto_start", "destination_sharing_direction",
            "overlay_content_filter", "overlay_content_types", "overlay_icon_bg_color", "overlay_icon_form",
            "overlay_last_heard_language", "overlay_other_audio_mode", "overlay_panel_position",
            "overlay_sound_channel", "overlay_speech_engine", "overlay_speech_language",
            "overlay_speech_languages_ordered", "overlay_tts_channel", "overlay_tts_voice",
            "overlay_type_filter", "overlay_whisper_model", "theme"
        )) put(key, Text)
        for (key in listOf(
            "assistant_actions_driveby_peers", "hotspot_whitelist", "overlay_speech_languages",
            "ssid_whitelist", "whitelist"
        )) put(key, TextSet)

        put("automation_max_search_seconds", Whole(5..SettingsManager.CONSTANT_SEARCH_SECONDS))
        put("destination_sharing_timeout_minutes", Whole(1..60))
        put("location_history_days", Whole(1..90))
        put("overlay_collapsed_conversation_messages", Whole(1..10))
        put("overlay_max_conversation_messages", Whole(1..20))
        put("overlay_icon_size", Whole(36..200))
        put("overlay_icon_x", Whole(Int.MIN_VALUE..Int.MAX_VALUE))
        put("overlay_icon_y", Whole(Int.MIN_VALUE..Int.MAX_VALUE))
        put("overlay_panel_height_percent", Whole(30..100))
        put("overlay_panel_size_percent", Whole(40..100))
        put("overlay_panel_margin_dp", Whole(0..48))

        put("overlay_counter_reset_delay_secf", Decimal(0.1f, 3f))
        put("overlay_icon_opacity", Decimal(0.2f, 1f))
        put("overlay_sound_volume", Decimal(0.1f, 3f))
        put("overlay_tts_speech_rate", Decimal(0.5f, 2.5f))
        put("overlay_tts_volume", Decimal(0.2f, 3f))
    }

    val keys: Set<String> get() = types.keys

    /** Whether reading [key] would fail with [value] stored. Settings no longer in use don't matter. */
    fun isUnreadable(key: String, value: Any?): Boolean = when (types[key]) {
        null -> false
        Bool -> value !is Boolean
        Text -> value !is String
        TextSet -> value !is Set<*>
        is Whole -> value !is Int
        is Decimal -> value !is Float
    }

    /** [value] as it may be stored for [key], numbers brought into their range; null if it can't be. */
    fun accept(key: String, value: Any?): Any? {
        if (types[key] == null || isUnreadable(key, value)) return null
        return when (val type = types[key]) {
            is Whole -> (value as Int).coerceIn(type.range)
            is Decimal -> (value as Float).takeIf { it.isFinite() }?.coerceIn(type.min, type.max)
            else -> value
        }
    }
}
