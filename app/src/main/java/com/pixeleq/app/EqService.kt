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

class EqService : Service() {
    companion object {
        var onAuto: ((FloatArray) -> Unit)? = null
        /** FFT mentah untuk tampilan saja (fft, rate dalam mHz). Jangan simpan buffernya. */
        var onFft: ((ByteArray, Int) -> Unit)? = null
        /** Dipanggil seketika saat isSpatialOrReverb berubah. */
        var onSpatial: (() -> Unit)? = null
        /** Indikator saja: sesi efek terbuka tidak berarti EQ internal Metrolist ON. */
        var metrolistSession = false
            private set
        /** Lagu aktif terindikasi punya efek ruang (dari metadata atau FFT). */
        var isSpatialOrReverb = false
            private set

        private var uiVisible = false
        private var onUiVisibility: (() -> Unit)? = null

        /** Panggil dari main thread. Aman dipanggil walau service belum jalan. */
        fun setUiVisible(visible: Boolean) {
            if (uiVisible == visible) return
            uiVisible = visible
            onUiVisibility?.invoke()
        }

        // Laju capture FFT dalam mHz, tetap dibatasi Visualizer.getMaxCaptureRate()
        private const val UI_CAPTURE_RATE = 20_000
        private const val BG_CAPTURE_RATE = 4_000
        // DSP C++ dikalibrasi untuk 4 frame per detik, berapa pun laju capture-nya
        private const val ANALYZE_INTERVAL_MS = 250L
        private const val ANALYZE_SLACK_MS = 25L // toleransi jitter callback

        private const val NO_SIGNAL = "Not receiving audio samples"

        // Suara keresek saat beralih ke mono
        private const val CUE_RATE = 44100
        private const val CUE_LEAD_MS = 120 // hening di depan agar TWS sempat bangun
        private const val CUE_MS = 200
        private const val CUE_FADE_IN_MS = 30
        private const val CUE_FADE_OUT_MS = 80
        private const val CUE_PEAK = 0.25f // 25% skala penuh, masih mengikuti volume media
        private const val CUE_COOLDOWN_MS = 3000L
    }
    private lateinit var prefs: Prefs
    private var engine: EqEngine? = null
    private val handler = Handler(Looper.getMainLooper())
    private var outputType = NativeDsp.SPEAKER
    private var mono = false
    private var lastSignal = 0L
    private var lastFrame = 0L // callback FFT terakhir, hening sekalipun
    private var retries = 0
    private var starved = false
    private var trackKey = ""
    private var viz: Visualizer? = null
    private var nextAnalysisAt = 0L
    private lateinit var dsp: NativeDsp
    private val input = FloatArray(5)

    private var cueTrack: AudioTrack? = null
    private var lastCueAt = -CUE_COOLDOWN_MS
    private var cueEndsAt = 0L
    private val cueSamples by lazy { buildCue() }
    private val releaseCueTask = Runnable { releaseCue() }

    // Ganti lagu/pemutar: ditunda sebentar agar tidak diterapkan berkali-kali
    private val reapplyTask = Runnable { reapplyEq() }
    private fun scheduleReapply() {
        handler.removeCallbacks(reapplyTask)
        handler.postDelayed(reapplyTask, 300)
    }

