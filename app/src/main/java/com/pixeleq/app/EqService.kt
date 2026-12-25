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
        /** Dipanggil seketika saat isSpatialOrReverb berubah. */
        var onSpatial: (() -> Unit)? = null
        /** Indikator saja: sesi efek terbuka tidak berarti EQ internal Metrolist ON. */
        var metrolistSession = false
            private set
        /** Lagu aktif terindikasi punya efek ruang (dari metadata atau FFT). */
        var isSpatialOrReverb = false
            private set

        private const val NO_SIGNAL = "No audio signal received"
    }
    private lateinit var prefs: Prefs
    private var engine: EqEngine? = null
    private val handler = Handler(Looper.getMainLooper())
    private var outputType = NativeDsp.SPEAKER
    private var mono = false
    private var lastSignal = 0L
    private var retries = 0
    private var starved = false
    private var trackKey = ""
    private var viz: Visualizer? = null
    private lateinit var dsp: NativeDsp
    private val input = FloatArray(5)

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
            .setContentTitle("PixelEQ active")
            .setContentText("Mode: ${prefs.preset}")
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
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
            runCatching { e.apply(r, r[5], r[6]) }.onFailure {
                Log.w("PixelEQ", "Engine failed, will re-attach", it)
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
            retries = 0
            dsp.resetAll()
            syncSpatial()
            prefs.vizStatus = "Inactive"
            return
        }
        if (viz != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            prefs.vizStatus = "Microphone permission required"
            return
        }
        try {
            viz = Visualizer(0).apply {
                enabled = false
                captureSize = Visualizer.getCaptureSizeRange()[1]
                setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, rate: Int) {}
                    override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, rate: Int) {
                        if (fft != null) analyze(fft, rate) // rate dalam mHz
                    }
                }, minOf(Visualizer.getMaxCaptureRate(), 4000), false, true)
                enabled = true
            }
            lastSignal = SystemClock.elapsedRealtime()
            if (!starved) prefs.vizStatus = "Listening"
        } catch (e: Exception) {
            releaseVisualizer()
            prefs.vizStatus = "Unavailable on this device"
        }
    }

    private fun analyze(fft: ByteArray, rateMilliHz: Int) {
        if (!dsp.analyze(fft, rateMilliHz, outputType)) return // senyap; watchdog yang menangani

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
            dsp.glideNeutral(outputType)
            syncSpatial()
            runCatching { applyGains() }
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
        dsp.release()
        if (prefs.vizStatus == "Listening" || prefs.vizStatus == NO_SIGNAL) prefs.vizStatus = "Inactive"
        super.onDestroy()
    }
}