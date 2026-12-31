package com.pixeleq.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import kotlin.math.sin

const val PRE_CUE_MS = 1200L
private const val TAIL_MS = 800L
private const val ARROW_LEAD_MS = 80L     // panah mulai sedikit sebelum katanya
private const val CHEVRON_MS = 450L       // umur satu chevron
private const val CHEVRON_STAGGER_MS = 35L
private const val ARROW_MS = CHEVRON_MS + 2 * CHEVRON_STAGGER_MS // total 520 ms
private const val CHEVRON_GAP = 18f
private const val ARROW_TRAVEL = 40f
private const val CUPID_PRE_MS = 1200L    // busur muncul sebelum kata kunci
private const val CUPID_FLIGHT_MS = 450L  // bagian akhir pre-cue: panah terbang, kamera mengikuti
private const val CUPID_RISE_MS = 360L
private const val CUPID_FALL_MS = 840L
private const val CUPID_JUMP = 40f        // tinggi loncatan
private const val CUPID_DROP = 14f        // titik akhir turun, di bawah posisi awal

enum class Arrow { NONE, UP, DOWN }

/** Satu baris berkata kunci. [start] = awal baris, [shots] = waktu tiap kata dinyanyikan. */
class KineticCue(
    val start: Long, val shots: LongArray, val boom: Boolean,
    val arrow: Arrow = Arrow.NONE, val cupid: Boolean = false
) {
    val end get() = shots.last() + when {
        cupid -> CUPID_RISE_MS + CUPID_FALL_MS
        arrow != Arrow.NONE -> ARROW_MS - ARROW_LEAD_MS
        else -> TAIL_MS
    }

    /** Efek utamanya sedang berjalan. Panah hanya "hidup" selama animasinya, tidak di jeda antar kata. */
    fun live(t: Long): Boolean {
        if (cupid) return t >= shots[0] - CUPID_FLIGHT_MS && t < end
        if (arrow == Arrow.NONE) return t >= shots[0] && t < end
        for (shot in shots) if (t >= shot - ARROW_LEAD_MS && t < shot - ARROW_LEAD_MS + ARROW_MS) return true
        return false
    }

    /** Tahap persiapan; panah tidak punya pre-cue agar tidak menahan rakitan pistol berikutnya. */
    fun preparing(t: Long): Boolean {
        if (arrow != Arrow.NONE) return false
        val from = if (cupid) shots[0] - CUPID_PRE_MS else start - PRE_CUE_MS
        return t >= from && t < end
    }
}

/** M1911, gelombang kejut, panah chevron, dan panah Cupid. Ruang gambar 200x130, moncong ke kanan. Tanpa alokasi saat menggambar. */
class KineticPainter {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val steel = Color.parseColor("#4A4E54")
    private val shine = Color.parseColor("#6C727A")
    private val charcoal = Color.parseColor("#2C2F33")
    private val wood = Color.parseColor("#5C3A21")
    private val flame = Color.parseColor("#FFD54F")

    private fun shape(vararg p: Float) = Path().apply {
        moveTo(p[0], p[1])
        for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
        close()
    }

    private val magazine = shape(46f, 70f, 70f, 70f, 56f, 125f, 32f, 125f)
    private val plate = shape(29f, 123f, 60f, 123f, 58f, 131f, 27f, 131f)
    private val barrel = shape(100f, 29f, 186f, 29f, 186f, 41f, 100f, 41f)
    private val frame = shape(22f, 48f, 168f, 48f, 168f, 61f, 112f, 63f, 80f, 63f, 62f, 123f,
        28f, 123f, 42f, 70f, 36f, 58f, 18f, 52f)
    private val hammer = shape(22f, 48f, 11f, 34f, 17f, 30f, 28f, 46f)
    private val guard = Path().apply {
        moveTo(110f, 62f)
        cubicTo(108f, 82f, 96f, 82f, 74f, 79f)
    }
    private val trigger = shape(86f, 62f, 94f, 62f, 91f, 68f, 93f, 75f, 87f, 75f, 84f, 68f)
    private val grip = shape(47f, 67f, 74f, 67f, 59f, 117f, 34f, 117f)
    private val slide = shape(20f, 24f, 172f, 24f, 178f, 29f, 178f, 49f, 20f, 49f)
    private val sights = Path().apply {
        addRect(24f, 18f, 34f, 24f, Path.Direction.CW)
        addRect(164f, 19f, 170f, 24f, Path.Direction.CW)
    }
    private val flash = shape(186f, 35f, 204f, 24f, 202f, 31f, 230f, 35f, 202f, 39f, 204f, 46f)

