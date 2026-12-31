package com.pixeleq.app

import android.view.Choreographer
import com.google.android.material.slider.Slider
import kotlin.math.abs
import kotlin.math.exp

private const val TAU_MS = 70f // sampai tujuan dalam sekitar 0,3 detik
private const val DONE = 0.02f

/**
 * Meluncurkan slider menuju target, satu callback per frame untuk semua slider.
 * Target boleh diganti kapan saja (preset beruntun, aliran Auto-EQ) tanpa sentakan.
 */
class SliderGlide(private val sliders: List<Slider>) : Choreographer.FrameCallback {
    private val target = FloatArray(sliders.size)
    private val moving = BooleanArray(sliders.size)
    private val held = BooleanArray(sliders.size)
    private val choreographer = Choreographer.getInstance()
    private var running = false
    private var last = 0L

    /** True selama ada slider yang dipegang jari. */
    val dragging: Boolean
        get() {
            for (h in held) if (h) return true
            return false
        }

    fun to(i: Int, value: Float, animate: Boolean) {
        if (held[i]) return // jari pengguna selalu menang
        val slider = sliders[i]
        target[i] = value.coerceIn(slider.valueFrom, slider.valueTo)
        // belum tampil (mis. saat baru dibuka): langsung pasang
        if (!animate || !slider.isLaidOut || !slider.isShown) {
            moving[i] = false
            slider.value = target[i]
            return
        }
        moving[i] = abs(slider.value - target[i]) > 0f
        if (moving[i] && !running) {
            running = true
            last = 0L
            choreographer.postFrameCallback(this)
        }
    }

    fun hold(i: Int) {
        held[i] = true
        moving[i] = false
    }

    fun release(i: Int) {
        held[i] = false
    }

    /** Berhenti di posisi sekarang, mis. saat robot mengambil alih slider. */
    fun stop() {
        moving.fill(false)
    }

    /** Selesaikan seketika, mis. saat layar ditinggalkan. */
    fun finish() {
        for (i in sliders.indices) if (moving[i]) sliders[i].value = target[i]
        moving.fill(false)
        held.fill(false)
        running = false
        choreographer.removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        val dt = if (last == 0L) 16f else ((frameTimeNanos - last) / 1_000_000f).coerceIn(0f, 64f)
        last = frameTimeNanos
        val step = 1f - exp(-dt / TAU_MS)
        var again = false
        for (i in sliders.indices) {
            if (!moving[i]) continue
            val slider = sliders[i]
            val next = slider.value + (target[i] - slider.value) * step
            if (abs(target[i] - next) <= DONE) {
                slider.value = target[i]
                moving[i] = false
            } else {
                slider.value = next.coerceIn(slider.valueFrom, slider.valueTo)
                again = true
            }
        }
        running = again
        if (again) choreographer.postFrameCallback(this)
    }
}