package com.pixeleq.app

import android.Manifest
import android.app.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.*
import android.database.ContentObserver
import android.media.*
import android.media.audiofx.AudioEffect
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.ServiceCompat
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.log10
import kotlin.math.sqrt

class EqService : Service() {
    companion object {
        var onAuto: ((FloatArray) -> Unit)? = null
        /** Dipanggil seketika saat isSpatialOrReverb berubah. */
        var onSpatial: (() -> Unit)? = null
        /** Indikator saja: sesi efek terbuka tidak berarti EQ internal Metrolist ON. */
        var metrolistSession = false
            private set
        /** Lagu aktif terindikasi punya efek ruang (dari metadata atau FFT). */
        var isSpatialOrReverb = false
            private set

        // Heuristik ekor/reverb; cek log "tail" untuk tuning
        private const val TAIL_FRAMES = 10         // sekitar 2,5 detik pada 4 Hz
        private const val TAIL_MAX_DROP = 2.2f     // rata-rata penurunan per frame (dB)
        private const val TAIL_MIN_SWING = 3f      // harus tetap ada ayunan (dB)
        private const val HOLD_MS = 7000L          // tahan Gentle EQ setelah reverb hilang

        private const val NO_SIGNAL = "Tidak menerima sampel audio"
        private val BAND_EDGES = floatArrayOf(150f, 400f, 1500f, 5000f, 16000f) // Hz, batas atas
        // Kemiringan spektrum musik "rata-rata" (dB per bin). Angka heuristik, silakan di-tuning
        private val REFERENCE = floatArrayOf(14f, 7f, 0f, -8f, -16f)
        private val BASE_CURVE = floatArrayOf(0.5f, 0.5f, 0f, 0.5f, 1f)
    }
    private lateinit var prefs: Prefs
    private var engine: EqEngine? = null
    private val handler = Handler(Looper.getMainLooper())
    private var bluetooth = false
    private var mono = false
    private val level = FloatArray(5) // rata-rata bergerak energi tiap band (dB)
    private var hasLevel = false
    private var lastSignal = 0L
    private var retries = 0
    private var starved = false
    private var trackKey = ""
    private var metaSpatial = false
    private var fftSpatial = false
    private var wetStreak = 0
    private var quickFrames = 0 // sesaat setelah state berubah, slider bergerak lebih cepat
    private val tail = ArrayDeque<Float>()
    private var gentleMix = 0f // 0 = normal, 1 = gentle; dinaikkan bertahap
    private var viz: Visualizer? = null
    private val auto = FloatArray(5)

    // Ganti lagu/pemutar: ditunda sebentar agar tidak diterapkan berkali-kali
    private val reapplyTask = Runnable { reapplyEq() }
    private fun scheduleReapply() {
        handler.removeCallbacks(reapplyTask)
        handler.postDelayed(reapplyTask, 300)
    }