    private val arrowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val skyBlue = Color.parseColor("#4FC3F7")
    private val coral = Color.parseColor("#FF8A65")
    // berpusat di (0, 0), ujung ke atas; DOWN memakai cerminannya
    private val chevron = Path().apply {
        moveTo(-18f, 7f)
        lineTo(0f, -7f)
        lineTo(18f, 7f)
    }
    private val lift = DecelerateInterpolator(1.5f)
    private val gravity = AccelerateInterpolator(1.3f)

    private val cupidFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cupidStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val gold = Color.parseColor("#FFD54F")
    private val deepGold = Color.parseColor("#E6B800")
    private val pink = Color.parseColor("#FF4D79")
    // pusat pegangan di (0, 0), melengkung ke kanan
    private val bow = Path().apply {
        moveTo(-10f, -40f)
        cubicTo(14f, -30f, 14f, -10f, 4f, 0f)
        cubicTo(14f, 10f, 14f, 30f, -10f, 40f)
    }
    private val heart = Path().apply {
        moveTo(0f, 24f)
        cubicTo(-10f, 16f, -30f, 4f, -30f, -10f)
        cubicTo(-30f, -22f, -21f, -28f, -13f, -28f)
        cubicTo(-6f, -28f, -2f, -23f, 0f, -18f)
        cubicTo(2f, -23f, 6f, -28f, 13f, -28f)
        cubicTo(21f, -28f, 30f, -22f, 30f, -10f)
        cubicTo(30f, 4f, 10f, 16f, 0f, 24f)
        close()
    }
    private val glint = Path().apply {
        moveTo(-22f, -10f)
        cubicTo(-22f, -18f, -17f, -22f, -11f, -21f)
    }
    // ujung panah di (0, 0), ekor di x = -100 (cukup panjang agar bulunya terlihat di kiri hati)
    private val arrowHead = shape(0f, 0f, -15f, -8f, -11f, 0f, -15f, 8f)
    private val fletching = Path().apply {
        addPath(shape(-100f, 0f, -110f, -9f, -98f, -9f, -88f, 0f))
        addPath(shape(-100f, 0f, -110f, 9f, -98f, 9f, -88f, 0f))
    }
    private val smooth = AccelerateDecelerateInterpolator()

    private var layerAlpha = 1f

    private fun ease(x: Float): Float {
        val r = 1f - x.coerceIn(0f, 1f)
        return 1f - r * r * r
    }

    private fun paint(canvas: Canvas, path: Path, color: Int) {
        fill.color = color
        fill.alpha = (255 * layerAlpha).toInt()
        canvas.drawPath(path, fill)
    }

    /** Geser masuk satu lapisan; harus diikuti canvas.restore(). */
    private fun enter(canvas: Canvas, assembly: Float, delay: Float, dx: Float, dy: Float) {
        val p = ease((assembly - delay) / 0.5f)
        layerAlpha = p
        canvas.save()
        canvas.translate(dx * (1f - p), dy * (1f - p))
    }

    private fun line(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float,
                     color: Int, width: Float, alpha: Float) {
        stroke.color = color
        stroke.strokeWidth = width
        stroke.alpha = (255 * alpha).toInt()
        canvas.drawLine(x1, y1, x2, y2, stroke)
    }

    /** Waktu sejak tembakan terakhir yang sudah lewat, atau -1. */
    private fun age(cue: KineticCue, t: Long): Float {
        for (i in cue.shots.indices.reversed()) if (cue.shots[i] <= t) return (t - cue.shots[i]).toFloat()
        return -1f
    }

