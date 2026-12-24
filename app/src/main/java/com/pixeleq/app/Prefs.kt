package com.pixeleq.app

import android.content.Context

class Prefs(context: Context) {
    val sp = context.getSharedPreferences("pixeleq", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = sp.getBoolean("eq_enabled", false)
        set(v) = sp.edit().putBoolean("eq_enabled", v).apply()
    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", false)
        set(v) = sp.edit().putBoolean("auto_start", v).apply()
    var preset: String
        get() = sp.getString("active_preset", "Flat")!!
        set(v) = sp.edit().putString("active_preset", v).apply()
    var bass: Float
        get() = sp.getFloat("bass_boost", 0f)
        set(v) = sp.edit().putFloat("bass_boost", v).apply()
    var vizStatus: String
        get() = sp.getString("viz_status", "Nonaktif")!!
        set(v) = sp.edit().putString("viz_status", v).apply()
    var seenWhatsNew: String
        get() = sp.getString("seen_whats_new", "")!!
        set(v) = sp.edit().putString("seen_whats_new", v).apply()
    fun band(i: Int) = sp.getFloat("band_$i", 0f)
    fun setBand(i: Int, v: Float) = sp.edit().putFloat("band_$i", v).apply()

    companion object {
        val LABELS = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "16 kHz")
        val PRESETS = mapOf(
            "Music" to floatArrayOf(3f, 1f, 0f, 2f, 3f),
            "Vocal" to floatArrayOf(-2f, 0f, 3f, 4f, 1f),
            "Bass" to floatArrayOf(6f, 4f, 0f, 0f, 1f),
            "Flat" to floatArrayOf(0f, 0f, 0f, 0f, 0f)
        )
    }
}