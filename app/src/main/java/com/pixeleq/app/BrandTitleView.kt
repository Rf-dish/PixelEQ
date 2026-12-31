package com.pixeleq.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.color.MaterialColors
import kotlin.math.PI
import kotlin.math.sin

private const val PANEL_MS = 3900L // lama aksi buka-tutup panel dada

/**
 * Judul "quaizer" dengan maskot yang duduk di atasnya. Digambar per huruf agar intro tahu
 * persis posisi 'E' dan 'l' pada "Equalizer".
 */
class BrandTitleView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs), AppBarLayout.OnOffsetChangedListener {

    private val word = "Equalizer"
    private val defaultText = MaterialColors.getColor(
        this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
    val faceColor = MaterialColors.getColor(
        this, com.google.android.material.R.attr.colorSurface, Color.BLACK)

    /** Warna wajah "L"; [faceColor] tetap warna latar untuk UI lain. */
    val mascotFace = MascotPainter.FACE
    val egg = EasterEgg.active
    private val droid = DroidPainter()

    init {
        if (egg) contentDescription = "Equalizer"
    }

    private var panelStart = -100_000L
    private var glitchStart = -100_000L

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val painter = MascotPainter()
    private val pose = Pose()

    /** 0 = app bar terbuka, 1 = menciut. */
    var collapse = 0f
        private set
    var titleColor = defaultText
        private set
    val mascotColor = MascotPainter.BODY

    // Keadaan bawaan = hasil akhir intro
    var showE = egg // easter egg: "Equalizer" utuh
    var showL = egg
    var closeE = if (egg) 0f else 1f // 1 = celah huruf E sudah tertutup
    var closeL = if (egg) 0f else 1f
    var showMascot = true
        set(value) {
            field = value
            invalidate()
        }

    /** False bila animasi dimatikan di pengaturan sistem. */
    val motionEnabled: Boolean
        get() = Settings.Global.getFloat(
            context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    private var moving = true

    fun setAccent(color: Int?) {
        titleColor = if (egg) defaultText else color ?: defaultText
        invalidate()
    }

    fun playPanel() {
        panelStart = SystemClock.uptimeMillis()
        invalidate()
    }

    fun playGlitch() {
        glitchStart = SystemClock.uptimeMillis()
        invalidate()
    }

    fun cancelDroidIdle() {
        panelStart = -100_000L
        glitchStart = -100_000L
    }

    fun prepareIntro() {
        showE = false // 'E' sejak awal digambar overlay, jadi tidak pernah dobel
        showL = true
        closeE = 0f
        closeL = 0f
        showMascot = false
    }

    fun finishIntro() {
        showE = false
        showL = false
        closeE = 1f
        closeL = 1f
        showMascot = true
    }

    private fun sp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    fun dp(v: Float) = v * resources.displayMetrics.density

    val textSize get() = sp(28f - 6f * collapse)
    val mascotSize get() = dp(34f - 12f * collapse) // mengecil agar muat di bar menciut

    private fun paintText(): Paint {
        textPaint.textSize = textSize
        textPaint.color = titleColor
        textPaint.textAlign = Paint.Align.LEFT
        return textPaint
    }

    /**
     * Baseline teks dalam koordinat view ini. CollapsingToolbarLayout menggeser view ini
     * setinggi status bar, jadi patokannya tinggi induk dikurangi top.
     */
    val baseY: Float
        get() {
            val p = paintText()
            val host = parent as? ViewGroup
            val visibleBottom = if (host == null) height.toFloat() else (host.height - top).toFloat()
            val bar = host?.getChildAt(0)?.height?.toFloat() ?: dp(64f)
            val open = visibleBottom - dp(28f)
            val closed = visibleBottom - bar / 2f - (p.ascent() + p.descent()) / 2f
            val wanted = open + (closed - open) * collapse
            return minOf(wanted, visibleBottom - p.descent() - dp(4f))
        }

    fun letterWidth(i: Int) = paintText().measureText(word, i, i + 1)

    /** Tepi kiri huruf ke-[i]; i = panjang kata berarti akhir judul. */
    fun letterLeft(i: Int): Float {
        var x = dp(16f)
        for (j in 0 until i) {
            val keep = when (j) {
                0 -> 1f - closeE
                4 -> 1f - closeL
                else -> 1f
            }
            x += letterWidth(j) * keep
        }
        return x
    }

    /** Titik duduk: pantat di tepi atas huruf "ze", kaki menutupi sedikit hurufnya. */
    val seatX get() = letterLeft(7)
    val seatY get() = baseY - textSize * 0.52f + mascotSize * 0.15f

    /** Pose duduk santai pada waktu [now]; dipakai juga sebagai titik awal/akhir overlay. */
    fun fillSitting(p: Pose, now: Long) {
        p.reset()
        p.x = seatX
        p.y = seatY
        p.size = mascotSize
        p.sit = 1f
        p.wearHeadset()
        p.leftHandX = -0.5f
        p.leftHandY = -0.17f
        p.rightHandX = 0.5f
        p.rightHandY = -0.17f
        if (!moving) return
        if (egg) return fillDroid(p, now)
        fun wave(period: Long) = sin((now % period) * 2.0 * PI / period).toFloat()
        p.swing = wave(1900L)
        p.rotation = wave(3700L) * 5f + wave(1900L) * 1.5f
        p.lookX = (wave(7300L) * 2f).coerceIn(-1f, 1f) * 0.6f
        val blink = now % 4300L
        if (blink < 150L || blink in 320L..440L && now / 4300L % 3L == 0L) p.expression = Expression.BLINK
    }

    /** Idle robot: tenang, sesekali menoleh; panel dan glitch menimpa bila sedang main. */
    private fun fillDroid(p: Pose, now: Long) {
        p.swing = sin((now % 2800L) * 2.0 * PI / 2800L).toFloat() * 0.3f
        val cycle = now % 9000L
        if (cycle in 5000L..7600L) {
            p.lookX = (sin((cycle - 5000L) * 2.0 * PI / 2600L).toFloat() * 1.4f).coerceIn(-1f, 1f)
        }
        if (now % 5200L < 140L) p.expression = Expression.BLINK
        val panelAge = now - panelStart
        if (panelAge in 0L..PANEL_MS) fillPanel(p, panelAge.toFloat())
        val glitchAge = now - glitchStart
        if (glitchAge in 0L..900L) {
            p.x += sin(glitchAge * 0.09f) * dp(2f)
            p.headY = if (glitchAge / 150L % 2L == 0L) -0.05f else 0f
        }
    }

    /** Tangan kanan meraih gagang, menarik pintu ke kanan, lalu nanti mendorongnya tertutup. */
    private fun fillPanel(p: Pose, age: Float) {
        fun step(from: Float, to: Float) = droidEase((age - from) / (to - from))
        p.panel = step(450f, 1150f) - step(2850f, 3500f)
        // 0 = tangan santai, 1 = menempel di gagang
        val hold = step(0f, 450f) - step(1150f, 1600f) + step(2400f, 2850f) - step(3500f, 3900f)
        val restX = p.rightHandX
        val restY = p.rightHandY
        p.rightHandX = restX + (DroidPainter.handleX(p.panel) - restX) * hold
        p.rightHandY = restY + (DroidPainter.HANDLE_Y - restY) * hold
        p.grabSide = 1
        p.lookX = 0f
        p.lookY = step(0f, 450f) - step(3500f, 3900f)
    }

    // posisi top berubah saat inset status bar diterapkan: gambar ulang
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val y = baseY
        for (i in word.indices) {
            if ((i == 0 && !showE) || (i == 4 && !showL)) continue
            canvas.drawText(word, i, i + 1, letterLeft(i), y, paintText())
        }
        if (!showMascot) return
        fillSitting(pose, SystemClock.uptimeMillis())
        if (egg) droid.draw(canvas, pose)
        else painter.draw(canvas, pose, mascotColor, mascotFace)
        // sekitar 25 fps; berhenti sendiri saat view tidak digambar
        // lebih rapat selagi tangan membuka panel
        val busy = SystemClock.uptimeMillis() - panelStart in 0L..PANEL_MS
        if (moving) postInvalidateDelayed(if (busy) 16L else 40L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        moving = motionEnabled
        (parent?.parent as? AppBarLayout)?.addOnOffsetChangedListener(this)
    }

    override fun onDetachedFromWindow() {
        (parent?.parent as? AppBarLayout)?.removeOnOffsetChangedListener(this)
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            moving = motionEnabled
            invalidate()
        }
    }

    override fun onOffsetChanged(appBar: AppBarLayout, offset: Int) {
        val range = appBar.totalScrollRange
        collapse = if (range == 0) 0f else (-offset.toFloat() / range).coerceIn(0f, 1f)
        invalidate()
    }
}