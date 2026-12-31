package com.pixeleq.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

private const val MOOD_LENGTH = 3_600_000L // habis = dibuat ulang oleh director
private const val STARTLE_MS = 550f
private const val PHONE_MS = 2100f

/** Menggantikan maskot judul saat tidak ada musik (mengantuk/tidur) dan saat bangun. */
@SuppressLint("ViewConstructor")
class MoodView(
    context: Context,
    brand: BrandTitleView,
    visualizer: MiniVisualizerView,
    private var asleep: Boolean,
    private val onClosed: () -> Unit
) : MascotStage(context, brand, visualizer, MOOD_LENGTH, {}) {
    private var wakeAt = -1f
    private var startle = 0f
    private var originX = 0f
    private var originY = 0f
    private var hasOrigin = false
    private val window = IntArray(2)
    private var windowX = 0
    private var windowY = 0
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val z = Path()

    // wajah saat ini; selalu mendekati target secara bertahap agar pergantian state mulus
    private var lid = if (asleep) 1f else 0f
    private var smile = if (asleep) 0f else 1f
    private var wide = 0f
    private var gape = 0f
    private var glint = 0f
    private var faceAt = 0f
    private var blend = 0f

    val waking get() = wakeAt >= 0f

    fun wake() {
        if (waking) return
        startle = if (asleep) STARTLE_MS else 0f
        asleep = false
        wakeAt = t
    }

    /** Musik berhenti lagi sebelum animasi bangun selesai. */
    fun calm() {
        wakeAt = -1f
    }

    override fun onTick() {
        brand.getLocationInWindow(window)
        if (window[0] != windowX || window[1] != windowY) {
            windowX = window[0]
            windowY = window[1]
            hasOrigin = false
        }
        val done = waking && t - wakeAt >= startle + PHONE_MS
        if (done || brand.collapse > 0.01f) post { cancel() }
    }

    override fun cleanUp() {
        brand.showMascot = true
        onClosed()
    }

    override fun onDraw(canvas: Canvas) {
        if (!hasOrigin) { // hanya alokasi saat posisi judul berubah
            val origin = at(brand, 0f, 0f)
            originX = origin.x
            originY = origin.y
            hasOrigin = true
        }
        brand.fillSitting(pose, SystemClock.uptimeMillis())
        pose.x += originX
        pose.y += originY
        when {
            waking && t - wakeAt < startle -> startled(canvas, (t - wakeAt) / STARTLE_MS)
            waking -> phone(canvas, t - wakeAt - startle)
            asleep -> sleeping(canvas)
            else -> drowsy(canvas)
        }
    }

    /** Gerakkan wajah menuju target. [tau] (ms) makin kecil makin cepat. */
    private fun face(
        toLid: Float, toSmile: Float, toGape: Float = 0f,
        toWide: Float = 0f, toGlint: Float = 0f, tau: Float = 140f
    ) {
        blend = 1f - exp(-(t - faceAt).coerceIn(0f, 64f) / tau)
        faceAt = t
        lid = mix(lid, toLid, blend)
        smile = mix(smile, toSmile, blend)
        gape = mix(gape, toGape, blend)
        wide = mix(wide, toWide, blend)
        glint = mix(glint, toGlint, blend)
        pose.morph = true
        pose.lid = lid
        pose.smile = smile
        pose.gape = gape
        pose.wide = wide
        pose.glint = glint
    }

    private fun paintL(canvas: Canvas) =
        painter.draw(canvas, pose, brand.mascotColor, brand.mascotFace)

    /** Mata sayu, kedip berat, terkantuk, dan sesekali menguap. */
    private fun drowsy(canvas: Canvas) {
        val cycle = t % 4200f
        val yawn = hill(seg(5000f, 6900f, t % 12_600f)) // sekali tiap tiga siklus
        val shut = cycle > 3300f || cycle in 1500f..1750f || yawn > 0.5f
        face(toLid = if (shut) 1f else 0.55f, toSmile = 0.1f, toGape = yawn)
        pose.lookY = 0.45f
        val nod = hill(seg(2900f, 4200f, cycle))
        pose.rotation += nod * 6f - yawn * 4f // saat menguap kepala agak mendongak
        squash(nod * 0.06f - yawn * 0.04f)
        paintL(canvas)
    }

    private fun sleeping(canvas: Canvas) {
        val breath = sin(t / 3200f * 2f * PI.toFloat())
        // tidak tersenyum; mulut "o" kecil yang mengikuti napas
        face(toLid = 1f, toSmile = 0f, toGape = 0.3f + 0.12f * breath)
        pose.lookY = 0.3f
        pose.swing = 0f
        pose.rotation += 7f
        squash(0.04f + breath * 0.03f)
        paintL(canvas)
        val s = pose.size
        stroke.color = brand.mascotColor
        stroke.strokeWidth = s * 0.035f
        for (i in 0 until 3) {
            val p = (t / 2700f + i / 3f) % 1f
            val half = s * (0.045f + 0.05f * p)
            val x = pose.x + s * (0.38f + 0.3f * p) + sin(p * 6f) * s * 0.05f
            val y = pose.y - s * (0.85f + 0.65f * p)
            z.rewind()
            z.moveTo(x - half, y - half)
            z.lineTo(x + half, y - half)
            z.lineTo(x - half, y + half)
            z.lineTo(x + half, y + half)
            stroke.alpha = (hill(p) * 255).toInt()
            canvas.drawPath(z, stroke)
        }
    }

    private fun startled(canvas: Canvas, p: Float) {
        // mata membelalak dan mulut "o" terkejut
        face(toLid = 0f, toSmile = 0f, toGape = 0.65f, toWide = 1f, toGlint = 1f, tau = 55f)
        pose.y -= hill(p) * dp(7f)
        squash(-0.12f * hill(p) + 0.14f * hill(seg(0.7f, 1f, p)))
        cheer(hill(p))
        paintL(canvas)
    }

    /** Rogoh ke belakang -> keluarkan HP -> ketuk layar -> simpan lagi. [at] dalam ms. */
    private fun phone(canvas: Canvas, at: Float) {
        val out = ease(seg(350f, 750f, at)) * (1f - ease(seg(1650f, 1950f, at)))
        val reach = ease(seg(0f, 350f, at)) * (1f - ease(seg(1950f, PHONE_MS, at)))
        val tap = hill(seg(950f, 1350f, at))
        // tangan kanan: dari posisi biasa ke belakang badan, lalu ke depan membawa HP
        val x = mix(mix(pose.handX(1), 0.34f, reach), 0.56f, out)
        val y = mix(mix(pose.handY(1), -0.22f, reach), -0.24f, out)
        pose.setHand(1, x, y)
        val leftX = mix(pose.handX(-1), mix(0.3f, 0.52f, tap), out)
        val leftY = mix(pose.handY(-1), -0.25f, out)
        pose.setHand(-1, leftX, leftY)
        // masih netral saat merogoh, baru tersenyum ketika HP diketuk
        face(
            toLid = 0f,
            toSmile = if (at > 950f) 1f else 0.3f,
            toGlint = if (at > 1150f) 1f else 0f,
            tau = 110f
        )
        pose.lookX = 0.8f * reach
        pose.lookY = 0.6f * out
        squash(0.07f * hill(seg(1150f, 1400f, at)))
        paintL(canvas)
        if (out <= 0f) return

        val s = pose.size
        canvas.save()
        pose.applyTo(canvas)
        canvas.translate(x * s, (y - 0.11f) * s)
        canvas.scale(out, out)
        rect.set(-s * 0.11f, -s * 0.17f, s * 0.11f, s * 0.17f)
        fill.color = MascotPainter.FACE
        canvas.drawRoundRect(rect, s * 0.045f, s * 0.045f, fill)
        stroke.color = Color.WHITE
        stroke.strokeWidth = s * 0.015f
        canvas.drawRoundRect(rect, s * 0.045f, s * 0.045f, stroke)
        rect.inset(s * 0.025f, s * 0.035f)
        fill.color = if (at > 1150f) Color.WHITE else brand.mascotColor
        canvas.drawRoundRect(rect, s * 0.02f, s * 0.02f, fill)
        val flash = seg(1150f, 1600f, at)
        if (flash > 0f && flash < 1f) {
            val r = s * (0.06f + 0.2f * flash)
            painter.tapRing(canvas, 0f, 0f, r, r, s * 0.025f, brand.mascotColor, 1f - flash)
            painter.sparkle(canvas, s * 0.19f, -s * 0.2f, s * 0.11f * hill(flash),
                brand.mascotColor, 1f - flash)
        }
        canvas.restore()
        painter.grip(canvas, pose, 1, brand.mascotColor, brand.mascotFace)
        if (tap > 0f) painter.grip(canvas, pose, -1, brand.mascotColor, brand.mascotFace)
    }
}