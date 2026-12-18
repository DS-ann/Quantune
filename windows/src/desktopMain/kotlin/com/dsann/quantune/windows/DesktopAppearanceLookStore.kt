package com.dsann.quantune.windows

import java.util.UUID
import java.util.prefs.Preferences

data class DesktopAppearanceLook(
    val id: String,
    val name: String,
    val createdAt: Long
)

/**
 * Stores named snapshots of visual/player preferences under the main Quantune
 * preference node. Because the data lives in that tree it is also included in
 * the normal .qbackup export and restore.
 */
internal class DesktopAppearanceLookStore(
    private val preferences: Preferences
) {
    private val looksNode = preferences.node("appearanceLooks")

    private val keys = listOf(
        "theme_mode",
        "darkTheme",
        "appearance_preset",
        "custom_accent_color",
        "dynamic_album_theme",
        "amoled_black",
        "genre_card_gradient_style",
        "ui_corner_style",
        "player_artwork_shape",
        "player_artwork_scale",
        "player_background_style",
        "now_playing_cover_animation",
        "mini_player_style",
        "mini_player_control_shape",
        "mini_player_control_icons",
        "mini_player_progress",
        "minimizer_background_style",
        "minimizer_compact_artwork_size",
        "player_layout",
        "player_buttons_pill",
        "player_button_style",
        "player_buttons",
        "session_buttons",
        "player_title_align",
        "player_title_size",
        "player_title_weight",
        "player_title_scroll",
        "player_times",
        "scrubber_style",
        "scrubber_color",
        "scrubber_thickness",
        "scrubber_thumb_style",
        "lyrics_text_size",
        "lyrics_cadence_enabled",
        "show_synced_lyrics_in_player",
        "lyrics_alignment",
        "lyrics_font_family",
        "lyrics_color_style",
        "ui_density",
        "tapered_song_dividers",
        "ui_font_family",
        "ui_font_scale",
        "ui_font_weight",
        "ui_letter_spacing",
        "nav_label_mode",
        "nav_bar_style",
        "nav_bar_size",
        "player_animation_frame_rate",
        "visualizerEnabled",
        "visualizerStyle",
        "player_visualizer_color_style"
    )

    fun list(): List<DesktopAppearanceLook> =
        looksNode.childrenNames().mapNotNull { id ->
            runCatching {
                val node = looksNode.node(id)
                val name = node.get("name", "").trim()
                if (name.isBlank()) null
                else DesktopAppearanceLook(id, name, node.getLong("createdAt", 0L))
            }.getOrNull()
        }.sortedByDescending { it.createdAt }

    fun save(rawName: String): DesktopAppearanceLook {
        val name = rawName.trim().replace(Regex("\\s+"), " ").take(40)
        require(name.isNotBlank()) { "Enter a name for this look." }
        val current = list()
        require(current.size < MAX_SAVED_LOOKS) {
            "You can save up to $MAX_SAVED_LOOKS looks. Delete one before saving another."
        }
        val id = UUID.randomUUID().toString()
        val createdAt = System.currentTimeMillis()
        val node = looksNode.node(id)
        node.put("name", name)
        node.putLong("createdAt", createdAt)
        val values = preferences.keys().associateWith { key ->
            preferences.get(key, "")
        }
        keys.forEach { key ->
            values[key]?.let { node.put(key, it) }
        }
        node.flush()
        looksNode.flush()
        return DesktopAppearanceLook(id, name, createdAt)
    }

    fun apply(id: String): Int {
        require(id.matches(Regex("[0-9a-fA-F-]{36}"))) { "The selected look identifier is invalid." }
        require(looksNode.nodeExists(id)) { "This saved look no longer exists." }
        val source = looksNode.node(id)
        var restored = 0
        keys.forEach { key ->
            val value = source.get(key, null)
            if (value != null) {
                preferences.put(key, value)
                restored++
            }
        }
        preferences.flush()
        return restored
    }

    fun delete(id: String): Boolean {
        if (!id.matches(Regex("[0-9a-fA-F-]{36}")) || !looksNode.nodeExists(id)) return false
        looksNode.node(id).removeNode()
        looksNode.flush()
        return true
    }

    companion object {
        const val MAX_SAVED_LOOKS = 20
    }
}
