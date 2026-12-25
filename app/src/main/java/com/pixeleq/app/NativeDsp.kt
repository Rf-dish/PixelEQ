package com.pixeleq.app

import android.os.SystemClock
import android.util.Log

/** Jembatan JNI ke libpixeleq_dsp.so. Panggil hanya dari main thread. */
class NativeDsp {
    companion object {
        const val SPEAKER = 0
        const val WIRED = 1
        const val BLUETOOTH = 2

        init {
            System.loadLibrary("pixeleq_dsp")
            Log.d("PixelEQ", "libpixeleq_dsp.so berhasil dimuat")
        }
    }

    private var handle = nativeCreate().also {
        check(it != 0L) { "Gagal membuat DSP native" }
        Log.d("PixelEQ", "DSP native siap")
    }

    // Diisi native, dipakai ulang (tanpa alokasi per frame)
    private val state = FloatArray(9)

    /** gains [0..4], bass [5], preamp dB [6] */
    val result = FloatArray(7)

    val spatial get() = state[6] > 0.5f
    val fftSpatial get() = state[5] > 0.5f
    val gentleMix get() = state[7]

    fun analyze(fft: ByteArray, rateMilliHz: Int, output: Int): Boolean =
        handle != 0L && nativeAnalyze(
            handle, fft, rateMilliHz, output, SystemClock.elapsedRealtime(), BuildConfig.DEBUG, state
        )

    fun tick() { if (handle != 0L) nativeTick(handle, SystemClock.elapsedRealtime(), state) }
    fun setTrack(metaSpatial: Boolean) { if (handle != 0L) nativeSetTrack(handle, metaSpatial, state) }
    fun resetAll() { if (handle != 0L) nativeResetAll(handle, state) }
    fun glideNeutral(output: Int) { if (handle != 0L) nativeGlideNeutral(handle, output, state) }

    fun shape(manual: FloatArray, bass: Float, isAuto: Boolean, output: Int, mono: Boolean) {
        if (handle != 0L) nativeShape(handle, manual, bass, isAuto, output, mono, result)
    }

    fun release() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeAnalyze(
        handle: Long, fft: ByteArray, rateMilliHz: Int, output: Int, nowMs: Long,
        debug: Boolean, state: FloatArray
    ): Boolean
    private external fun nativeTick(handle: Long, nowMs: Long, state: FloatArray)
    private external fun nativeSetTrack(handle: Long, metaSpatial: Boolean, state: FloatArray)
    private external fun nativeResetAll(handle: Long, state: FloatArray)
    private external fun nativeGlideNeutral(handle: Long, output: Int, state: FloatArray)
    private external fun nativeShape(
        handle: Long, manual: FloatArray, bass: Float, isAuto: Boolean, output: Int,
        mono: Boolean, result: FloatArray
    )
}
