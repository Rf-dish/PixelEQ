package com.pixeleq.app

import android.content.Context
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate

class Prefs(context: Context) {
    val sp = context.getSharedPreferences("pixeleq", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = sp.getBoolean("eq_enabled", false)
        set(v) = sp.edit().putBoolean("eq_enabled", v).apply()
    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", false)
        set(v) = sp.edit().putBoolean("auto_start", v).apply()
    var monoCue: Boolean
        get() = sp.getBoolean("mono_cue", true)
        set(v) = sp.edit().putBoolean("mono_cue", v).apply()
    var lyricsVisible: Boolean
        get() = sp.getBoolean("lyrics_visible", true)
        set(v) = sp.edit().putBoolean("lyrics_visible", v).apply()
    /** Positif = lirik dimajukan. */
    var lyricsOffset: Int
        get() = sp.getInt("lyrics_offset_ms", 0).coerceIn(-2000, 2000)
        set(v) = sp.edit().putInt("lyrics_offset_ms", v).apply()
    /** Urutan prioritas beserta status aktif; penyedia baru otomatis ditambahkan di akhir. */
    var lyricsProviders: List<Pair<LyricsProvider, Boolean>>
        get() {
            val saved = sp.getString("lyrics_providers", "").orEmpty().split(',').mapNotNull { entry ->
                val provider = LyricsProvider.values().find { it.name == entry.substringBefore(':') }
                provider?.let { it to !entry.endsWith(":0") }
            }
            val known = saved.map { it.first }
            return saved + LyricsProvider.values().filter { it !in known }.map { it to true }
        }
        set(v) = sp.edit().putString("lyrics_providers",
            v.joinToString(",") { "${it.first.name}:${if (it.second) 1 else 0}" }).apply()
    var kineticEffects: Boolean
        get() = sp.getBoolean("kinetic_effects", true)
        set(v) = sp.edit().putBoolean("kinetic_effects", v).apply()
    var pauseMascotJumpOnLyrics: Boolean
        get() = sp.getBoolean("pause_jump_on_lyrics", true)
        set(v) = sp.edit().putBoolean("pause_jump_on_lyrics", v).apply()
    var autumnMood: Boolean
        get() = sp.getBoolean("autumn_mood", true)
        set(v) = sp.edit().putBoolean("autumn_mood", v).apply()
    var lyricsEpoch: Int
        get() = sp.getInt("lyrics_epoch", 0)
        set(v) = sp.edit().putInt("lyrics_epoch", v).apply()
    /** Selama belum dipilih manual: API < 29 gelap, API 29+ ikut sistem. */
    var themeMode: String
        get() = sp.getString("theme_mode", null)
            ?: if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) THEME_DARK else THEME_SYSTEM
        set(v) = sp.edit().putString("theme_mode", v).apply()
    val nightMode: Int
        get() = when (themeMode) {
            THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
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
    var introCompleted: Boolean
        get() = sp.getBoolean("intro_completed", false)
        set(v) = sp.edit().putBoolean("intro_completed", v).apply()

    /**
     * True bila intro masih harus diputar. Panggil sebelum ada yang menulis prefs:
     * prefs yang sudah berisi berarti update dari versi lama, bukan pasang baru.
     */
    fun needsIntro(): Boolean {
        if (!sp.contains("intro_completed")) introCompleted = sp.all.isNotEmpty()
        return !introCompleted
    }
    fun band(i: Int) = sp.getFloat("band_$i", 0f)
    fun setBand(i: Int, v: Float) = sp.edit().putFloat("band_$i", v).apply()

    companion object {
        const val THEME_SYSTEM = "SYSTEM"
        const val THEME_DARK = "DARK"
        const val THEME_LIGHT = "LIGHT"
        val LABELS = listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "16 kHz")
        val PRESETS = mapOf(
            "Music" to floatArrayOf(3f, 1f, 0f, 2f, 3f),
            "Vocal" to floatArrayOf(-2f, 0f, 3f, 4f, 1f),
            "Bass" to floatArrayOf(6f, 4f, 0f, 0f, 1f),
            "Flat" to floatArrayOf(0f, 0f, 0f, 0f, 0f)
        )
    }
}