package com.pixeleq.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Layer ambient musim gugur:
 * 1) SATU helai daun maple raksasa menyapu layar sebagai transisi ([onMidpoint] mengganti tema).
 * 2) Sebagian dahan pohon musim gugur menjulur dari pojok kanan atas dengan daun maple menempel.
 * 3) Daun-daun maple kering kecil terus berguguran halus dari arah pohon.
 * Seluruh Paint, Path & Shader di-cache di luar onDraw(), tanpa saveLayer (aman 120Hz).
 */
class AutumnLeafOverlay(
    context: Context,
    private val onMidpoint: () -> Unit,
    private val onDone: () -> Unit
) : View(context) {

    private class FallingLeaf(
        var xFrac: Float,
        var yFrac: Float,
        val sizePx: Float,
        val speedY: Float,
        val driftX: Float,
        val swayAmp: Float,
        val swayFreq: Float,
        val phase: Float,
        var angle: Float,
        val spin: Float,
        val color: Int,
        val alpha: Int
    )

    /** Daun di dahan. (xFrac, yFrac) adalah titik tempel ujung tangkai. */
    private class TreeLeaf(
        val xFrac: Float,
        val yFrac: Float,
        val sizeDp: Float,
        val angle: Float,   // 0 = daun menghadap atas, 180 = menggantung
        val color: Int,
        val alpha: Int,
        val behind: Boolean = false // digambar di belakang kayu untuk kesan kedalaman
    )

    private var wipeProgress = 0f
    private var wipeDone = false
    private var midFired = false
    private var animator: ValueAnimator? = null
    private var running = false
    private var lastFrameNs = 0L
    private var elapsedSec = 0f

    private val leafPath = Path()
    private val veinPath = Path()
    private val woodPath = Path()
    private val twigTipPath = Path()
    private var treeW = 0f
    private var treeH = 0f // tinggi acuan pohon (dibatasi agar tidak gepeng di layar lebar)

    private val leafPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** Gradasi untuk daun raksasa, dalam koordinat unit daun. */
    private val wipePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        shader = RadialGradient(
            0f, 0.36f, 1.25f,
            intArrayOf(
                Color.rgb(242, 170, 62),
                Color.rgb(218, 104, 38),
                Color.rgb(166, 54, 28)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }
    private val leafEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(136, 44, 18)
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val veinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(255, 221, 170)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val woodPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(86, 54, 38)
        style = Paint.Style.FILL
    }
    private val twigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(86, 54, 38)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val autumnColors = intArrayOf(
        Color.rgb(214, 104, 40), // oranye tembaga
        Color.rgb(234, 160, 54), // kuning keemasan
        Color.rgb(176, 58, 36),  // merah bata
        Color.rgb(198, 80, 32),  // jingga tua
        Color.rgb(156, 90, 46)   // cokelat daun kering
    )

    // Rimbunan daun: berkelompok di ujung ranting, makin jarang ke arah kiri
    private val treeLeaves = listOf(
        // Tambahan rimbun di pangkal, sebagian besar di atas & di bawah tombol
        leaf(0.995f, 0.028f, 15f, -50f, 0, 230, behind = true),
        leaf(0.950f, 0.022f, 13f, -10f, 3, 225),
        leaf(0.900f, 0.030f, 12f, -40f, 1, 220, behind = true),
        leaf(0.860f, 0.026f, 11f, 15f, 2, 215),
        leaf(0.998f, 0.098f, 15f, 150f, 3, 235, behind = true),
        leaf(0.962f, 0.100f, 13f, 195f, 1, 235),
        leaf(0.925f, 0.096f, 12f, 160f, 2, 230, behind = true),
        leaf(0.880f, 0.104f, 12f, 210f, 4, 225),
        leaf(0.990f, 0.130f, 12f, 175f, 0, 230),
        leaf(0.845f, 0.098f, 11f, 180f, 3, 220, behind = true),
        // Pangkal (pojok kanan atas), paling rimbun
        leaf(0.985f, 0.062f, 15f, -35f, 2, 235, behind = true),
        leaf(0.955f, 0.070f, 14f, 25f, 4, 225, behind = true),
        leaf(0.935f, 0.074f, 13f, -20f, 0, 240),
        leaf(0.975f, 0.082f, 13f, 215f, 3, 235),
        leaf(0.900f, 0.068f, 12f, 160f, 1, 235),
        // Cabang atas
        leaf(0.890f, 0.049f, 12f, -55f, 3, 225, behind = true),
        leaf(0.845f, 0.041f, 11f, 205f, 0, 235),
        leaf(0.810f, 0.010f, 11f, -15f, 1, 235),
        leaf(0.812f, 0.011f, 9f, -80f, 2, 225),
        leaf(0.772f, 0.030f, 11f, 25f, 4, 225, behind = true),
        leaf(0.720f, 0.018f, 12f, -70f, 0, 240),
        leaf(0.721f, 0.019f, 9f, -130f, 1, 215),
        // Batang utama
        leaf(0.835f, 0.067f, 12f, 10f, 2, 225, behind = true),
        leaf(0.775f, 0.065f, 11f, 195f, 1, 230),
        leaf(0.729f, 0.069f, 9f, 150f, 4, 220),
        leaf(0.645f, 0.046f, 11f, -60f, 3, 235),
        leaf(0.580f, 0.082f, 10f, -95f, 0, 215),
        // Cabang bawah
        leaf(0.805f, 0.099f, 11f, 140f, 0, 230, behind = true),
        leaf(0.760f, 0.116f, 10f, 205f, 3, 230),
        leaf(0.690f, 0.128f, 12f, 235f, 1, 235),
        leaf(0.691f, 0.128f, 10f, 165f, 2, 230),
        leaf(0.692f, 0.127f, 8f, -75f, 4, 215),
        // Ranting menggantung di tepi kanan
        leaf(0.968f, 0.114f, 12f, 120f, 4, 225, behind = true),
        leaf(0.952f, 0.130f, 12f, 230f, 0, 235),
        leaf(0.915f, 0.152f, 12f, 200f, 2, 235),
        leaf(0.916f, 0.151f, 9f, 135f, 1, 225)
    )

    // Area bersih di belakang tombol pojok kanan atas
    private var clearTargets: List<View> = emptyList()
    private val clearPath = Path()
    private val treeDim = FloatArray(treeLeaves.size) { 1f }

    /**
     * Opsional tapi disarankan: kirim tombol lirik & Settings agar area bersih
     * mengikuti posisi aslinya. Tanpa ini dipakai perkiraan posisi pojok kanan atas.
     */
    fun keepClear(vararg buttons: View) {
        clearTargets = buttons.toList()
        post {
            rebuildClearZones()
            invalidate()
        }
    }

    private fun rebuildClearZones() {
        if (treeW <= 0f) return
        val d = resources.displayMetrics.density
        val mine = IntArray(2)
        getLocationInWindow(mine)
        val loc = IntArray(2)

        // tiap zona: pusatX, pusatY, radius
        val zones = mutableListOf<FloatArray>()
        for (v in clearTargets) {
            if (!v.isShown || v.width <= 0) continue
            v.getLocationInWindow(loc)
            zones.add(floatArrayOf(
                loc[0] - mine[0] + v.width / 2f,
                loc[1] - mine[1] + v.height / 2f,
                maxOf(v.width, v.height) / 2f + 2f * d
            ))
        }
        if (zones.isEmpty()) {
            @Suppress("DEPRECATION")
            val inset = rootWindowInsets?.systemWindowInsetTop ?: (24f * d).toInt()
            val cy = (inset - mine[1]).coerceAtLeast(0) + 28f * d
            zones.add(floatArrayOf(treeW - 28f * d, cy, 24f * d))
            zones.add(floatArrayOf(treeW - 76f * d, cy, 24f * d))
        }

        clearPath.reset()
        for (z in zones) clearPath.addCircle(z[0], z[1], z[2], Path.Direction.CW)

        // daun yang menimpa zona dibuat samar (dihitung sekali, bukan per frame)
        for (i in treeLeaves.indices) {
            val tl = treeLeaves[i]
            val s = tl.sizeDp * d
            val rad = tl.angle * PI.toFloat() / 180f
            val cx = tl.xFrac * treeW + sin(rad) * s * 1.09f
            val cy = tl.yFrac * treeH - cos(rad) * s * 1.09f
            val covered = zones.any { hypot(cx - it[0], cy - it[1]) < it[2] + s * 0.8f }
            treeDim[i] = if (covered) 0.22f else 1f
        }
    }

    private val leaves = List(12) { i ->
        val density = resources.displayMetrics.density
        val rng = Random(2026 + i)
        FallingLeaf(
            xFrac = 0.20f + rng.nextFloat() * 0.80f,
            yFrac = 0.08f + rng.nextFloat() * 1.05f,
            sizePx = (9f + rng.nextFloat() * 10f) * density,
            speedY = 0.038f + rng.nextFloat() * 0.042f,
            driftX = -(0.008f + rng.nextFloat() * 0.016f),
            swayAmp = (12f + rng.nextFloat() * 18f) * density,
            swayFreq = 0.9f + rng.nextFloat() * 0.8f,
            phase = rng.nextFloat() * PI.toFloat() * 2f,
            angle = rng.nextFloat() * 360f,
            spin = (rng.nextFloat() - 0.5f) * 60f,
            color = autumnColors[i % autumnColors.size],
            alpha = 155 + rng.nextInt(80)
        )
    }

    private fun leaf(
        x: Float, y: Float, size: Float, angle: Float,
        colorIndex: Int, alpha: Int, behind: Boolean = false
    ) = TreeLeaf(x, y, size, angle, autumnColors[colorIndex], alpha, behind)

    private val choreographer = Choreographer.getInstance()
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrameNs == 0L) 0f
                else ((frameTimeNanos - lastFrameNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrameNs = frameTimeNanos
            elapsedSec += dt
            for (leaf in leaves) {
                leaf.yFrac += leaf.speedY * dt
                leaf.xFrac += leaf.driftX * dt
                leaf.angle += leaf.spin * dt
                if (leaf.yFrac > 1.08f || leaf.xFrac < -0.08f) {
                    // jatuh ulang dari sekitar dahan kanan atas
                    leaf.yFrac = 0.06f + ((leaf.phase / (PI.toFloat() * 2f)) * 0.12f)
                    leaf.xFrac = 0.62f + ((leaf.angle % 360f).let { if (it < 0) it + 360f else it } / 360f) * 0.38f
                }
            }
            invalidate()
            if (running) choreographer.postFrameCallback(this)
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        buildLeafGeometry()
    }

    /**
     * Siluet daun maple: lobus melengkung, sinus membulat, gerigi secukupnya,
     * dan tangkai melengkung. Koordinat sekitar -1..1.
     */
    private fun buildLeafGeometry() {
        // Sisi kanan, dari pucuk ke pangkal. Tiap baris: kontrolX, kontrolY, x, y
        val side = arrayOf(
            // Lobus tengah
            floatArrayOf(0.05f, -0.84f, 0.14f, -0.72f),
            floatArrayOf(0.20f, -0.70f, 0.32f, -0.74f),
            floatArrayOf(0.24f, -0.64f, 0.24f, -0.52f),
            floatArrayOf(0.20f, -0.36f, 0.22f, -0.22f), // sinus atas
            // Lobus samping
            floatArrayOf(0.34f, -0.30f, 0.50f, -0.50f),
            floatArrayOf(0.53f, -0.38f, 0.62f, -0.37f),
            floatArrayOf(0.74f, -0.44f, 0.94f, -0.54f),
            floatArrayOf(0.83f, -0.38f, 0.83f, -0.25f),
            floatArrayOf(0.88f, -0.17f, 1.02f, -0.13f),
            floatArrayOf(0.82f, -0.08f, 0.68f, 0.05f),
            floatArrayOf(0.54f, 0.17f, 0.38f, 0.17f),   // sinus bawah
            // Lobus bawah
            floatArrayOf(0.50f, 0.25f, 0.63f, 0.24f),
            floatArrayOf(0.62f, 0.37f, 0.74f, 0.50f),
            floatArrayOf(0.56f, 0.45f, 0.42f, 0.51f),
            floatArrayOf(0.22f, 0.47f, 0.035f, 0.47f)
        )

        leafPath.reset()
        leafPath.moveTo(0f, -1f)
        for (s in side) leafPath.quadTo(s[0], s[1], s[2], s[3])

        // Tangkai
        leafPath.quadTo(0.04f, 0.78f, 0.10f, 1.08f)
        leafPath.quadTo(0.075f, 1.12f, 0.045f, 1.10f)
        leafPath.quadTo(-0.02f, 0.80f, -0.035f, 0.47f)

        // Sisi kiri: cermin sisi kanan, ditelusuri terbalik
        for (i in side.indices.reversed()) {
            val endX = if (i == 0) 0f else side[i - 1][2]
            val endY = if (i == 0) -1f else side[i - 1][3]
            leafPath.quadTo(-side[i][0], side[i][1], -endX, endY)
        }
        leafPath.close()

        veinPath.reset()
        // Tulang tengah menyambung ke tangkai
        veinPath.moveTo(0.065f, 1.06f)
        veinPath.quadTo(-0.005f, 0.72f, 0f, 0.38f)
        veinPath.quadTo(0.025f, -0.25f, 0f, -0.90f)
        for (m in floatArrayOf(1f, -1f)) {
            // Tulang lobus samping & bawah
            veinPath.moveTo(0f, 0.38f)
            veinPath.quadTo(0.36f * m, 0.02f, 0.86f * m, -0.47f)
            veinPath.moveTo(0f, 0.40f)
            veinPath.quadTo(0.32f * m, 0.32f, 0.66f * m, 0.45f)
            // Tulang sekunder
            veinPath.moveTo(0.39f * m, -0.02f)
            veinPath.quadTo(0.62f * m, -0.13f, 0.90f * m, -0.13f)
            veinPath.moveTo(0.01f * m, -0.28f)
            veinPath.quadTo(0.10f * m, -0.50f, 0.27f * m, -0.69f)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        buildTreePaths(w.toFloat(), h.toFloat())
    }

    /** Dahan meruncing dari pangkal (kanan) ke ujung (kiri), dibangun sekali per ukuran. */
    private fun buildTreePaths(w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        treeW = w
        treeH = minOf(h, w * 2.2f)
        val d = resources.displayMetrics.density

        woodPath.reset()
        // Batang utama
        addBranch(1.05f, 0.078f, 0.93f, 0.087f, 0.80f, 0.048f, 0.58f, 0.082f, 12f * d, 1.4f * d)
        // Cabang atas
        addBranch(0.937f, 0.075f, 0.89f, 0.040f, 0.81f, 0.040f, 0.72f, 0.018f, 6f * d, 1f * d)
        // Cabang bawah
        addBranch(0.853f, 0.070f, 0.81f, 0.106f, 0.76f, 0.116f, 0.69f, 0.128f, 5f * d, 0.9f * d)
        // Ranting menggantung
        addBranch(1.005f, 0.078f, 0.975f, 0.112f, 0.955f, 0.134f, 0.915f, 0.152f, 4.5f * d, 0.9f * d)

        // Ranting halus
        twigPaint.strokeWidth = 1.4f * d
        twigTipPath.reset()
        addTwig(0.729f, 0.069f, 0.690f, 0.048f, 0.645f, 0.046f)
        addTwig(0.845f, 0.041f, 0.836f, 0.020f, 0.810f, 0.010f)
        addTwig(0.775f, 0.060f, 0.775f, 0.042f, 0.772f, 0.030f)
        addTwig(0.760f, 0.116f, 0.740f, 0.122f, 0.725f, 0.140f)

        rebuildClearZones()
    }

    private fun addTwig(x0: Float, y0: Float, cx: Float, cy: Float, x1: Float, y1: Float) {
        twigTipPath.moveTo(x0 * treeW, y0 * treeH)
        twigTipPath.quadTo(cx * treeW, cy * treeH, x1 * treeW, y1 * treeH)
    }

    /** Menambahkan satu dahan berbentuk pita meruncing mengikuti kurva Bezier kubik. */
    private fun addBranch(
        x0: Float, y0: Float, x1: Float, y1: Float,
        x2: Float, y2: Float, x3: Float, y3: Float,
        startWidth: Float, endWidth: Float
    ) {
        val steps = 24
        val left = FloatArray((steps + 1) * 2)
        val right = FloatArray((steps + 1) * 2)
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val u = 1f - t
            val px = (u * u * u * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t * x3) * treeW
            val py = (u * u * u * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y3) * treeH
            val dx = 3 * (u * u * (x1 - x0) + 2 * u * t * (x2 - x1) + t * t * (x3 - x2)) * treeW
            val dy = 3 * (u * u * (y1 - y0) + 2 * u * t * (y2 - y1) + t * t * (y3 - y2)) * treeH
            val len = hypot(dx, dy).coerceAtLeast(0.001f)
            val half = (startWidth + (endWidth - startWidth) * t) / 2f
            val nx = -dy / len * half
            val ny = dx / len * half
            left[i * 2] = px + nx
            left[i * 2 + 1] = py + ny
            right[i * 2] = px - nx
            right[i * 2 + 1] = py - ny
        }
        woodPath.moveTo(left[0], left[1])
        for (i in 1..steps) woodPath.lineTo(left[i * 2], left[i * 2 + 1])
        for (i in steps downTo 0) woodPath.lineTo(right[i * 2], right[i * 2 + 1])
        woodPath.close()
    }

    private fun stopAnim() {
        running = false
        choreographer.removeFrameCallback(frameCallback)
        animator?.cancel()
        animator = null
    }

    fun start(durationMs: Long = 2400L, skipWipe: Boolean = false) {
        stopAnim()
        running = true
        lastFrameNs = 0L
        choreographer.postFrameCallback(frameCallback)

        if (skipWipe) {
            wipeDone = true
            midFired = true
            onMidpoint()
            return
        }

        midFired = false
        wipeDone = false
        wipeProgress = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                val p = it.animatedValue as Float
                wipeProgress = p
                if (!midFired && p >= 0.48f) {
                    midFired = true
                    onMidpoint()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    wipeDone = true
                }
            })
            start()
        }
    }

    /** Membekukan animasi tanpa membatalkan transisi, agar [onMidpoint] tidak hilang. */
    fun pause() {
        running = false
        choreographer.removeFrameCallback(frameCallback)
        animator?.pause()
    }

    fun resume() {
        if (running) return
        running = true
        lastFrameNs = 0L
        choreographer.postFrameCallback(frameCallback)
        animator?.resume() // lanjut dari progres terakhir
    }

    fun cancel() {
        stopAnim()
        (parent as? ViewGroup)?.removeView(this)
    }

    override fun onDetachedFromWindow() {
        stopAnim()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val density = resources.displayMetrics.density
        val t = elapsedSec

        // Layer 1: Daun-daun maple kecil yang terus berguguran
        veinPaint.strokeWidth = 0.045f
        for (leaf in leaves) {
            val cx = leaf.xFrac * w + sin(t * leaf.swayFreq + leaf.phase) * leaf.swayAmp
            val cy = leaf.yFrac * h
            if (cy < -leaf.sizePx * 2f || cy > h + leaf.sizePx * 2f) continue

            leafPaint.color = leaf.color
            leafPaint.alpha = leaf.alpha
            veinPaint.alpha = leaf.alpha / 3
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(leaf.angle)
            canvas.scale(leaf.sizePx, leaf.sizePx)
            canvas.drawPath(leafPath, leafPaint)
            canvas.drawPath(veinPath, veinPaint)
            canvas.restore()
        }

        // Layer 2: daun belakang -> kayu -> daun depan
        drawTreeLeaves(canvas, density, t, behind = true)
        // kayu solid di luar area tombol, samar di belakang tombol (tanpa saveLayer)
        canvas.save()
        canvas.clipOutPath(clearPath)
        drawWood(canvas, 255)
        canvas.restore()
        canvas.save()
        canvas.clipPath(clearPath)
        drawWood(canvas, 55)
        canvas.restore()
        drawTreeLeaves(canvas, density, t, behind = false)

        // Layer 3: SATU helai daun maple raksasa transisi masuk
        if (!wipeDone) {
            val p = wipeProgress
            val scale = maxOf(w, h) * 1.15f
            val sway = sin(p * PI.toFloat() * 2f) * (w * 0.08f)
            val cx = -w * 0.9f + (w * 2.8f) * p + sway
            val cy = -h * 0.8f + (h * 2.6f) * p
            val rotation = -28f + 56f * p

            val alpha = when {
                p < 0.08f -> (p / 0.08f)
                p > 0.90f -> ((1f - p) / 0.10f)
                else -> 1f
            }.coerceIn(0f, 1f)

            wipePaint.alpha = (alpha * 255).toInt()
            leafEdgePaint.alpha = (alpha * 220).toInt()
            veinPaint.alpha = (alpha * 130).toInt()

            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(rotation)
            canvas.scale(scale, scale)
            leafEdgePaint.strokeWidth = 0.012f
            veinPaint.strokeWidth = 0.009f
            canvas.drawPath(leafPath, wipePaint)
            canvas.drawPath(leafPath, leafEdgePaint)
            canvas.drawPath(veinPath, veinPaint)
            canvas.restore()
        }
    }

    private fun drawWood(canvas: Canvas, alpha: Int) {
        woodPaint.alpha = alpha
        twigPaint.alpha = alpha
        canvas.drawPath(woodPath, woodPaint)
        canvas.drawPath(twigTipPath, twigPaint)
    }

    private fun drawTreeLeaves(canvas: Canvas, density: Float, t: Float, behind: Boolean) {
        veinPaint.strokeWidth = 0.045f
        for (i in treeLeaves.indices) {
            val tl = treeLeaves[i]
            if (tl.behind != behind) continue
            val s = tl.sizeDp * density
            val breeze = sin(t * 1.1f + i * 0.7f) * 3f // goyangan angin sangat halus
            val alpha = (tl.alpha * treeDim[i]).toInt()
            leafPaint.color = tl.color
            leafPaint.alpha = alpha
            veinPaint.alpha = alpha / 3
            canvas.save()
            canvas.translate(tl.xFrac * treeW, tl.yFrac * treeH)
            canvas.rotate(tl.angle + breeze)
            canvas.scale(s, s)
            canvas.translate(-0.07f, -1.09f) // ujung tangkai menempel di ranting
            canvas.drawPath(leafPath, leafPaint)
            canvas.drawPath(veinPath, veinPaint)
            canvas.restore()
        }
    }
}