    private val restartVisualizer = Runnable { if (prefs.enabled) updateVisualizer() }
    // Metadata dicek tiap detik agar status cepat mengikuti pergantian lagu
    private val trackPoll = object : Runnable {
        override fun run() {
            if (prefs.enabled && prefs.preset == "Auto") {
                checkTrack()
                dsp.tick()
                syncSpatial()
            }
            handler.postDelayed(this, 1000)
        }
    }
    // Jika callback FFT berhenti (pause / capture mati), tetap meluncur ke flat
    private val idleGlide = object : Runnable {
        override fun run() {
            if (prefs.enabled && prefs.preset == "Auto" && (starved || !audio.isMusicActive) &&
                SystemClock.elapsedRealtime() - lastFrame > 750
            ) {
                dsp.glideNeutral(outputType)
                syncSpatial()
                runCatching { applyGains() }
            }
            handler.postDelayed(this, 250)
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
        override fun onChange(selfChange: Boolean) {
            val wasMono = mono
            refreshOutput()
            // hanya transisi false -> true; status awal saat service mulai tidak berbunyi
            if (!wasMono && mono) playMonoCue()
        }
    }
    private val audio by lazy { getSystemService(AudioManager::class.java) }

    private fun refreshOutput() {
        val types = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        outputType = when {
            // 8 = A2DP, 26/27 = BLE headset/speaker
            types.any { it in listOf(8, 26, 27) } -> NativeDsp.BLUETOOTH
            types.any {
                it in listOf(
                    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
                    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_DOCK
                )
            } -> NativeDsp.WIRED
            else -> NativeDsp.SPEAKER
        }
        Log.d("PixelEQ", "outputType=$outputType")
        mono = runCatching { Settings.System.getInt(contentResolver, "master_mono", 0) == 1 }.getOrDefault(false)
        scheduleReapply()
    }

    private fun playMonoCue() {
        if (!prefs.enabled || !prefs.monoCue || outputType != NativeDsp.BLUETOOTH) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastCueAt < CUE_COOLDOWN_MS) return
        lastCueAt = now
        handler.removeCallbacks(releaseCueTask)
        releaseCue()
        try {
            val data = cueSamples
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(CUE_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(data.size * 2)
                .build()
            cueTrack = track
            check(track.write(data, 0, data.size) == data.size) { "incomplete write" }
            cueEndsAt = now + 800 // Auto-EQ mengabaikan bunyi ini
            track.play()
            handler.postDelayed(releaseCueTask, 1500)
        } catch (e: Exception) {
            Log.w("PixelEQ", "Mono cue failed", e)
            releaseCue()
        }
    }

    private fun releaseCue() {
        cueTrack?.runCatching { release() }
        cueTrack = null
    }

    /** Pink noise yang dilunakkan, dengan butiran acak agar terasa "keresek" analog. */
    private fun buildCue(): ShortArray {
        val lead = CUE_RATE * CUE_LEAD_MS / 1000
        val length = CUE_RATE * CUE_MS / 1000
        val fadeIn = CUE_RATE * CUE_FADE_IN_MS / 1000
        val fadeOut = CUE_RATE * CUE_FADE_OUT_MS / 1000
        val random = java.util.Random()
        val noise = FloatArray(length)
        var b0 = 0f
        var b1 = 0f
        var b2 = 0f
        var low = 0f
        var dc = 0f
        var grain = 1f
        var grainTarget = 1f
        for (i in 0 until length) {
            val white = random.nextFloat() * 2f - 1f
            // filter pink noise (Paul Kellet, versi ringkas)
            b0 = 0.99765f * b0 + white * 0.0990460f
            b1 = 0.96300f * b1 + white * 0.2965164f
            b2 = 0.57000f * b2 + white * 1.0526913f
            val pink = b0 + b1 + b2 + white * 0.1848f
            low += (pink - low) * 0.5f // lembutkan frekuensi tinggi
            dc += (low - dc) * 0.02f   // buang gemuruh di bawah ~150 Hz
            if (i % 180 == 0) grainTarget = 0.45f + random.nextFloat() * 0.55f
            grain += (grainTarget - grain) * 0.05f
            noise[i] = (low - dc) * grain
        }
        var max = 0.0001f
        for (v in noise) max = maxOf(max, kotlin.math.abs(v))
        val out = ShortArray(lead + length)
        for (i in 0 until length) {
            val ramp = minOf(1f, i.toFloat() / fadeIn, (length - 1 - i).toFloat() / fadeOut)
            val env = 0.5f - 0.5f * kotlin.math.cos(ramp * Math.PI.toFloat())
            out[lead + i] = (noise[i] / max * env * CUE_PEAK * Short.MAX_VALUE).toInt().toShort()
        }
        return out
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
            prefs.vizStatus = "Failed to attach EQ: ${e.message}"
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        dsp = NativeDsp() // sebelum callback apa pun didaftarkan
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
        onUiVisibility = {
            // easter egg di luar Auto: capture hanya hidup selama layar terlihat
            if (EasterEgg.active && prefs.enabled && prefs.preset != "Auto") updateVisualizer()
            else updateCaptureRate()
        }
        handler.postDelayed(watchdog, 2000)
        handler.post(trackPoll)
        handler.post(idleGlide)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForeground wajib dipanggil lebih dulu
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, EqService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, "eq")
            .setSmallIcon(R.drawable.ic_eq)
            .setContentTitle("PixelEQ active")
            .setContentText("Mode: ${prefs.preset}")
            .setContentIntent(open)
            .addAction(0, "Turn off", stop)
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
        if (!isAuto) for (i in 0..4) input[i] = prefs.band(i)
        dsp.shape(input, prefs.bass, isAuto, outputType, mono)
        val r = dsp.result
        // UI dulu, jangan tergantung engine. Salinan agar UI tidak memegang buffer DSP
        if (isAuto) onAuto?.let { it(r.copyOf(5)) }
        engine?.let { e ->
            if (Build.VERSION.SDK_INT >= 28 && e is DpEngine) {
                e.bassHeadroom = if (outputType == NativeDsp.BLUETOOTH) DpEngine.BT_BASS_HEADROOM
                else DpEngine.DEFAULT_BASS_HEADROOM
            }
            runCatching { e.apply(r, r[5], r[6]) }.onFailure {
                Log.w("PixelEQ", "Engine failed, will re-attach", it)
                e.runCatching { release() }
                engine = null // dipasang ulang oleh watchdog
            }
        }
    }

