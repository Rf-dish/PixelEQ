package com.pixeleq.app

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.color.DynamicColors
import com.google.android.material.slider.Slider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pixeleq.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var sliders: List<Slider>
    private lateinit var player: MiniPlayer
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> render() }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { sync() }

    // Perbarui status tiap detik selama layar terlihat
    private val ticker = object : Runnable {
        override fun run() {
            showStatus()
            ui.status.postDelayed(this, 1000)
        }
    }

    private fun showStatus() {
        val audio = getSystemService(AudioManager::class.java)
        val types = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        // 8 = A2DP, 26/27 = BLE; 3/4 = kabel, 22 = USB headset
        val bluetooth = types.any { it == 8 || it == 26 || it == 27 }
        val output = when {
            bluetooth -> "Bluetooth TWS"
            types.any { it == 3 || it == 4 || it == 22 } -> "Headset kabel"
            else -> "Speaker HP"
        }
        val viz = prefs.vizStatus
        val playing = audio.isMusicActive
        val profile = if (bluetooth) "profil aman Bluetooth" else "profil normal"
        val state = when {
            !prefs.enabled -> "EQ nonaktif"
            viz.startsWith("Gagal") || viz.startsWith("EQ global") -> viz
            prefs.preset == "Auto" && viz != "Mendengarkan" -> "Auto-EQ: $viz"
            !playing -> "Menunggu audio..."
            prefs.preset == "Auto" -> "Auto-EQ menyesuaikan suara"
            else -> "Preset diterapkan"
        }
        val mode = if (prefs.enabled) "${prefs.preset} · $profile" else "OFF"
        var text = "Output: $output\nEQ: $mode\n$state"
        if (prefs.enabled && prefs.preset == "Auto" && EqService.isSpatialOrReverb) {
            text += "\nSpatial / 8D detected · Gentle EQ"
        }
        player.playerName?.let { name ->
            val eq = when {
                !prefs.enabled -> "EQ off"
                prefs.preset != "Auto" -> "${prefs.preset} EQ active"
                viz == "Mendengarkan" -> "Auto-EQ active"
                else -> "Auto-EQ unavailable"
            }
            text += "\nPlayer: $name · $eq"
        }
        if (player.playerPackage == MediaListener.METROLIST) {
            if (EqService.metrolistSession) text += "\nMetrolist audio effect session: open"
            if (prefs.enabled) text += "\n\nTip: turn off the built-in EQ in Metrolist to avoid double processing."
        }
        if (ui.status.text.toString() != text) ui.status.text = text
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivitiesIfAvailable(application)
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        prefs = Prefs(this)

        val accentTheme = AccentTheme(ui.root, ui.mini.root)
        player = MiniPlayer(this, ui.mini, accentTheme::update)
        showWhatsNew()
        sliders = Prefs.LABELS.mapIndexed { i, label ->
            ui.bands.addView(TextView(this).apply { text = label })
            Slider(this).also { s ->
                s.valueFrom = -12f
                s.valueTo = 12f
                s.stepSize = 0f // halus saat Auto
                s.contentDescription = label
                s.addOnChangeListener { _, value, fromUser ->
                    if (!fromUser) return@addOnChangeListener
                    prefs.setBand(i, value)
                    prefs.preset = "Custom"
                    sync()
                }
                ui.bands.addView(s)
            }
        }
        ui.bass.addOnChangeListener { _, value, fromUser ->
            if (fromUser) { prefs.bass = value; sync() }
        }
        ui.master.setOnCheckedChangeListener { _, on ->
            if (on == prefs.enabled) return@setOnCheckedChangeListener
            prefs.enabled = on
            if (on) askPermissions()
            sync()
        }
        ui.autoStart.setOnCheckedChangeListener { _, on -> prefs.autoStart = on }
        listOf(ui.chipAuto, ui.chipMusic, ui.chipVocal, ui.chipBass, ui.chipFlat).forEach { chip ->
            chip.setOnClickListener {
                val name = chip.text.toString()
                Prefs.PRESETS[name]?.forEachIndexed { i, v -> prefs.setBand(i, v) }
                prefs.preset = name
                if (name == "Auto") askPermissions()
                sync()
                render()
            }
        }
    }

    private fun askPermissions() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        permissions.launch(list.toTypedArray())
    }

    private fun sync() {
        val intent = Intent(this, EqService::class.java)
        if (prefs.enabled) ContextCompat.startForegroundService(this, intent)
        else stopService(intent)
    }

    private fun render() {
        ui.master.isChecked = prefs.enabled
        ui.autoStart.isChecked = prefs.autoStart
        if (prefs.preset != "Auto" || !prefs.enabled) sliders.forEachIndexed { i, s -> s.value = prefs.band(i) }
        ui.bass.value = prefs.bass
        val chips = mapOf("Auto" to ui.chipAuto, "Music" to ui.chipMusic, "Vocal" to ui.chipVocal,
            "Bass" to ui.chipBass, "Flat" to ui.chipFlat)
        chips[prefs.preset]?.let { ui.chips.check(it.id) } ?: ui.chips.clearCheck()
        showStatus()
    }

    override fun onStart() {
        super.onStart()
        prefs.sp.registerOnSharedPreferenceChangeListener(listener)
        render()
        sync()
        EqService.onAuto = { g -> sliders.forEachIndexed { i, s -> s.value = g[i].coerceIn(-12f, 12f) } }
        EqService.onSpatial = { showStatus() }
        player.start()
        ui.status.post(ticker)
    }

    private fun showWhatsNew() {
        val key = "${BuildConfig.VERSION_CODE}_${Changelog.ITEMS.hashCode()}"
        if (prefs.seenWhatsNew == key) return
        MaterialAlertDialogBuilder(this)
            .setTitle("What's New in PixelEQ v${BuildConfig.VERSION_NAME}")
            .setMessage(Changelog.ITEMS.joinToString("\n") { "• $it" })
            .setCancelable(false)
            .setPositiveButton("Got it") { _, _ -> prefs.seenWhatsNew = key }
            .show()
    }

    override fun onStop() {
        EqService.onAuto = null
        EqService.onSpatial = null
        player.stop()
        ui.status.removeCallbacks(ticker)
        prefs.sp.unregisterOnSharedPreferenceChangeListener(listener)
        super.onStop()
    }
}