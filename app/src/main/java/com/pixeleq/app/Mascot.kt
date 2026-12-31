package com.pixeleq.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** Raut wajah maskot. */
enum class Expression {
    HAPPY,   // santai: mata bulat, senyum kecil
    BLINK,   // santai sambil berkedip
    EXCITED, // senang yang kalem: mata sedikit naik dan cerah, senyum kecil
    FALLING, // O O dan mulut ternganga
    HURT,    // > < dan meringis
    DIZZY    // mata spiral berputar
}

/** Pose maskot. (x, y) = titik di tanah, di tengah kedua kaki. Tangan dalam satuan [size]. */
class Pose {
    var x = 0f
    var y = 0f
    var size = 0f
    var sx = 1f
    var sy = 1f
    var rotation = 0f
    var limbs = 1f
    var expression = Expression.HAPPY
    var spin = 0f       // putaran mata saat DIZZY (radian)
    var lookX = 0f      // -1..1
    var lookY = 0f
    var walk = 0f       // fase langkah (radian), 0 = diam
    var sit = 0f        // 1 = duduk, kaki menjuntai
    var swing = 0f      // -1..1: ayunan kaki saat duduk
    var stance = 1f     // lebar kuda-kuda: < 1 = kaki merapat (menapak di bar sempit)
    var leftHandX = Float.NaN
    var leftHandY = 0f
    var rightHandX = Float.NaN
    var rightHandY = 0f
    var band = 0f
    var cupLeft = 0f
    var cupRight = 0f
    var alpha = 1f
    // wajah halus (dipakai MoodView): bila true, menggantikan bentuk dari [expression]
    var morph = false
    var lid = 0f    // 0 = mata terbuka, 1 = terpejam
    var wide = 0f   // 0..1: mata membelalak
    var smile = 1f  // 0 = mulut datar rileks, 1 = senyum normal
    var gape = 0f   // 0 = mulut tertutup, ~0.6 = "o" kaget, 1 = menguap
    var glint = 0f  // 0..1: kilau di mata
    // khusus robot easter egg
    var headY = 0f // geser kepala (x size)
    var panel = 0f // 0..1: pintu dada terbuka
    var grabSide = 0 // -1/1: tangan yang sedang memegang pintu dada; 0 = tidak ada
    var headTilt = 0f // kepala miring (derajat)

    fun reset() {
        x = 0f; y = 0f; size = 0f; sx = 1f; sy = 1f; rotation = 0f; limbs = 1f
        expression = Expression.HAPPY; spin = 0f
        lookX = 0f; lookY = 0f; walk = 0f; sit = 0f; swing = 0f; stance = 1f
        leftHandX = Float.NaN; rightHandX = Float.NaN
        band = 0f; cupLeft = 0f; cupRight = 0f; alpha = 1f
        headY = 0f; panel = 0f; grabSide = 0; headTilt = 0f
        morph = false; lid = 0f; wide = 0f; smile = 1f; gape = 0f; glint = 0f
    }

    /** Posisi tangan dalam satuan [size]; bila belum diatur, ikut ayunan langkah. */
    fun handX(side: Int): Float {
        val set = if (side < 0) leftHandX else rightHandX
        return if (set.isNaN()) side * (0.4f + 0.17f * limbs) else set
    }

    fun handY(side: Int): Float {
        if (!(if (side < 0) leftHandX else rightHandX).isNaN()) {
            return if (side < 0) leftHandY else rightHandY
        }
        val sway = if (walk == 0f) 0f else sin(walk) * side * 0.1f
        return -0.48f + 0.14f * limbs + sway
    }

    fun setHand(side: Int, x: Float, y: Float) {
        if (side < 0) {
            leftHandX = x
            leftHandY = y
        } else {
            rightHandX = x
            rightHandY = y
        }
    }

    /** Transformasi badan, agar benda yang dipegang ikut miring dan memipih. */
    fun applyTo(canvas: Canvas) {
        canvas.translate(x, y)
        canvas.scale(sx, sy)
        canvas.rotate(rotation, 0f, -size * 0.5f)
    }

    /** Titik lokal (satuan [size]) menjadi koordinat overlay. */
    fun toWorld(localX: Float, localY: Float): PointF {
        val angle = rotation * PI.toFloat() / 180f
        val px = localX * size
        val py = (localY + 0.5f) * size
        return PointF(
            x + (px * cos(angle) - py * sin(angle)) * sx,
            y + (px * sin(angle) + py * cos(angle) - size * 0.5f) * sy
        )
    }

