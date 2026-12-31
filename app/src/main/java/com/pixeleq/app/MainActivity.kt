package com.pixeleq.app

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.color.DynamicColors
import com.google.android.material.slider.LabelFormatter
import com.google.android.material.slider.Slider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.pixeleq.app.databinding.ActivityMainBinding

private const val ZERO_ZONE = 0.25f // dB di sekitar nol yang dianggap titik tengah
private const val SYNC_MS = 60L

class MainActivity : AppCompatActivity() {
    private lateinit var ui: ActivityMainBinding
    private lateinit var prefs: Prefs
    private lateinit var sliders: List<Slider>
    private lateinit var player: MiniPlayer
    private lateinit var lyrics: LyricsController
    private lateinit var accentTheme: AccentTheme
    private val mood = MoodMeter()
    private var moodAt = 0L
    private var introPending = false
    private var intro: MascotStage? = null
    private var egg = false
    private var droids: DroidRailView? = null
    private lateinit var stunts: StuntDirector
    private var bubble: SpeechBubble? = null
    private var hintShown = false // sekali per kali layar dibuka
    private val hint = Runnable { showRestrictedHint() }
    private lateinit var bluetooth: BluetoothAudioWatcher
    // perangkat yang menunggu giliran ditampilkan (intro / balon lain / dialog)
    private var pendingDevice: String? = null
    private var pendingSince = 0L
    private var started = false // antara onStart dan onStop
    private var autumnActive = false
    private var autumnLeaf: AutumnLeafOverlay? = null
    private val deviceNotice = Runnable { showDeviceNotice() }
    private lateinit var glide: SliderGlide
    private var syncedAt = 0L
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // selagi digeser, nilai band datang dari jari sendiri: render penuh tiap gerakan bikin patah
        if (!glide.dragging || key?.startsWith("band_") != true) render()
    }
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { sync() }

    // Perbarui status tiap detik selama layar terlihat
    private val ticker = object : Runnable {
        override fun run() {
            showStatus()
            // FFT bisa berhenti (pause / ganti preset / EQ mati), jadi netralkan di sini juga
            val audio = getSystemService(AudioManager::class.java)
            // easter egg: visualizer tetap hidup di semua preset
            if (!prefs.enabled || (prefs.preset != "Auto" && !egg) || !audio.isMusicActive) {
                calmVisuals()
            }
            ui.status.postDelayed(this, 1000)
        }
    }

    private fun calmVisuals() {
        mood.reset()
        accentTheme.setMood(0f, 0f)
        ui.visualizer.rest()
    }

    private fun showStatus() {
        val audio = getSystemService(AudioManager::class.java)
        val types = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        // 8 = A2DP, 26/27 = BLE; 3/4 = kabel, 22 = USB headset
        val bluetooth = types.any { it == 8 || it == 26 || it == 27 }
        val output = when {
            bluetooth -> "Bluetooth TWS"
            types.any { it == 3 || it == 4 || it == 22 } -> "Wired headset"
            else -> "Phone speaker"
        }
        val viz = prefs.vizStatus
        val playing = audio.isMusicActive
        val profile = if (bluetooth) "Bluetooth safe profile" else "normal profile"
        val state = when {
            !prefs.enabled -> "EQ inactive"
            viz.startsWith("Failed") || viz.startsWith("Global EQ") -> viz
            prefs.preset == "Auto" && viz != "Listening" -> "Auto-EQ: $viz"
            !playing -> "Waiting for audio..."
            prefs.preset == "Auto" -> "Auto-EQ adjusting sound"
            else -> "Preset applied"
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
                viz == "Listening" -> "Auto-EQ active"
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
        // harus sebelum super.onCreate; hanya membaca, tidak menulis prefs
        AppCompatDelegate.setDefaultNightMode(Prefs(this).nightMode)
        super.onCreate(savedInstanceState)
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        prefs = Prefs(this)
        egg = ui.brand.egg
        // needsIntro() tetap dipanggil; intro "L" ditunda ke hari lain saat easter egg
        val firstRun = prefs.needsIntro()
        introPending = if (egg) savedInstanceState == null else firstRun
        if (introPending) {
            if (egg) ui.brand.showMascot = false else ui.brand.prepareIntro()
        }
        ui.settings.setOnClickListener {
            if (supportFragmentManager.findFragmentByTag("settings") == null) {
                SettingsSheet().show(supportFragmentManager, "settings")
            }
        }
        lyrics = LyricsController(this, ui.lyrics, onAutumnMood = ::handleAutumnMood) { player.controller }
        ui.headerLyrics.bind(ui.lyrics, ui.brand, ui.lyricsToggle)
        ui.appbar.addOnOffsetChangedListener { bar, offset ->
            ui.lyrics.headerProgress =
                (-offset.toFloat() / bar.totalScrollRange.coerceAtLeast(1)).coerceIn(0f, 1f)
            ui.headerLyrics.invalidate()
        }
        showLyricsIcon()
        ui.lyricsToggle.setOnClickListener {
            prefs.lyricsVisible = !prefs.lyricsVisible
            showLyricsIcon()
            if (prefs.lyricsVisible) startLyrics() else lyrics.stop()
        }
        stunts = StuntDirector(this, ui.brand, ui.visualizer)
        // hidup selama activity, agar sambungan saat layar tertutup sebentar tetap tertangkap
        bluetooth = BluetoothAudioWatcher(
            this,
            onConnected = { name ->
                pendingDevice = name
                pendingSince = SystemClock.elapsedRealtime()
                scheduleDeviceNotice(300L)
            },
            onDisconnected = { name -> if (pendingDevice == name) pendingDevice = null }
        )
        bluetooth.start()

        accentTheme = AccentTheme(ui.root, ui.mini.root, if (egg) EasterEgg.GREEN else null)
        player = MiniPlayer(this, ui.mini, accentTheme::update)
        // saat pasang baru, dialog menunggu intro selesai
        if (!introPending) showWhatsNew()
        sliders = Prefs.LABELS.mapIndexed { i, label ->
            // urutan label lalu slider dipakai DroidRailView
            val readout = BandLabel(this, label)
            ui.bands.addView(readout)
            Slider(this).also { s ->
                s.valueFrom = -12f
                s.valueTo = 12f
                s.stepSize = 0f // halus saat Auto
                s.contentDescription = label
                s.labelBehavior = LabelFormatter.LABEL_GONE // angkanya sudah tampil di atas slider
                s.setLabelFormatter { formatDb(it) } // tetap dibacakan TalkBack
                var side = 0 // posisi terhadap 0 dB: -1, 0, 1
                s.addOnChangeListener { _, value, fromUser ->
                    readout.setDb(value) // juga saat digerakkan preset, Auto, atau robot
                    val now = if (value > ZERO_ZONE) 1 else if (value < -ZERO_ZONE) -1 else 0
                    // bergetar saat masuk atau melompati titik tengah
                    if (fromUser && now != side && (now == 0 || now == -side)) {
                        s.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    side = now
                    if (!fromUser) return@addOnChangeListener
                    droids?.drop()
                    prefs.setBand(i, value)
                    if (prefs.preset != "Custom") prefs.preset = "Custom"
                    // service cukup diberi tahu berkala selagi digeser
                    if (!glide.dragging || SystemClock.elapsedRealtime() - syncedAt >= SYNC_MS) sync()
                }
                s.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: Slider) = glide.hold(i)
                    override fun onStopTrackingTouch(slider: Slider) {
                        glide.release(i)
                        sync() // nilai terakhir pasti terkirim
                    }
                })
                ui.bands.addView(s)
            }
        }
        glide = SliderGlide(sliders)
        ui.bass.addOnChangeListener { _, value, fromUser ->
            if (fromUser) { prefs.bass = value; sync() }
        }
        ui.master.setOnCheckedChangeListener { _, on ->
            if (on == prefs.enabled) return@setOnCheckedChangeListener
            prefs.enabled = on
            if (on) askPermissions() else droids?.drop()
            sync()
            if (on) restoreDroids()
        }
        ui.autoStart.setOnCheckedChangeListener { _, on -> prefs.autoStart = on }
        ui.monoCue.setOnCheckedChangeListener { _, on -> prefs.monoCue = on }
        listOf(ui.chipAuto, ui.chipMusic, ui.chipVocal, ui.chipBass, ui.chipFlat).forEach { chip ->
            chip.setOnClickListener {
                val name = chip.text.toString()
                // sebelum prefs ditulis, agar render() tidak melompatkan slider
                Prefs.PRESETS[name]?.let { target ->
                    // keluar dari Auto: robot harus ada untuk menggeser slider
                    if (droids == null && egg && prefs.preset == "Auto") showDroids()
                    droids?.push(target)
                    if (droids?.driving == true) glide.stop()
                }
                Prefs.PRESETS[name]?.forEachIndexed { i, v -> prefs.setBand(i, v) }
                prefs.preset = name
                if (name == "Auto") askPermissions()
                sync()
                render()
                if (name == "Auto" && egg) showDroids()
            }
        }
        accentTheme.applyLock()
    }

    private fun handleAutumnMood(active: Boolean) {
        if (egg || !prefs.autumnMood) {
            if (autumnActive) {
                autumnActive = false
                autumnLeaf?.cancel()
                autumnLeaf = null
                accentTheme.setOverride(null)
            }
            return
        }
        if (active == autumnActive) return
        autumnActive = active
        if (!active) {
            autumnLeaf?.cancel()
            autumnLeaf = null
            accentTheme.setOverride(null)
            return
        }
        // Tampilkan 1 helai daun besar menyapu layar; tema berubah tepat saat layar tertutup
        val leafColor = Color.rgb(217, 119, 54) // #D97736 oranye amber hangat
        val container = findViewById<ViewGroup>(android.R.id.content)
        autumnLeaf?.cancel()
        val overlay = AutumnLeafOverlay(
            this,
            onMidpoint = {
                if (autumnActive) accentTheme.setOverride(leafColor, instant = true)
            },
            onDone = {
                (autumnLeaf?.parent as? ViewGroup)?.removeView(autumnLeaf)
                autumnLeaf = null
            }
        )
        autumnLeaf = overlay
        overlay.keepClear(ui.lyricsToggle, ui.settings)
        container.addView(overlay)
        overlay.post { if (autumnLeaf === overlay) overlay.start(3000L) }
    }

    private fun showLyricsIcon() {
        val on = prefs.lyricsVisible
        ui.lyricsToggle.setImageResource(if (on) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
        ui.lyricsToggle.contentDescription = getString(if (on) R.string.lyrics_hide else R.string.lyrics_show)
    }

    /** Ditahan selama intro, agar posisi sasaran animasinya tidak bergeser. */
    private fun startLyrics() {
        if (started && !introPending && prefs.lyricsVisible) lyrics.start()
    }

    private fun showDroids() {
        if (!ui.brand.motionEnabled) return
        droids?.let { return it.appear() }
        val view = DroidRailView(this, sliders, ui.root, ui.bands, ui.chips, ui.appbar) {
            droids = null
            render()
        }
        droids = view
        findViewById<ViewGroup>(android.R.id.content).addView(view)
    }

    /** Selama easter egg aktif dan preset masih Auto, robot mini tampil di tempatnya. */
    private fun restoreDroids() {
        if (!egg) return
        // setelah layout, agar posisi label sudah benar
        ui.root.post {
            if (!started || introPending || prefs.preset != "Auto") return@post
            val current = droids
            if (current == null || current.leaving) showDroids()
        }
    }

    private fun askPermissions() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) list += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
        permissions.launch(list.toTypedArray())
    }

    private fun sync() {
        syncedAt = SystemClock.elapsedRealtime()
        val intent = Intent(this, EqService::class.java)
        if (prefs.enabled) ContextCompat.startForegroundService(this, intent)
        else stopService(intent)
    }

    private fun render() {
        ui.master.isChecked = prefs.enabled
        ui.autoStart.isChecked = prefs.autoStart
        ui.monoCue.isChecked = prefs.monoCue
        if ((prefs.preset != "Auto" || !prefs.enabled) && droids?.driving != true) {
            val animate = ui.brand.motionEnabled
            for (i in sliders.indices) glide.to(i, prefs.band(i), animate)
        }
        ui.bass.value = prefs.bass
        val chips = mapOf("Auto" to ui.chipAuto, "Music" to ui.chipMusic, "Vocal" to ui.chipVocal,
            "Bass" to ui.chipBass, "Flat" to ui.chipFlat)
        chips[prefs.preset]?.let { ui.chips.check(it.id) } ?: ui.chips.clearCheck()
        showStatus()
    }

    override fun onStart() {
        super.onStart()
        started = true
        hintShown = false
        prefs.sp.registerOnSharedPreferenceChangeListener(listener)
        render()
        sync()
        val audio = getSystemService(AudioManager::class.java)
        EqService.onAuto = { g ->
            if (droids?.driving != true) {
                val animate = ui.brand.motionEnabled
                for (i in sliders.indices) glide.to(i, g[i], animate)
            }
        }
        EqService.onFft = { fft, rate ->
            if (audio.isMusicActive) {
                ui.visualizer.submit(fft, rate)
                // warna tema cukup 4x per detik; hanya bar yang butuh laju penuh
                val now = SystemClock.elapsedRealtime()
                if (now - moodAt >= 240L) {
                    moodAt = now
                    mood.update(fft, rate, now)
                    accentTheme.setMood(mood.warmth, mood.breath)
                }
            } else calmVisuals()
        }
        EqService.onSpatial = { showStatus() }
        EqService.setUiVisible(true)
        player.start()
        startLyrics()
        if (autumnActive && autumnLeaf != null) autumnLeaf?.resume()
        ui.status.post(ticker)
        // setiap kali app dibuka lagi dan izin mini player belum aktif
        if (introPending) startIntro() else scheduleHint(900L)
        if (pendingDevice != null) scheduleDeviceNotice(600L)
    }

    private fun startIntro() {
        ui.appbar.setExpanded(true, false)
        if (egg) return startDroidIntro()
        ui.brand.prepareIntro()
        val view = IntroView(
            this, ui.brand, ui.visualizer, ui.mini.root, ui.autoStart, ui.monoCue, ui.master,
            onEnableEq = {
                prefs.enabled = true // listener prefs memanggil render(): toggle jadi ON
                sync()
            },
            onSelectAuto = {
                prefs.preset = "Auto"
                sync()
            },
            onDone = {
                intro = null
                introPending = false
                prefs.introCompleted = true
                startLyrics()
                ui.brand.finishIntro()
                stunts.start()
                showWhatsNew()
                // diminta setelah intro agar dialog sistem tidak memotong animasi
                val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    needed += Manifest.permission.BLUETOOTH_CONNECT
                }
                if (needed.any {
                        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                    }) askPermissions()
                scheduleHint(1200L)
                if (pendingDevice != null) scheduleDeviceNotice(2000L)
            })
        intro = view
        findViewById<ViewGroup>(android.R.id.content).addView(view)
        // mulai setelah overlay dan layar selesai diukur
        view.post { if (intro === view) view.start() }
    }

    private fun startDroidIntro() {
        ui.brand.showMascot = false
        val view = DroidIntroView(this, ui.brand, ui.visualizer) {
            intro = null
            introPending = false
            ui.brand.showMascot = true
            startLyrics()
            stunts.start()
            restoreDroids()
            showWhatsNew()
            scheduleHint(1200L)
            if (pendingDevice != null) scheduleDeviceNotice(2000L)
        }
        intro = view
        findViewById<ViewGroup>(android.R.id.content).addView(view)
        view.post { if (intro === view) view.start() }
    }

    // ---------------- Balon petunjuk "Restricted settings" ----------------

    private fun scheduleHint(delay: Long) {
        ui.brand.removeCallbacks(hint)
        ui.brand.postDelayed(hint, delay)
    }

    // "Restricted settings" baru ada sejak Android 13
    private fun needsRestrictedHint() = Build.VERSION.SDK_INT >= 33 &&
        packageName !in NotificationManagerCompat.getEnabledListenerPackages(this)

    private fun showRestrictedHint() {
        if (introPending || hintShown || bubble != null || !needsRestrictedHint()) return
        // masih tertutup dialog (What's New / izin): coba lagi nanti
        if (!hasWindowFocus()) return scheduleHint(600L)
        if (ui.brand.collapse > 0.01f) return // maskot sedang tidak di tempatnya

        val xiaomi = listOf(Build.MANUFACTURER, Build.BRAND).any {
            it.lowercase() in setOf("xiaomi", "redmi", "poco")
        }
        val text = getString(
            if (xiaomi) R.string.restricted_hint_xiaomi else R.string.restricted_hint_other,
            Build.MODEL
        )
        stunts.stop() // maskot diam di judul selama berbicara
        val view = SpeechBubble(this, ui.brand, text, onTap = ::openAppInfo, onClosed = {
            bubble = null
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                stunts.start()
                if (pendingDevice != null) scheduleDeviceNotice(400L)
            }
        })
        bubble = view
        hintShown = true
        findViewById<ViewGroup>(android.R.id.content).addView(view)
    }

    // ---------------- Balon notifikasi audio Bluetooth ----------------

    private fun scheduleDeviceNotice(delay: Long) {
        ui.brand.removeCallbacks(deviceNotice)
        // saat layar tidak terlihat, onStart yang akan menjadwalkan
        if (started) {
            ui.brand.postDelayed(deviceNotice, delay)
        }
    }

    private fun showDeviceNotice() {
        val name = pendingDevice ?: return
        // kabar yang sudah basi tidak perlu ditampilkan
        if (SystemClock.elapsedRealtime() - pendingSince > 60_000L) {
            pendingDevice = null
            return
        }
        // intro dijadwalkan ulang oleh onDone; balon lain oleh onClosed-nya
        if (introPending || bubble != null) return
        // tertutup dialog, atau header menciut: coba lagi nanti
        if (!hasWindowFocus() || ui.brand.collapse > 0.01f) return scheduleDeviceNotice(600L)

        pendingDevice = null
        stunts.stop()
        val view = SpeechBubble(
            this, ui.brand, bluetooth.message(name),
            onTap = {},
            onClosed = {
                bubble = null
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    stunts.start()
                    // petunjuk izin yang tertunda oleh balon ini tetap ditampilkan
                    if (pendingDevice != null) scheduleDeviceNotice(400L) else scheduleHint(900L)
                }
            },
            visibleMs = NOTICE_MS,
            above = true
        )
        bubble = view
        findViewById<ViewGroup>(android.R.id.content).addView(view)
    }

    private fun openAppInfo() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        runCatching { startActivity(intent) }
    }

    /** Dibaca [AboutDialog]. */
    val activeAccent: Int?
        get() = if (::accentTheme.isInitialized) accentTheme.activeAccent else null
    val moodCard: Int?
        get() = if (::accentTheme.isInitialized) accentTheme.moodCard else null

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

    override fun onResume() {
        super.onResume()
        if (!introPending && bubble == null) stunts.start()
        restoreDroids()
    }

    override fun onPause() {
        stunts.stop()
        super.onPause()
    }

    override fun onStop() {
        started = false
        // intro yang terpotong diulang dari awal saat layar kembali
        intro?.cancel()
        intro = null
        autumnLeaf?.pause()
        glide.finish()
        droids?.dismiss()
        ui.brand.removeCallbacks(hint)
        ui.brand.removeCallbacks(deviceNotice)
        bubble?.close(animated = false)
        EqService.setUiVisible(false)
        EqService.onAuto = null
        EqService.onFft = null
        EqService.onSpatial = null
        lyrics.stop()
        player.stop()
        ui.status.removeCallbacks(ticker)
        mood.reset()
        accentTheme.clearMood()
        ui.visualizer.stop()
        prefs.sp.unregisterOnSharedPreferenceChangeListener(listener)
        super.onStop()
    }

    override fun onDestroy() {
        lyrics.release()
        bluetooth.stop()
        super.onDestroy()
    }
}