    private val restartVisualizer = Runnable { if (prefs.enabled) updateVisualizer() }
    private val releaseHold = Runnable {
        fftSpatial = false
        updateSpatial()
    }
    // Metadata dicek tiap detik agar status cepat mengikuti pergantian lagu
    private val trackPoll = object : Runnable {
        override fun run() {
            if (prefs.enabled && prefs.preset == "Auto") checkTrack()
            handler.postDelayed(this, 1000)
        }
    }
    private val watchdog = object : Runnable {
        override fun run() {
            checkCapture()
            handler.postDelayed(this, 2000)
        }
    }
    private val sessionReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME) == MediaListener.METROLIST) {
                metrolistSession = i.action == AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION
            }
            scheduleReapply()
        }
    }
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            retries = 0 // pemutar berubah: beri kesempatan re-init dari awal
            scheduleReapply()
        }
    }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>?) = refreshOutput()
        override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>?) = refreshOutput()
    }
    private val monoObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = refreshOutput()
    }
    private val audio by lazy { getSystemService(AudioManager::class.java) }

    private fun refreshOutput() {
        // 8 = A2DP, 26/27 = BLE headset/speaker
        bluetooth = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in listOf(8, 26, 27) }
        // Kabel dan speaker HP memakai profil normal
        mono = runCatching { Settings.System.getInt(contentResolver, "master_mono", 0) == 1 }.getOrDefault(false)
        scheduleReapply()
    }

    private fun reapplyEq() {
        if (!prefs.enabled) return
        try {
            if (runCatching { engine?.reapply() }.getOrNull() != true) {
                engine?.runCatching { release() }
                engine = null
                engine = if (Build.VERSION.SDK_INT >= 28) DpEngine() else LegacyEngine()
            }
            applyGains()
        } catch (e: Exception) {
            prefs.vizStatus = "Gagal memasang EQ: ${e.message}"
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("eq", "Equalizer", NotificationManager.IMPORTANCE_LOW)
        )
        ContextCompat.registerReceiver(this, sessionReceiver, IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }, ContextCompat.RECEIVER_EXPORTED)
        audio.registerAudioPlaybackCallback(playbackCallback, handler)
        audio.registerAudioDeviceCallback(deviceCallback, handler)
        runCatching { contentResolver.registerContentObserver(Settings.System.getUriFor("master_mono"), false, monoObserver) }
        refreshOutput()
        lastSignal = SystemClock.elapsedRealtime()
        handler.postDelayed(watchdog, 2000)
        handler.post(trackPoll)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForeground wajib dipanggil lebih dulu
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, EqService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, "eq")
            .setSmallIcon(R.drawable.ic_eq)
            .setContentTitle("PixelEQ aktif")
            .setContentText("Mode: ${prefs.preset}")
            .setContentIntent(open)
            .addAction(0, "Matikan", stop)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

        if (intent?.action == "STOP") prefs.enabled = false
        if (!prefs.enabled) {
            stopSelf()
            return START_NOT_STICKY
        }
        updateVisualizer()
        reapplyEq()
        return START_STICKY
    }

    private fun applyGains() {
        val isAuto = prefs.preset == "Auto"
        val gains = FloatArray(5) { if (isAuto) auto[it] else prefs.band(it) }
        var bass = prefs.bass
        if (bluetooth) bass = minOf(bass, if (mono) 4f else 5f)
        if (isAuto) bass += (minOf(bass, 2f) - bass) * gentleMix
        if (bluetooth && isAuto) {
            // batas aman berlaku untuk total band + bass
            bass = minOf(bass, 2f)
            for (i in 0..4) {
                val extra = if (i == 0) bass else if (i == 1) bass * 0.4f else 0f
                gains[i] = gains[i].coerceIn(-3.5f, 3.5f - extra)
            }
        }
        if (mono) for (i in 0..4) if (gains[i] > 0) gains[i] *= 0.8f
        if (isAuto) onAuto?.invoke(gains) // UI dulu, jangan tergantung engine
        engine?.let { e ->
            runCatching { e.apply(gains, bass) }.onFailure {
                Log.w("PixelEQ", "Engine gagal, akan dipasang ulang", it)
                e.runCatching { release() }
                engine = null // dipasang ulang oleh watchdog
            }
        }
    }

    private fun updateVisualizer() {
        if (prefs.preset != "Auto") {
            releaseVisualizer()
            handler.removeCallbacks(restartVisualizer)
            starved = false
            hasLevel = false
            retries = 0
            resetTail()
            gentleMix = 0f
            prefs.vizStatus = "Nonaktif"
            return
        }
        if (viz != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            prefs.vizStatus = "Butuh izin mikrofon"
            return
        }
        try {
            viz = Visualizer(0).apply {
                enabled = false
                captureSize = Visualizer.getCaptureSizeRange()[1]
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, rate: Int) {}
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) {
                        if (fft != null) analyze(fft, rate / 1000f)
                    }
                }, minOf(Visualizer.getMaxCaptureRate(), 4000), false, true)
                enabled = true
            }
            lastSignal = SystemClock.elapsedRealtime()
            if (!starved) prefs.vizStatus = "Mendengarkan"
        } catch (e: Exception) {
            releaseVisualizer()
            prefs.vizStatus = "Tidak tersedia di perangkat ini"
        }
    }

    private fun analyze(fft: ByteArray, sampleRate: Float) {
        val power = FloatArray(5)
        val count = IntArray(5)
        var total = 0f
        var presence = 0f // energi 1-4 kHz untuk deteksi ekor
        for (k in 1 until fft.size / 2) {
            val hz = k * sampleRate / fft.size
            val band = BAND_EDGES.indexOfFirst { hz < it }
            if (band < 0) break
            val re = fft[2 * k].toFloat()
            val im = fft[2 * k + 1].toFloat()
            val p = re * re + im * im
            power[band] += p
            count[band]++
            total += sqrt(p)
            if (hz >= 1000f && hz < 4000f) presence += p
        }
        if (total < 50f) return // senyap; watchdog yang menangani bila berlanjut

        lastSignal = SystemClock.elapsedRealtime()
        retries = 0
        if (starved || prefs.vizStatus != "Mendengarkan") {
            starved = false
            prefs.vizStatus = "Mendengarkan"
        }

        // Rata-rata per bin (bukan jumlah), agar band lebar tidak selalu mendominasi
        for (i in 0..4) {
            val db = 10f * log10(power[i] / maxOf(count[i], 1) + 1f)
            level[i] = if (hasLevel) level[i] + (db - level[i]) * 0.25f else db
        }
        hasLevel = true
        trackTail(10f * log10(presence + 1f))

        // Target kontinu: band yang berlebih diturunkan, yang kurang dinaikkan
        val mean = level.average().toFloat()
        val refMean = REFERENCE.average().toFloat()
        val target = FloatArray(5) { i ->
            val excess = (level[i] - mean) - (REFERENCE[i] - refMean)
            (BASE_CURVE[i] - excess * 0.25f).coerceIn(-3f, 3.5f)
        }
        if (isSpatialOrReverb) {
            for (i in 0..4) target[i] *= 0.5f
            for (i in 0..1) target[i] = minOf(target[i], 1f) // bass tidak booming
        }
        gentleMix = (gentleMix + if (isSpatialOrReverb) 0.25f else -0.1f).coerceIn(0f, 1f)
        Log.d("PixelEQ", "level=${level.joinToString()} target=${target.joinToString()}")
        val speed = if (bluetooth) 0.12f else 0.25f
        val slow = isSpatialOrReverb && quickFrames == 0
        if (quickFrames > 0) quickFrames--
        glide(target, if (slow) speed * 0.4f else speed)
    }

    private fun trackTail(db: Float) {
        tail.addLast(db)
        if (tail.size > TAIL_FRAMES) tail.removeFirst()
        if (tail.size < TAIL_FRAMES) return

        var drop = 0f
        var drops = 0
        for (i in 1 until tail.size) {
            val d = tail[i - 1] - tail[i]
            if (d > 0f) { drop += d; drops++ }
        }
        val avgDrop = if (drops > 0) drop / drops else 0f
        var lo = tail[0]
        var hi = tail[0]
        for (v in tail) { lo = minOf(lo, v); hi = maxOf(hi, v) }
        val looksWet = drops >= 3 && avgDrop < TAIL_MAX_DROP && hi - lo >= TAIL_MIN_SWING

        // 2 frame berturut-turut untuk menyalakan maupun memperpanjang hold
        wetStreak = if (looksWet) wetStreak + 1 else 0
        if (wetStreak >= 2) {
            fftSpatial = true
            handler.removeCallbacks(releaseHold)
            handler.postDelayed(releaseHold, HOLD_MS)
            updateSpatial()
        }
        Log.d("PixelEQ", "tail drop=$avgDrop swing=${hi - lo} fft=$fftSpatial meta=$metaSpatial")
    }

    /** Butuh akses notifikasi; tanpa itu hanya deteksi FFT yang jalan. */
    private fun checkTrack() {
        val text = runCatching {
            val sessions = getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(this, MediaListener::class.java))
            MediaListener.trackText(MediaListener.pick(sessions)?.metadata)
        }.getOrDefault("")
        if (text == trackKey) return
        trackKey = text
        resetTail() // lagu baru dinilai dari nol
        metaSpatial = MediaListener.isSpatial(text)
        updateSpatial()
    }

    private fun resetTail() {
        handler.removeCallbacks(releaseHold)
        tail.clear()
        wetStreak = 0
        fftSpatial = false
        updateSpatial()
    }

    private fun updateSpatial() {
        val now = metaSpatial || fftSpatial
        if (now == isSpatialOrReverb) return
        isSpatialOrReverb = now
        quickFrames = 6 // sekitar 1,5 detik
        onSpatial?.invoke()
    }

    private fun glide(target: FloatArray, speed: Float) {
        for (i in 0..4) {
            var step = (target[i] - auto[i]) * speed
            if (bluetooth) step = step.coerceIn(-0.4f, 0.4f)
            auto[i] += step
        }
        runCatching { applyGains() }
    }

    /** Pulihkan engine yang mati dan Visualizer yang diam padahal ada audio. */
    private fun checkCapture() {
        if (!prefs.enabled) return
        if (engine == null) scheduleReapply()
        val now = SystemClock.elapsedRealtime()
        if (prefs.preset != "Auto" || !audio.isMusicActive ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            lastSignal = now
            return
        }
        if (now - lastSignal < 4000) return

        lastSignal = now
        retries++
        // 3 percobaan cepat, lalu sesekali saja (sekitar tiap 30 detik)
        if (retries <= 3 || retries % 6 == 0) {
            Log.w("PixelEQ", "Visualizer diam, re-init (percobaan $retries)")
            releaseVisualizer()
            handler.removeCallbacks(restartVisualizer)
            handler.postDelayed(restartVisualizer, 300)
        }
        if (retries > 3) {
            // Fallback: meluncur ke kurva netral, dan jujur di status
            starved = true
            hasLevel = false
            resetTail()
            prefs.vizStatus = NO_SIGNAL
            glide(BASE_CURVE, 0.5f)
        }
    }

    private fun releaseVisualizer() {
        viz?.runCatching { enabled = false; release() }
        viz = null
    }

    override fun onDestroy() {
        releaseVisualizer()
        metrolistSession = false
        isSpatialOrReverb = false
        onSpatial?.invoke()
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(sessionReceiver) }
        audio.unregisterAudioPlaybackCallback(playbackCallback)
        audio.unregisterAudioDeviceCallback(deviceCallback)
        contentResolver.unregisterContentObserver(monoObserver)
        engine?.runCatching { release() }
        engine = null
        if (prefs.vizStatus == "Mendengarkan" || prefs.vizStatus == NO_SIGNAL) prefs.vizStatus = "Nonaktif"
        super.onDestroy()
    }
}