    /** Getaran horizontal untuk teks lirik, dalam dp. */
    fun shake(cue: KineticCue, t: Long): Float {
        if (cue.arrow != Arrow.NONE || cue.cupid) return 0f // panah tidak menggetarkan teks
        val age = age(cue, t)
        if (age < 0f || age > 240f) return 0f
        return sin(age * 0.11f) * (1f - age / 240f) * if (cue.boom) 5f else 2.5f
    }

    fun draw(canvas: Canvas, cue: KineticCue, t: Long, cx: Float, cy: Float, unit: Float, alpha: Float) {
        if (cue.cupid) {
            cupid(canvas, cue, t, cx, cy, unit, alpha)
            return
        }
        if (cue.arrow != Arrow.NONE) {
            arrows(canvas, cue, t, cx, cy, unit, alpha)
            return
        }
        if (t < cue.start - PRE_CUE_MS || t >= cue.end) return
        val fade = alpha * ((cue.end - t) / 350f).coerceIn(0f, 1f)
        if (fade <= 0f) return
        val age = age(cue, t)
        // rakitan selesai sedikit sebelum baris mulai, atau tepat saat tembakan pertama
        val ready = minOf(cue.start - 100L, cue.shots[0])
        val from = cue.start - PRE_CUE_MS
        val assembly = ((t - from).toFloat() / (ready - from).coerceAtLeast(1L)).coerceIn(0f, 1f)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(unit, unit)
        canvas.translate(-100f, -70f)
        // lapisan offscreen mahal di 120 Hz: hanya dipakai saat memudar
        val layer = if (fade < 1f) canvas.saveLayerAlpha(-90f, -50f, 300f, 210f, (255 * fade).toInt())
            else canvas.save()
        if (cue.boom) boom(canvas, assembly, age) else pistol(canvas, assembly, age)
        canvas.restoreToCount(layer)
        canvas.restore()
    }

    /** Tiga chevron meluncur; yang paling depan searah gerak berangkat lebih dulu. */
    private fun arrows(canvas: Canvas, cue: KineticCue, t: Long, cx: Float, cy: Float, unit: Float, alpha: Float) {
        var age = -1L
        for (i in cue.shots.indices.reversed()) {
            val since = t - (cue.shots[i] - ARROW_LEAD_MS)
            if (since >= 0L) {
                age = since
                break
            }
        }
        if (age < 0L || age >= ARROW_MS) return
        val up = cue.arrow == Arrow.UP
        val sign = if (up) -1f else 1f // arah gerak pada sumbu y
        arrowStroke.color = if (up) skyBlue else coral
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(unit, unit)
        for (i in 0..2) { // i = 0 paling depan
            val p = (age - i * CHEVRON_STAGGER_MS).toFloat() / CHEVRON_MS
            if (p <= 0f || p >= 1f) continue
            val moved = if (up) lift.getInterpolation(p) else gravity.getInterpolation(p)
            val fadeIn = (p / 0.15f).coerceAtMost(1f)
            val fadeOut = ((1f - p) / 0.4f).coerceAtMost(1f)
            arrowStroke.alpha = (255 * alpha * fadeIn * fadeOut).toInt()
            val y = sign * ((1 - i) * CHEVRON_GAP + (moved - 0.5f) * ARROW_TRAVEL)
            canvas.save()
            canvas.translate(0f, y)
            if (!up) canvas.scale(1f, -1f)
            canvas.drawPath(chevron, arrowStroke)
            canvas.restore()
        }
        canvas.restore()
    }

    private fun tint(paint: Paint, color: Int, alpha: Float) {
        paint.color = color
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
    }

    private fun segment(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float,
                        color: Int, width: Float, alpha: Float) {
        tint(cupidStroke, color, alpha)
        cupidStroke.strokeWidth = width
        canvas.drawLine(x1, y1, x2, y2, cupidStroke)
    }