    /** Kebalikan [toWorld]: dipakai agar tangan tepat menyentuh benda di layar. */
    fun toLocal(worldX: Float, worldY: Float): PointF {
        val angle = rotation * PI.toFloat() / 180f
        val px = (worldX - x) / sx
        val py = (worldY - y) / sy + size * 0.5f
        return PointF(
            (px * cos(angle) + py * sin(angle)) / size,
            (py * cos(angle) - px * sin(angle)) / size - 0.5f
        )
    }

    fun wearHeadset() {
        band = 1f
        cupLeft = 1f
        cupRight = 1f
    }
}

/** Maskot, headset dan efeknya. Dipakai judul, intro dan aksi idle. */
class MascotPainter {
    companion object {
        /** Warna asli maskot "L", sama di tema gelap maupun terang. */
        val BODY = Color.rgb(0xA8, 0xC7, 0xFA)
        val FACE = Color.rgb(0x11, 0x13, 0x18)
        private const val CLOSED_FROM = 0.8f // kelopak di atas ini = terpejam
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    fun headsetColor(color: Int) = ColorUtils.blendARGB(color, Color.WHITE, 0.5f)

    private fun alphaOf(a: Float) = (a.coerceIn(0f, 1f) * 255).toInt()

    private fun stroke(color: Int, a: Float, width: Float) {
        line.color = color
        line.alpha = alphaOf(a)
        line.strokeWidth = width
    }

    private fun solid(color: Int, a: Float) {
        fill.color = color
        fill.alpha = alphaOf(a)
    }

    fun draw(canvas: Canvas, p: Pose, color: Int, face: Int) {
        if (p.alpha <= 0f || p.size <= 0f) return
        val s = p.size
        canvas.save()
        p.applyTo(canvas)

        if (p.limbs > 0f) legs(canvas, p, color)

        solid(color, p.alpha)
        rect.set(-s * 0.43f, -s * 0.95f, s * 0.43f, -s * 0.15f)
        canvas.drawRoundRect(rect, s * 0.36f, s * 0.36f, fill)

        face(canvas, p, face)

        if (p.band > 0f || p.cupLeft > 0f || p.cupRight > 0f) {
            headset(canvas, 0f, -s * 0.68f, s * 0.47f, 1f, p.band, p.cupLeft, p.cupRight, color, p.alpha)
        }
        // tangan digambar paling akhir agar bisa menggosok kepala atau headset
        if (p.limbs > 0f) {
            stroke(color, p.alpha, s * 0.11f)
            for (side in intArrayOf(-1, 1)) {
                val hx = p.handX(side)
                val hy = p.handY(side)
                canvas.drawLine(side * s * 0.39f, -s * 0.48f, hx * s, hy * s, line)
                solid(color, p.alpha)
                canvas.drawCircle(hx * s, hy * s, s * 0.075f, fill)
            }
        }
        canvas.restore()
    }

    /** Kepalan tangan digambar di atas benda, sehingga terlihat digenggam. */
    fun grip(canvas: Canvas, p: Pose, side: Int, color: Int, face: Int) {
        val s = p.size
        canvas.save()
        p.applyTo(canvas)
        val x = p.handX(side) * s
        val y = p.handY(side) * s
        solid(color, p.alpha)
        canvas.drawCircle(x, y, s * 0.09f, fill)
        stroke(face, p.alpha * 0.8f, s * 0.022f) // garis pemisah dari batang
        canvas.drawCircle(x, y, s * 0.09f, line)
        canvas.restore()
    }

    private fun legs(canvas: Canvas, p: Pose, color: Int) {
        val s = p.size
        stroke(color, p.alpha, s * 0.12f)
        for (side in intArrayOf(-1, 1)) {
            val hipX = side * s * 0.18f
            val hipY = -s * 0.2f
            var footX = side * s * 0.2f * p.stance
            var footY = hipY + s * 0.18f * p.limbs
            if (p.walk != 0f) {
                footX += sin(p.walk + if (side > 0) PI.toFloat() else 0f) * s * 0.16f
                footY -= max(0f, cos(p.walk) * side) * s * 0.13f
            }
            if (p.sit > 0f) {
                // kedua kaki berayun bergantian
                val angle = p.swing * side * 0.55f
                val length = s * 0.34f
                footX += (hipX + sin(angle) * length - footX) * p.sit
                footY += (hipY + cos(angle) * length * p.limbs - footY) * p.sit
            }
            canvas.drawLine(hipX, hipY, footX, footY, line)
            // garis luar tipis agar kaki tetap terbaca saat menimpa huruf
            solid(color, p.alpha)
            canvas.drawCircle(footX, footY, s * 0.085f, fill)
        }
    }

    private fun face(canvas: Canvas, p: Pose, face: Int) {
        val s = p.size
        val dx = p.lookX * s * 0.07f
        val dy = p.lookY * s * 0.06f
        for (side in intArrayOf(-1, 1)) {
            val cx = side * s * 0.16f + dx
            if (p.morph) morphEye(canvas, p, cx, -s * 0.62f + dy, face)
            else eye(canvas, p, side, cx, -s * 0.62f + dy, face)
        }
        if (p.morph) morphMouth(canvas, p, dx, -s * 0.47f + dy, face)
        else mouth(canvas, p, dx, -s * 0.47f + dy, face)
    }

    /** Mata yang kelopaknya turun bertahap, dari bulat penuh sampai garis tidur. */
    private fun morphEye(canvas: Canvas, p: Pose, cx: Float, cy: Float, face: Int) {
        val s = p.size
        val grow = 1f + 0.35f * p.wide
        val rx = s * 0.075f * grow
        val ry = rx * 1.1f
        val lid = p.lid.coerceIn(0f, 1f)
        if (lid < CLOSED_FROM) {
            // bagian mata di bawah kelopak = potongan oval di bawah garis lurus
            val cut = 2f * lid - 1f
            val start = asin(cut) * 180f / PI.toFloat()
            solid(face, p.alpha)
            rect.set(cx - rx, cy - ry, cx + rx, cy + ry)
            canvas.drawArc(rect, start, 180f - 2f * start, false, fill)
            if (lid > 0.08f) { // garis kelopak yang berat
                val y = cy + ry * cut
                stroke(face, p.alpha * (lid * 4f), s * 0.032f)
                canvas.drawLine(cx - rx * 1.15f, y, cx + rx * 1.15f, y, line)
            }
            val glint = p.glint * (1f - lid * 2f)
            if (glint > 0f) {
                solid(Color.WHITE, p.alpha * glint * 0.85f)
                canvas.drawCircle(cx + rx * 0.3f, cy - ry * 0.4f, rx * 0.28f, fill)
            }
        } else { // terpejam: garis yang makin melengkung ke bawah
            val bend = (lid - CLOSED_FROM) / (1f - CLOSED_FROM)
            val y = cy + ry * (2f * CLOSED_FROM - 1f)
            val half = rx * 1.15f
            stroke(face, p.alpha, s * (0.032f + 0.006f * bend))
            path.rewind()
            path.moveTo(cx - half, y)
            path.quadTo(cx, y + ry * 1.1f * bend, cx + half, y)
            canvas.drawPath(path, line)
        }
    }

    /** Mulut: garis datar -> senyum, atau "o" kecil -> menguap. */
    private fun morphMouth(canvas: Canvas, p: Pose, x: Float, y: Float, face: Int) {
        val s = p.size
        val open = (p.gape * 5f).coerceIn(0f, 1f)
        if (open < 1f) {
            val half = s * (0.045f + 0.045f * p.smile)
            val corner = y + s * 0.014f * p.smile
            stroke(face, p.alpha * (1f - open), s * (0.035f + 0.01f * p.smile))
            path.rewind()
            path.moveTo(x - half, corner)
            path.quadTo(x, corner + s * (0.008f + 0.084f * p.smile), x + half, corner)
            canvas.drawPath(path, line)
        }
        if (open > 0f) {
            val rx = s * (0.03f + 0.02f * p.gape)
            val ry = s * (0.01f + 0.06f * p.gape)
            val cy = y + s * 0.025f
            solid(face, p.alpha * open)
            rect.set(x - rx, cy - ry, x + rx, cy + ry)
            canvas.drawOval(rect, fill)
        }
    }

    private fun eye(canvas: Canvas, p: Pose, side: Int, cx: Float, cy: Float, face: Int) {
        val s = p.size
        val r = s * 0.075f
        when (p.expression) {
            Expression.HAPPY -> {
                solid(face, p.alpha)
                rect.set(cx - r, cy - r * 1.1f, cx + r, cy + r * 1.1f)
                canvas.drawOval(rect, fill)
            }
            Expression.BLINK -> {
                stroke(face, p.alpha, s * 0.04f)
                canvas.drawLine(cx - r, cy, cx + r, cy, line)
            }
            Expression.EXCITED -> { // titik mata sedikit naik dengan kilau kecil
                solid(face, p.alpha)
                val top = cy - s * 0.015f
                rect.set(cx - r, top - r * 1.15f, cx + r, top + r * 1.05f)
                canvas.drawOval(rect, fill)
                solid(Color.WHITE, p.alpha * 0.85f)
                canvas.drawCircle(cx + r * 0.3f, top - r * 0.45f, r * 0.28f, fill)
            }
            Expression.FALLING -> { // mata membelalak
                stroke(face, p.alpha, s * 0.035f)
                canvas.drawCircle(cx, cy, r * 1.4f, line)
                solid(face, p.alpha)
                canvas.drawCircle(cx, cy, r * 0.45f, fill)
            }
            Expression.HURT -> { // > di kiri, < di kanan
                stroke(face, p.alpha, s * 0.045f)
                val outer = cx + side * r
                val inner = cx - side * r * 0.8f
                path.reset()
                path.moveTo(outer, cy - r)
                path.lineTo(inner, cy)
                path.lineTo(outer, cy + r)
                canvas.drawPath(path, line)
            }
            Expression.DIZZY -> { // spiral berputar, arah berlawanan tiap mata
                stroke(face, p.alpha, s * 0.028f)
                path.reset()
                path.moveTo(cx, cy)
                for (i in 1..18) {
                    val angle = side * (i * 0.65f + p.spin)
                    val radius = r * 1.45f * i / 18f
                    path.lineTo(cx + cos(angle) * radius, cy + sin(angle) * radius)
                }
                canvas.drawPath(path, line)
            }
        }
    }

    private fun mouth(canvas: Canvas, p: Pose, x: Float, y: Float, face: Int) {
        val s = p.size
        when (p.expression) {
            Expression.HAPPY, Expression.BLINK -> {
                stroke(face, p.alpha, s * 0.045f)
                rect.set(x - s * 0.1f, y - s * 0.1f, x + s * 0.1f, y + s * 0.06f)
                canvas.drawArc(rect, 25f, 130f, false, line)
            }
            Expression.EXCITED -> { // senyum kecil yang kalem, sedikit lebih lebar
                stroke(face, p.alpha, s * 0.042f)
                rect.set(x - s * 0.11f, y - s * 0.11f, x + s * 0.11f, y + s * 0.065f)
                canvas.drawArc(rect, 30f, 120f, false, line)
            }
            Expression.FALLING -> {
                solid(face, p.alpha)
                rect.set(x - s * 0.055f, y - s * 0.03f, x + s * 0.055f, y + s * 0.11f)
                canvas.drawOval(rect, fill)
            }
            Expression.HURT -> zigzag(canvas, p, x, y + s * 0.02f, s * 0.13f, s * 0.035f, face)
            Expression.DIZZY -> zigzag(canvas, p, x, y + s * 0.02f, s * 0.09f, s * 0.018f, face)
        }
    }

    private fun zigzag(
        canvas: Canvas, p: Pose, x: Float, y: Float, half: Float, height: Float, face: Int
    ) {
        stroke(face, p.alpha, p.size * 0.035f)
        path.reset()
        path.moveTo(x - half, y)
        for (i in 1..4) {
            path.lineTo(x - half + half * i / 2f, y + if (i % 2 == 1) -height else height)
        }
        canvas.drawPath(path, line)
    }

    /**
     * Headset dengan ujung band pada tinggi [cy]. [bend] 0 = batang tegak (huruf 'l'),
     * 1 = lengkung penuh.
     */
    fun headset(
        canvas: Canvas, cx: Float, cy: Float, half: Float, bend: Float,
        band: Float, cupLeft: Float, cupRight: Float, color: Int, alpha: Float
    ) {
        val tall = half * 1.7f
        val ax = cx - half * bend
        val ay = cy + tall / 2f * (1f - bend)
        val bx = cx + half * bend
        val by = cy - tall / 2f * (1f - bend)
        val tone = headsetColor(color)
        if (band > 0f) {
            stroke(tone, alpha * band, half * 0.21f)
            path.reset()
            path.moveTo(ax, ay)
            path.quadTo(cx, cy - half * 1.65f * bend, bx, by)
            canvas.drawPath(path, line)
        }
        cup(canvas, ax, ay + half * 0.06f, half * 0.34f * cupLeft, tone, color, alpha)
        cup(canvas, bx, by + half * 0.06f, half * 0.34f * cupRight, tone, color, alpha)
    }

    fun cup(canvas: Canvas, x: Float, y: Float, r: Float, tone: Int, core: Int, a: Float) {
        if (r <= 0f) return
        solid(tone, a)
        canvas.drawCircle(x, y, r, fill)
        solid(core, a)
        canvas.drawCircle(x, y, r * 0.45f, fill)
    }

    /** Batang headset bebas dari [a] ke [b] dengan titik lengkung [c] (koordinat overlay). */
    fun rod(canvas: Canvas, a: PointF, c: PointF, b: PointF, width: Float, color: Int) {
        stroke(headsetColor(color), 1f, width)
        path.reset()
        path.moveTo(a.x, a.y)
        path.quadTo(c.x, c.y, b.x, b.y)
        canvas.drawPath(path, line)
    }

    /** Butir keringat kecil saat maskot mengerahkan tenaga. */
    fun drop(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float) {
        if (alpha <= 0f) return
        solid(headsetColor(color), alpha)
        path.reset()
        path.moveTo(x, y - r * 2.2f)
        path.quadTo(x + r * 1.3f, y, x, y + r)
        path.quadTo(x - r * 1.3f, y, x, y - r * 2.2f)
        canvas.drawPath(path, fill)
    }

    /** Cincin ketukan yang membesar di sekeliling tombol. */
    fun tapRing(
        canvas: Canvas, x: Float, y: Float, halfW: Float, halfH: Float,
        width: Float, color: Int, alpha: Float
    ) {
        if (alpha <= 0f) return
        stroke(headsetColor(color), alpha, width)
        rect.set(x - halfW, y - halfH, x + halfW, y + halfH)
        canvas.drawRoundRect(rect, halfH, halfH, line)
    }

    /**
     * Badan terpecah menjadi serpihan. [spread] 0 = utuh, 1 = sudah melayang dan pudar;
     * dijalankan terbalik untuk menyusun ulang.
     */
    fun fragments(canvas: Canvas, cx: Float, cy: Float, size: Float, spread: Float, color: Int) {
        if (spread >= 1f) return
        solid(color, 1f - spread * spread)
        for (i in 0 until 16) {
            val col = i % 4 - 1.5f
            val row = i / 4 - 1.5f
            val jitter = sin(i * 12.9f)
            val x = cx + col * size * 0.2f + (col * 0.5f + jitter * 0.6f) * size * spread
            val y = cy + row * size * 0.19f - (0.7f + abs(sin(i * 4.7f))) * size * spread
            val r = size * 0.1f * (1f - spread * 0.6f)
            canvas.save()
            canvas.rotate(jitter * 180f * spread, x, y)
            rect.set(x - r, y - r, x + r, y + r)
            canvas.drawRoundRect(rect, r * 0.4f, r * 0.4f, fill)
            canvas.restore()
        }
    }

    /** Retakan tipis dan pecahan kecil di tepi kanan, menyebar ke kiri. */
    fun impact(canvas: Canvas, x: Float, y: Float, size: Float, progress: Float, color: Int) {
        if (progress <= 0f || progress >= 1f) return
        val grow = (progress * 4f).coerceAtMost(1f)
        stroke(headsetColor(color), (1f - progress) * 1.6f, size * 0.035f)
        for (i in 0 until 6) {
            val angle = PI.toFloat() * (0.55f + i * 0.18f)
            val length = size * (0.8f + 0.5f * abs(sin(i * 7.3f))) * grow
            path.reset()
            path.moveTo(x, y)
            path.lineTo(x + cos(angle + 0.18f) * length * 0.5f, y + sin(angle + 0.18f) * length * 0.5f)
            path.lineTo(x + cos(angle - 0.06f) * length, y + sin(angle - 0.06f) * length)
            canvas.drawPath(path, line)
        }
        solid(color, 1f - progress)
        for (i in 0 until 10) {
            val angle = PI.toFloat() * (0.6f + i * 0.085f)
            val far = size * (0.6f + abs(sin(i * 3.1f))) * progress * 1.6f
            canvas.drawCircle(x + cos(angle) * far,
                y + sin(angle) * far + size * 1.4f * progress * progress,
                size * 0.055f * (1f - progress * 0.5f), fill)
        }
    }

    /** Kilau empat sudut. */
    fun sparkle(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float) {
        if (alpha <= 0f) return
        solid(headsetColor(color), alpha)
        path.reset()
        path.moveTo(x, y - r)
        path.quadTo(x, y, x + r, y)
        path.quadTo(x, y, x, y + r)
        path.quadTo(x, y, x - r, y)
        path.quadTo(x, y, x, y - r)
        canvas.drawPath(path, fill)
    }
}