package com.pixeleq.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Kurva "fast out, slow in" untuk semua gerak robot. */
val DROID_CURVE = PathInterpolator(0.4f, 0f, 0.2f, 1f)

fun droidEase(p: Float) = DROID_CURVE.getInterpolation(p.coerceIn(0f, 1f))

/** Robot hijau klasik. Memakai [Pose] yang sama dengan maskot; (x, y) = titik di tanah. */
class DroidPainter {
    companion object {
        /** Posisi gagang pintu dada (satuan size), agar tangan menempel tepat di sana. */
        const val HANDLE_Y = -0.395f
        fun handleX(panel: Float) = -0.195f + 0.405f * panel
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()
    private val path = Path()
    private val phones = MascotPainter()

    private fun alpha(a: Float) = (a.coerceIn(0f, 1f) * 255).toInt()

    private fun solid(color: Int, a: Float) {
        fill.color = color
        fill.alpha = alpha(a)
    }

    private fun stroke(color: Int, a: Float, width: Float) {
        line.color = color
        line.alpha = alpha(a)
        line.strokeWidth = width
    }

    /** [behind] = sisi lengan (-1/1) yang sedang berada di belakang badan; 0 = tidak ada. */
    fun draw(canvas: Canvas, p: Pose, behind: Int = 0) {
        if (p.alpha <= 0f || p.size <= 0f) return
        val s = p.size
        val green = EasterEgg.GREEN
        canvas.save()
        p.applyTo(canvas)

        // kaki tabung pendek
        stroke(green, p.alpha, s * 0.16f)
        for (side in intArrayOf(-1, 1)) {
            val hipX = side * s * 0.15f
            val hipY = -s * 0.24f
            var footX = hipX
            var footY = hipY + s * 0.17f * p.limbs
            if (p.walk != 0f) {
                footX += sin(p.walk + if (side > 0) PI.toFloat() else 0f) * s * 0.12f
                // dikuadratkan agar kaki terangkat dan menapak tanpa sentakan
                val lift = max(0f, cos(p.walk) * side)
                footY -= lift * lift * s * 0.1f
            }
            if (p.sit > 0f) {
                val angle = p.swing * side * 0.45f
                footX += (hipX + sin(angle) * s * 0.26f - footX) * p.sit
                footY += (hipY + cos(angle) * s * 0.26f - footY) * p.sit
            }
            canvas.drawLine(hipX, hipY, footX, footY, line)
        }

        if (behind != 0) arm(canvas, p, behind, Color.rgb(47, 188, 112))

        // badan: sudut bawah membulat
        val top = s * 0.02f
        val low = s * 0.13f
        rect.set(-s * 0.35f, -s * 0.6f, s * 0.35f, -s * 0.18f)
        path.reset()
        path.addRoundRect(rect, floatArrayOf(top, top, top, top, low, low, low, low), Path.Direction.CW)
        solid(green, p.alpha)
        canvas.drawPath(path, fill)
        if (p.panel > 0f || p.grabSide != 0) chestPanel(canvas, p)

        // kepala kubah, dipisahkan celah tipis
        canvas.save()
        canvas.translate(p.lookX * s * 0.025f, p.headY * s)
        if (p.headTilt != 0f) {
            // diangkat sedikit agar sudut kubah tidak menabrak badan
            canvas.translate(0f, -kotlin.math.abs(sin(p.headTilt * PI.toFloat() / 180f)) * s * 0.3f)
            canvas.rotate(p.headTilt, 0f, -s * 0.64f)
        }
        solid(green, p.alpha)
        rect.set(-s * 0.35f, -s * 0.99f, s * 0.35f, -s * 0.29f)
        canvas.drawArc(rect, 180f, 180f, true, fill)
        stroke(green, p.alpha, s * 0.045f)
        for (side in intArrayOf(-1, 1)) {
            canvas.drawLine(side * s * 0.15f, -s * 0.93f, side * s * 0.25f, -s * 1.09f, line)
        }
        for (side in intArrayOf(-1, 1)) {
            val x = side * s * 0.14f + p.lookX * s * 0.07f
            val y = -s * 0.77f + p.lookY * s * 0.045f
            if (p.expression == Expression.BLINK) {
                stroke(Color.WHITE, p.alpha, s * 0.035f)
                canvas.drawLine(x - s * 0.045f, y, x + s * 0.045f, y, line)
            } else {
                solid(Color.WHITE, p.alpha)
                canvas.drawCircle(x, y, s * 0.048f, fill)
            }
        }
        if (p.band > 0f || p.cupLeft > 0f || p.cupRight > 0f) {
            // headset milik "L", warnanya tetap
            phones.headset(canvas, 0f, -s * 0.73f, s * 0.39f, 1f,
                p.band, p.cupLeft, p.cupRight, MascotPainter.BODY, p.alpha)
        }
        canvas.restore()

        // lengan tabung membulat
        for (side in intArrayOf(-1, 1)) if (side != behind) arm(canvas, p, side, green)
        if (p.grabSide != 0) grabbingHand(canvas, p, p.grabSide)
        canvas.restore()
    }

    private fun arm(canvas: Canvas, p: Pose, side: Int, color: Int) {
        val s = p.size
        val set = !(if (side < 0) p.leftHandX else p.rightHandX).isNaN()
        val x = if (set) p.handX(side) else side * 0.45f
        val sway = if (p.walk == 0f) 0f else sin(p.walk) * side * 0.07f
        val y = if (set) p.handY(side) else -0.3f + sway
        stroke(color, p.alpha, s * 0.13f)
        canvas.drawLine(side * s * 0.43f, -s * 0.52f, x * s, y * s, line)
    }

    /** Lengan yang memegang pintu: diberi garis tepi agar terbaca di depan badan hijau. */
    private fun grabbingHand(canvas: Canvas, p: Pose, side: Int) {
        val s = p.size
        val x = p.handX(side) * s
        val y = p.handY(side) * s
        stroke(Color.rgb(16, 38, 26), p.alpha * 0.7f, s * 0.17f)
        canvas.drawLine(side * s * 0.43f, -s * 0.52f, x, y, line)
        arm(canvas, p, side, EasterEgg.GREEN)
        solid(EasterEgg.GREEN, p.alpha)
        canvas.drawCircle(x, y, s * 0.075f, fill)
    }

    /** Pintu dada berengsel di sisi kanan, jadi membuka dari kiri ke kanan. */
    private fun chestPanel(canvas: Canvas, p: Pose) {
        val s = p.size
        val left = -s * 0.23f
        val right = s * 0.23f
        rect.set(left, -s * 0.53f, right, -s * 0.26f)
        solid(Color.rgb(16, 38, 26), p.alpha)
        canvas.drawRoundRect(rect, s * 0.03f, s * 0.03f, fill)
        val colors = intArrayOf(Color.rgb(255, 82, 82), Color.rgb(255, 214, 0),
            Color.rgb(64, 196, 255), Color.WHITE)
        for (i in colors.indices) {
            val y = -s * (0.49f - 0.06f * i)
            stroke(colors[i], p.alpha, s * 0.025f)
            path.reset()
            path.moveTo(left + s * 0.04f, y)
            path.cubicTo(-s * 0.08f, y + s * 0.09f, s * 0.05f, y - s * 0.09f,
                right - s * 0.04f, y + s * if (i % 2 == 0) 0.05f else -0.04f)
            canvas.drawPath(path, line)
        }
        val door = (right - left) * (1f - 0.88f * p.panel)
        rect.set(right - door, -s * 0.53f, right, -s * 0.26f)
        solid(Color.rgb(47, 188, 112), p.alpha)
        canvas.drawRoundRect(rect, s * 0.03f, s * 0.03f, fill)
        solid(Color.WHITE, p.alpha * 0.8f)
        canvas.drawCircle(rect.left + s * 0.035f, rect.centerY(), s * 0.018f, fill)
    }
}
