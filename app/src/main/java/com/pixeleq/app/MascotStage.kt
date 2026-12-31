package com.pixeleq.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PointF
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Dasar overlay beranimasi: jam, gerak berbobot (langkah, lompat) dan koordinat. */
@SuppressLint("ViewConstructor")
abstract class MascotStage(
    context: Context,
    protected val brand: BrandTitleView,
    protected val visualizer: MiniVisualizerView,
    length: Long,
    private val onDone: () -> Unit
) : View(context) {
    /** Waktu adegan dalam ms. */
    protected var t = 0f
        private set
    private var finished = false
    protected val painter = MascotPainter()
    protected val pose = Pose()

    private val clock = ValueAnimator.ofFloat(0f, length.toFloat()).apply {
        duration = length
        interpolator = LinearInterpolator()
        addUpdateListener {
            t = sceneTime(it.animatedValue as Float)
            onTick()
            invalidate()
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = finish(true)
        })
    }

    fun start() = clock.start()

    fun cancel() = finish(false)

    private fun finish(completed: Boolean) {
        if (finished) return
        finished = true
        clock.cancel()
        cleanUp()
        (parent as? ViewGroup)?.removeView(this)
        if (completed) onDone()
    }

    /** Mengubah waktu nyata (ms) menjadi waktu adegan, untuk mengatur tempo. */
    protected open fun sceneTime(elapsed: Float) = elapsed

    protected open fun onTick() {}
    protected open fun cleanUp() {}

    protected fun dp(v: Float) = brand.dp(v)
    protected fun seg(a: Float, b: Float, time: Float = t) = ((time - a) / (b - a)).coerceIn(0f, 1f)
    protected fun ease(p: Float) =
        if (p < 0.5f) 4f * p * p * p else 1f - (-2f * p + 2f).let { it * it * it } / 2f
    protected fun move(a: Float, b: Float) = ease(seg(a, b))
    protected fun hill(p: Float) = sin(p * PI).toFloat()
    protected fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p
    protected fun overshoot(p: Float): Float {
        val q = p - 1f
        return 1f + q * q * (2.7f * q + 1.7f)
    }

    protected fun squash(amount: Float) {
        pose.sx *= 1f + amount
        pose.sy *= 1f - amount
    }

    /** Gestur senang: kedua tangan sedikit terangkat. [lift] 0..1. */
    protected fun cheer(lift: Float) {
        for (side in intArrayOf(-1, 1)) {
            pose.setHand(side,
                mix(pose.handX(side), side * 0.62f, lift),
                mix(pose.handY(side), -0.6f, lift))
        }
    }

    /** Melangkah: badan naik-turun, miring, dan memipih tiap kaki menapak. */
    protected fun walk(
        a: PointF, b: PointF, from: Float, to: Float, steps: Int, weight: Float = 1f
    ) {
        val raw = seg(from, to)
        // awal dan akhir diperlambat, tengahnya hampir tetap
        val p = mix(raw, raw * raw * (3f - 2f * raw), 0.6f)
        pose.x = mix(a.x, b.x, p)
        pose.y = mix(a.y, b.y, p)
        if (raw <= 0f || raw >= 1f) return
        val phase = p * steps * PI.toFloat()
        val lift = abs(sin(phase))
        pose.y -= lift * pose.size * 0.13f * weight
        pose.rotation += ((if (b.x >= a.x) 5f else -5f) + sin(phase) * 6f) * weight
        squash(((1f - lift) * (1f - lift) * 0.11f - 0.03f) * weight)
        pose.walk = phase + 0.001f
    }

    /** Lompat parabola lengkap: ancang-ancang 350 ms, terbang, lalu mendarat 350 ms. */
    protected fun leap(
        a: PointF, b: PointF, from: Float, to: Float, height: Float, soft: Float = 1f
    ) {
        val p = seg(from, to)
        pose.x = mix(a.x, b.x, p)
        pose.y = mix(a.y, b.y, p) - 4f * height * p * (1f - p)
        squash(hill(seg(from - 350f, from)) * 0.24f * soft)
        if (p > 0f && p < 1f) {
            squash((-0.16f * abs(1f - 2f * p) * hill(p.coerceIn(0.02f, 0.98f)) - 0.04f) * soft)
            pose.rotation += (if (b.x >= a.x) 10f else -10f) * hill(p)
        }
        squash(hill(seg(to, to + 350f)) * 0.3f * soft)
    }

    /**
     * Titik milik [view] dalam koordinat overlay. Dihitung dari tata letak, bukan
     * getLocationInWindow, agar transformasi kamera virtual tidak terhitung dua kali.
     */
    protected fun at(view: View, x: Float, y: Float): PointF {
        var px = x - left
        var py = y - top
        var child = view
        while (true) {
            val host = child.parent as? View ?: break
            px += child.left
            py += child.top
            if (host === parent) break // child = layar utama yang digerakkan kamera
            px += child.translationX - host.scrollX
            py += child.translationY - host.scrollY
            child = host
        }
        return PointF(px, py)
    }

    /** Puncak bar visualizer di bawah [x] (koordinat overlay). */
    protected fun vizTop(x: Float): PointF {
        val origin = at(visualizer, 0f, 0f)
        return PointF(x, origin.y + visualizer.barTopAt(x - origin.x))
    }
}