    /**
     * Tarik busur -> terbang (kamera mengikuti) -> menancap -> naik lalu turun.
     * Koordinat dunia: x = 0 adalah tengah layar awal, hati menunggu di luar tepi kanan.
     */
    private fun cupid(canvas: Canvas, cue: KineticCue, t: Long, cx: Float, cy: Float, unit: Float, alpha: Float) {
        val age = (t - cue.shots[0]).toFloat() // negatif = sebelum kata kunci
        if (age < -CUPID_PRE_MS || t >= cue.end) return
        val screen = canvas.width / unit
        val bowX = -0.22f * screen
        val heartX = 0.85f * screen
        val sinceRelease = age + CUPID_FLIGHT_MS
        val flight = (sinceRelease / CUPID_FLIGHT_MS).coerceIn(0f, 1f)
        val camera = heartX * flight * flight * (3f - 2f * flight)
        val intro = ((age + CUPID_PRE_MS) / 150f).coerceAtMost(1f) * alpha

        // loncat dan turun: hati beserta panah bergerak bersama
        var jump = 0f
        var out = 1f
        if (age > 0f) {
            if (age < CUPID_RISE_MS) {
                jump = -CUPID_JUMP * lift.getInterpolation(age / CUPID_RISE_MS)
            } else {
                val q = ((age - CUPID_RISE_MS) / CUPID_FALL_MS).coerceIn(0f, 1f)
                jump = -CUPID_JUMP + (CUPID_JUMP + CUPID_DROP) * smooth.getInterpolation(q)
                out = 1f - smooth.getInterpolation(((q - 0.3f) / 0.7f).coerceIn(0f, 1f))
            }
        }
        val a = intro * out

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(unit, unit)
        canvas.translate(-camera, 0f)

        // busur: tertinggal di kiri saat kamera bergerak
        val drawTime = CUPID_PRE_MS - CUPID_FLIGHT_MS
        val pull = ease((age + CUPID_PRE_MS) / (drawTime * 0.85f))
        val nock = if (sinceRelease < 0f) -10f - 30f * pull else {
            val snap = (1f - sinceRelease / 220f).coerceAtLeast(0f)
            -10f + sin(sinceRelease * 0.09f) * 7f * snap
        }
        val bowAlpha = intro * (1f - ((flight - 0.7f) / 0.3f).coerceIn(0f, 1f))
        if (bowAlpha > 0f) {
            canvas.save()
            canvas.translate(bowX, 0f)
            segment(canvas, -10f, -40f, nock, 0f, Color.WHITE, 1.8f, bowAlpha)
            segment(canvas, nock, 0f, -10f, 40f, Color.WHITE, 1.8f, bowAlpha)
            tint(cupidStroke, deepGold, bowAlpha)
            cupidStroke.strokeWidth = 7f
            canvas.drawPath(bow, cupidStroke)
            tint(cupidStroke, gold, bowAlpha)
            cupidStroke.strokeWidth = 3f
            canvas.drawPath(bow, cupidStroke)
            canvas.restore()
        }

        // panah digambar sebelum hati agar bagian tengahnya tampak tertancap di dalam
        val from = bowX + if (sinceRelease < 0f) nock + 100f else 60f
        val tip = from + (heartX + 44f - from) * flight
        canvas.save()
        canvas.translate(tip, jump)
        if (flight > 0f && flight < 1f) {
            segment(canvas, -180f, 0f, -118f, 0f, Color.WHITE, 2f, 0.7f * a)
            segment(canvas, -155f, -10f, -116f, -10f, Color.WHITE, 1.5f, 0.45f * a)
            segment(canvas, -148f, 10f, -116f, 10f, Color.WHITE, 1.5f, 0.45f * a)
        }
        segment(canvas, -100f, 0f, -11f, 0f, gold, 3.5f, a)
        tint(cupidFill, pink, a)
        canvas.drawPath(fletching, cupidFill)
        canvas.drawPath(arrowHead, cupidFill)
        canvas.restore()

        canvas.save()
        canvas.translate(heartX, jump)
        // "jleb": denyut singkat tanpa menahan gerakan naik
        val pulse = if (age in 0f..180f) 1f + 0.22f * sin(age / 180f * Math.PI.toFloat()) else 1f
        canvas.scale(pulse, pulse)
        tint(cupidFill, pink, a)
        canvas.drawPath(heart, cupidFill)
        tint(cupidStroke, Color.WHITE, 0.85f * a)
        cupidStroke.strokeWidth = 3.5f
        canvas.drawPath(glint, cupidStroke)
        if (age in 0f..220f) { // kilau benturan
            val p = age / 220f
            val near = 36f + 14f * p
            val far = near + 12f * (1f - p)
            for (side in -1..1 step 2) for (row in -1..1 step 2) {
                segment(canvas, side * near * 0.75f, row * near * 0.65f,
                    side * far * 0.75f, row * far * 0.65f, Color.WHITE, 2.5f, (1f - p) * a)
            }
        }
        canvas.restore()
        canvas.restore()
    }