    private fun updateVisualizer() {
        val auto = prefs.preset == "Auto"
        if (!auto) {
            handler.removeCallbacks(restartVisualizer)
            starved = false
            retries = 0
            dsp.resetAll()
            syncSpatial()
            prefs.vizStatus = "Inactive"
            // selain Auto, capture hanya untuk tampilan visualizer saat easter egg
            if (!(EasterEgg.active && uiVisible)) {
                releaseVisualizer()
                return
            }
        }
        if (viz != null) {
            if (auto && !starved) prefs.vizStatus = "Listening"
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            prefs.vizStatus = "Microphone permission required"
            return
        }
        try {
            viz = Visualizer(0).apply {
                enabled = false
                captureSize = Visualizer.getCaptureSizeRange()[1]
                listen(this)
                enabled = true
            }
            lastSignal = SystemClock.elapsedRealtime()
            if (auto && !starved) prefs.vizStatus = "Listening"
        } catch (e: Exception) {
            releaseVisualizer()
            prefs.vizStatus = "Not available on this device"
        }
    }

    /** Pasang listener FFT dengan laju sesuai visibilitas UI. Visualizer harus nonaktif. */
    private fun listen(v: Visualizer) {
        val wanted = if (uiVisible) UI_CAPTURE_RATE else BG_CAPTURE_RATE
        val status = v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
            override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, rate: Int) {}
            override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) {
                if (fft == null) return
                onFft?.invoke(fft, rate) // tiap frame untuk tampilan; rate = sampling rate (mHz)
                analyze(fft, rate)       // dibatasi 4 Hz di dalamnya
            }
        }, minOf(Visualizer.getMaxCaptureRate(), wanted), false, true)
        check(status == Visualizer.SUCCESS) { "setDataCaptureListener: $status" }
    }

    private fun updateCaptureRate() {
        val v = viz ?: return // belum ada: laju dipilih saat dibuat
        try {
            v.enabled = false
            listen(v)
            v.enabled = true
        } catch (e: Exception) {
            Log.w("PixelEQ", "Capture rate change failed, re-init", e)
            releaseVisualizer()
            updateVisualizer()
        }
    }

    private fun analyze(fft: ByteArray, rateMilliHz: Int) {
        val now = SystemClock.elapsedRealtime()
        lastFrame = now
        if (prefs.preset != "Auto") return // hanya tampilan, DSP tidak disentuh
        if (now < cueEndsAt || now < nextAnalysisAt - ANALYZE_SLACK_MS) return
        // jaga ritme rata-rata 250 ms; mulai ulang setelah jeda panjang
        nextAnalysisAt = ANALYZE_INTERVAL_MS +
            if (now - nextAnalysisAt > ANALYZE_INTERVAL_MS) now else nextAnalysisAt
        if (!dsp.analyze(fft, rateMilliHz, outputType)) {
            // senyap: DSP meluncur ke flat; lastSignal tidak diperbarui agar watchdog tetap jalan
            syncSpatial()
            runCatching { applyGains() }
            return
        }

        lastSignal = SystemClock.elapsedRealtime()
        retries = 0
        if (starved || prefs.vizStatus != "Listening") {
            starved = false
            prefs.vizStatus = "Listening"
        }
        syncSpatial()
        runCatching { applyGains() }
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
        dsp.setTrack(MediaListener.isSpatial(text)) // lagu baru dinilai dari nol
        syncSpatial()
    }

    private fun syncSpatial() {
        if (dsp.spatial == isSpatialOrReverb) return
        isSpatialOrReverb = dsp.spatial
        onSpatial?.invoke()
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
            Log.w("PixelEQ", "Visualizer silent, re-init (attempt $retries)")
            releaseVisualizer()
            handler.removeCallbacks(restartVisualizer)
            handler.postDelayed(restartVisualizer, 300)
        }
        if (retries > 3) {
            // Fallback: meluncur ke kurva netral, dan jujur di status
            starved = true
            prefs.vizStatus = NO_SIGNAL
        }
    }

    private fun releaseVisualizer() {
        viz?.runCatching { enabled = false; release() }
        viz = null
    }

    override fun onDestroy() {
        onUiVisibility = null
        releaseVisualizer()
        releaseCue()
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
        dsp.release()
        if (prefs.vizStatus == "Listening" || prefs.vizStatus == NO_SIGNAL) prefs.vizStatus = "Inactive"
        super.onDestroy()
    }
}