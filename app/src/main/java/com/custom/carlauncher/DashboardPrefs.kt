package com.custom.carlauncher

import android.content.Context

class DashboardPrefs(context: Context) {

    private val sp = context.getSharedPreferences("liquid_glass_prefs", Context.MODE_PRIVATE)

    var panelOrder: List<String>
        get() {
            val raw = sp.getString("panel_order", "LEFT,CENTER,RIGHT") ?: "LEFT,CENTER,RIGHT"
            val parts = raw.split(",").filter { it in validPanels }.distinct()
            return if (parts.size == 3) parts else listOf("LEFT", "CENTER", "RIGHT")
        }
        set(value) {
            sp.edit().putString("panel_order", value.joinToString(",")).apply()
        }

    var centerMode: String
        get() = sp.getString("center_mode", MODE_MAP) ?: MODE_MAP
        set(value) = sp.edit().putString("center_mode", value).apply()

    var customUrl: String
        get() = sp.getString("custom_url", "https://neshan.org/maps") ?: "https://neshan.org/maps"
        set(value) = sp.edit().putString("custom_url", value).apply()

    var rightLayoutMode: Int
        get() = sp.getInt("right_layout_mode", 0)
        set(value) = sp.edit().putInt("right_layout_mode", value).apply()

    var layoutPreset: Int
        get() = sp.getInt("layout_preset", 0)
        set(value) = sp.edit().putInt("layout_preset", value).apply()

    var showLeftPanel: Boolean
        get() = sp.getBoolean("show_left_panel", true)
        set(value) = sp.edit().putBoolean("show_left_panel", value).apply()

    var showCenterPanel: Boolean
        get() = sp.getBoolean("show_center_panel", true)
        set(value) = sp.edit().putBoolean("show_center_panel", value).apply()

    var showRightPanel: Boolean
        get() = sp.getBoolean("show_right_panel", true)
        set(value) = sp.edit().putBoolean("show_right_panel", value).apply()

    var showWeatherWidget: Boolean
        get() = sp.getBoolean("show_weather_widget", true)
        set(value) = sp.edit().putBoolean("show_weather_widget", value).apply()

    var showStatsWidget: Boolean
        get() = sp.getBoolean("show_stats_widget", true)
        set(value) = sp.edit().putBoolean("show_stats_widget", value).apply()

    var showClockWidget: Boolean
        get() = sp.getBoolean("show_clock_widget", true)
        set(value) = sp.edit().putBoolean("show_clock_widget", value).apply()

    var useCelsius: Boolean
        get() = sp.getBoolean("use_celsius", true)
        set(value) = sp.edit().putBoolean("use_celsius", value).apply()

    var tempLeftF: Int
        get() = sp.getInt("temp_left_f", 72)
        set(value) = sp.edit().putInt("temp_left_f", value).apply()

    var tempRightF: Int
        get() = sp.getInt("temp_right_f", 70)
        set(value) = sp.edit().putInt("temp_right_f", value).apply()

    var driveMode: String
        get() = sp.getString("drive_mode", "COMFORT") ?: "COMFORT"
        set(value) = sp.edit().putString("drive_mode", value).apply()

    var lastWeatherTempC: Float
        get() = sp.getFloat("last_weather_c", Float.NaN)
        set(value) = sp.edit().putFloat("last_weather_c", value).apply()

    var lastWeatherDesc: String
        get() = sp.getString("last_weather_desc", "Tap to refresh") ?: "Tap to refresh"
        set(value) = sp.edit().putString("last_weather_desc", value).apply()

    fun resetAll() {
        sp.edit().clear().apply()
    }

    companion object {
        val validPanels = setOf("LEFT", "CENTER", "RIGHT")
        const val MODE_MAP = "MAP"
        const val MODE_YOUTUBE = "YOUTUBE"
        const val MODE_VIDEO = "VIDEO"
        const val MODE_GAUGE = "GAUGE"
        const val MODE_CUSTOM_URL = "CUSTOM_URL"
    }
}