    private fun boom(canvas: Canvas, assembly: Float, age: Float) {
        stroke.style = Paint.Style.STROKE
        if (age < 0f) { // cincin mengumpul sebelum meledak
            stroke.color = flame
            stroke.strokeWidth = 3f
            stroke.alpha = (200 * assembly).toInt()
            canvas.drawCircle(100f, 70f, 8f + 50f * (1f - assembly), stroke)
            return
        }
        for (ring in 0..1) {
            val p = ((age - ring * 110f) / 550f).coerceIn(0f, 1f)
            if (p <= 0f || p >= 1f) continue
            stroke.color = if (ring == 0) flame else Color.WHITE
            stroke.strokeWidth = 10f * (1f - p) + 1f
            stroke.alpha = (255 * (1f - p)).toInt()
            canvas.drawCircle(100f, 70f, 10f + 110f * ease(p), stroke)
        }
    }

    private fun pistol(canvas: Canvas, assembly: Float, age: Float) {
        val kick = when {
            age < 0f -> 0f
            age < 45f -> age / 45f
            else -> 1f - ease((age - 45f) / 260f)
        }
        val back = when {
            age < 0f -> 0f
            age < 35f -> age / 35f
            else -> (1f - (age - 35f) / 140f).coerceAtLeast(0f)
        }
        canvas.save()
        canvas.translate(-12f * kick, 0f)
        canvas.rotate(-11f * kick, 45f, 90f)

        enter(canvas, assembly, 0.1f, -8f, 70f)
        paint(canvas, magazine, shine)
        paint(canvas, plate, steel)
        canvas.restore()

        enter(canvas, assembly, 0.2f, 90f, 0f)
        paint(canvas, barrel, shine)
        canvas.restore()

        enter(canvas, assembly, 0f, 0f, 24f)
        paint(canvas, frame, charcoal)
        paint(canvas, hammer, steel)
        line(canvas, 110f, 62f, 110f, 62f, charcoal, 5f, layerAlpha)
        stroke.strokeWidth = 4f
        canvas.drawPath(guard, stroke)
        canvas.restore()

        enter(canvas, assembly, 0.3f, -65f, 12f)
        paint(canvas, grip, wood)
        fill.color = shine
        fill.alpha = (255 * layerAlpha).toInt()
        canvas.drawCircle(58f, 75f, 3f, fill)
        canvas.drawCircle(47f, 108f, 3f, fill)
        canvas.restore()

        enter(canvas, assembly, 0.4f, 30f, 55f)
        paint(canvas, trigger, charcoal)
        canvas.restore()

        enter(canvas, assembly, 0.5f, -75f, -48f)
        canvas.translate(-22f * back, 0f)
        paint(canvas, slide, steel)
        paint(canvas, sights, steel)
        line(canvas, 54f, 28f, 172f, 28f, shine, 3f, layerAlpha)
        line(canvas, 92f, 35f, 126f, 35f, charcoal, 8f, layerAlpha)
        for (i in 0..4) line(canvas, 29f + i * 5f, 30f, 27f + i * 5f, 45f, charcoal, 2f, layerAlpha)
        canvas.restore()

        layerAlpha = 1f
        if (age in 0f..120f) {
            paint(canvas, flash, flame)
            canvas.save()
            canvas.scale(0.55f, 0.55f, 188f, 35f)
            paint(canvas, flash, Color.WHITE)
            canvas.restore()
        }
        if (age in 0f..190f) {
            val x = 205f + age * 0.3f
            val a = 1f - age / 190f
            line(canvas, x, 35f, x + 34f, 35f, Color.WHITE, 2.5f, a)
            line(canvas, x - 8f, 22f, x + 14f, 15f, flame, 2f, a)
            line(canvas, x - 8f, 48f, x + 14f, 55f, flame, 2f, a)
        }
        canvas.restore()
    }
}