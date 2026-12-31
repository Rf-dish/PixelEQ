package com.pixeleq.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

// ================= TUNING VISUALIZER =================
// Getaran
private const val JITTER_MAX_DP = 2.5f        // simpangan getar pada bar penuh; 0 = tanpa getar
private const val JITTER_HZ = 13f             // kecepatan getar; di atas ~20 Hz tampak acak di 60 fps

// Kecepatan naik/turun (ms; makin besar makin lambat)
private const val ATTACK_MS = 35f
private const val RELEASE_MS = 220f           // turun normal
private const val SUSTAIN_RELEASE_MS = 650f   // turun saat bar "menahan"

// Deteksi nada panjang
private const val SUSTAIN_MIN_LEVEL = 0.45f   // tinggi minimal (0..1) agar dihitung
private const val SUSTAIN_TOLERANCE = 0.18f   // perubahan antar-frame yang masih dianggap stabil
private const val SUSTAIN_DELAY_MS = 200f     // stabil selama ini sebelum mulai menahan
private const val SUSTAIN_RAMP_MS = 250f      // lalu efeknya menguat bertahap
private const val TALL_LEVEL = 0.65f          // bar setinggi ini ikut sedikit menahan
private const val TALL_HOLD = 0.5f            // porsi efek untuk bar tinggi yang belum stabil

// Bentuk spektrum
private const val MIN_HZ = 80f
private const val MAX_HZ = 10000f
private const val RANGE_DB = 24f              // rentang dB yang terlihat; kecil = lebih dramatis
private const val CONTRAST = 1.7f             // >1 menekan bar lemah agar puncak menonjol
private const val PEAK_EMPHASIS = 0.6f        // penajaman puncak terhadap bar tetangga; 0 = mati
private const val TREBLE_TILT_DB = 10f        // angkatan treble yang secara alami lebih lemah
private const val MIN_CEILING_DB = 30f        // batas auto-gain agar bagian pelan tidak meledak
private const val CEILING_FALL_MS = 2000f     // secepat apa auto-gain menyesuaikan bagian pelan
private const val SILENCE_DB = 9f             // di bawah ini dianggap hening
private const val STALE_MS = 700L             // tanpa FFT selama ini = hening
// =====================================================

private const val BARS = 20

/**
 * Energi rata-rata (dB) pada rentang frekuensi dari FFT Visualizer
 * [Re0, Re(n/2), Re1, Im1, ...]. Minimal satu bin dibaca.
 */
fun bandDb(fft: ByteArray, rateMilliHz: Int, loHz: Float, hiHz: Float): Float {
    val binHz = rateMilliHz / 1000f / fft.size
    if (binHz <= 0f || fft.size < 4) return 0f
    val last = fft.size / 2 - 1
    val from = (loHz / binHz).toInt().coerceIn(1, last)
    val to = (hiHz / binHz).toInt().coerceIn(from + 1, last + 1)
    var power = 0f
    for (k in from until to) power += binPower(fft, k)
    return 10f * log10(power / (to - from) + 1f)
}

private fun binPower(fft: ByteArray, k: Int): Float {
    val re = fft[2 * k].toFloat()
    val im = fft[2 * k + 1].toFloat()
    return re * re + im * im
}

/**
 * Puncak (dB) pada satu bar. Rata-rata akan mengencerkan nada tunggal pada bar
 * treble yang lebar. Bar bass yang lebih sempit dari satu bin diinterpolasi
 * agar bar bersebelahan tidak kembar.
 */
private fun peakDb(fft: ByteArray, binHz: Float, loHz: Float, hiHz: Float): Float {
    val last = fft.size / 2 - 1
    val lo = loHz / binHz
    val hi = hiHz / binHz
    var power = 0f
    if (hi - lo < 1f) {
        val center = ((lo + hi) / 2f).coerceIn(1f, last.toFloat())
        val k = center.toInt()
        val frac = center - k
        power = binPower(fft, k) * (1f - frac) + binPower(fft, minOf(k + 1, last)) * frac
    } else {
        val from = ceil(lo).toInt().coerceIn(1, last)
        val to = floor(hi).toInt().coerceIn(from, last)
        for (k in from..to) power = maxOf(power, binPower(fft, k))
    }
    return 10f * log10(power + 1f)
}

/** Bar spektrum kecil: naik sigap, turun perlahan, menahan dan bergetar pada nada panjang. */
class MiniVisualizerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    val defaultColor = MaterialColors.getColor(
        this, androidx.appcompat.R.attr.colorPrimary, Color.GRAY
    )
    var color = defaultColor
        set(v) {
            field = v
            paint.color = v
            invalidate()
        }

    /** Gelombang buatan untuk intro; data FFT asli tidak diubah. */
    var simulating = false
        set(v) {
            if (field == v) return
            field = v
            postInvalidateOnAnimation()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = defaultColor }
    private val jitterPx = JITTER_MAX_DP * resources.displayMetrics.density
    // batas frekuensi tiap bar, pembagian logaritmik
    private val edges = FloatArray(BARS + 1) { MIN_HZ * (MAX_HZ / MIN_HZ).pow(it.toFloat() / BARS) }
    private val db = FloatArray(BARS)
    private val target = FloatArray(BARS)
    private val level = FloatArray(BARS)
    private val stableMs = FloatArray(BARS)
    private var ceiling = MIN_CEILING_DB
    // efek trampolin dari maskot: tekanan (px, positif = turun) dan tinggi topang (0..1)
    private val press = FloatArray(BARS)
    private val support = FloatArray(BARS)
    private val jitter = FloatArray(BARS) // getaran frame terakhir, agar getBarTopY sama persis
    private var updatedAt = 0L
    private var drawnAt = 0L

    fun submit(fft: ByteArray, rateMilliHz: Int) {
        val binHz = rateMilliHz / 1000f / fft.size
        if (binHz <= 0f || fft.size < 4) return
        var loudest = 0f
        for (i in 0 until BARS) {
            db[i] = peakDb(fft, binHz, edges[i], edges[i + 1])
            loudest = maxOf(loudest, db[i])
        }
        if (loudest < SILENCE_DB) return rest()

        val now = SystemClock.uptimeMillis()
        val dt = if (updatedAt == 0L) 0f else (now - updatedAt).coerceIn(0L, 300L).toFloat()
        updatedAt = now

        var top = 0f
        for (i in 0 until BARS) top = maxOf(top, db[i] + TREBLE_TILT_DB * i / BARS)
        // auto-gain: naik seketika, turun pelan
        ceiling = if (top > ceiling) top else ceiling + (top - ceiling) * ease(dt, CEILING_FALL_MS)
        ceiling = maxOf(ceiling, MIN_CEILING_DB)

        for (i in 0 until BARS) {
            var around = 0f
            var count = 0
            for (j in maxOf(0, i - 2)..minOf(BARS - 1, i + 2)) {
                if (j != i) {
                    around += db[j]
                    count++
                }
            }
            val sharpened = db[i] + TREBLE_TILT_DB * i / BARS + (db[i] - around / count) * PEAK_EMPHASIS
            val next = if (db[i] < SILENCE_DB) 0f
            else ((sharpened - ceiling + RANGE_DB) / RANGE_DB).coerceIn(0f, 1f).pow(CONTRAST)

            val stable = next >= SUSTAIN_MIN_LEVEL && abs(next - target[i]) <= SUSTAIN_TOLERANCE
            stableMs[i] = if (stable) minOf(stableMs[i] + dt, SUSTAIN_DELAY_MS + SUSTAIN_RAMP_MS) else 0f
            target[i] = next
        }
        postInvalidateOnAnimation()
    }

    /** Hanya dibaca (intro): true bila sedang menerima FFT bersuara. */
    val hasSignal: Boolean
        get() = updatedAt != 0L && SystemClock.uptimeMillis() - updatedAt <= STALE_MS

    /** Hanya dibaca (intro): posisi y puncak bar di bawah [x], koordinat view ini. */
    fun barTopAt(x: Float): Float {
        val usableWidth = (width - paddingLeft - paddingRight).toFloat()
        val usableHeight = (height - paddingTop - paddingBottom).toFloat()
        if (usableWidth <= 0f || usableHeight <= 0f) return 0f
        val slot = usableWidth / BARS
        val i = ((x - paddingLeft) / slot).toInt().coerceIn(0, BARS - 1)
        val h = (level[i] * (usableHeight - jitterPx)).coerceAtLeast(minOf(slot * 0.5f, usableHeight))
        return paddingTop + usableHeight - h
    }

    val barCount get() = BARS

    /** Tengah bar ke-[index], koordinat view ini. */
    fun getBarCenterX(index: Int): Float =
        paddingLeft + (width - paddingLeft - paddingRight).toFloat() / BARS * (index + 0.5f)

    /** Puncak bar ke-[index] persis seperti yang digambar, koordinat view ini. */
    fun getBarTopY(index: Int): Float = height - paddingBottom - barHeight(index)

    /** Makin besar makin cocok jadi pijakan: bar yang tinggi dan sedang stabil. */
    fun barSteadiness(index: Int): Float =
        level[index] + 0.5f * stableMs[index] / (SUSTAIN_DELAY_MS + SUSTAIN_RAMP_MS)

    /**
     * Menekan bar ke-[index] sejauh [pressPx] (negatif = membal naik) dan menopangnya
     * minimal setinggi [supportLevel] agar tekanannya terlihat walau musik sedang pelan.
     */
    fun setBarPress(index: Int, pressPx: Float, supportLevel: Float) {
        press[index] = pressPx
        support[index] = supportLevel
        postInvalidateOnAnimation()
    }

    fun releaseBars() {
        press.fill(0f)
        support.fill(0f)
        postInvalidateOnAnimation()
    }

    private fun barHeight(i: Int): Float {
        val usable = (height - paddingTop - paddingBottom).toFloat()
        val dot = minOf((width - paddingLeft - paddingRight).toFloat() / BARS * 0.5f, usable)
        val travel = usable - jitterPx // sisakan ruang agar getaran tidak terpotong
        val own = maxOf(level[i] * travel + jitter[i], support[i] * travel)
        return (own - press[i]).coerceIn(dot, maxOf(dot, usable)) // diam = titik bulat
    }

    /** Audio hening/pause: getaran langsung berhenti, bar turun jadi titik. */
    fun rest() {
        updatedAt = 0L
        target.fill(0f)
        stableMs.fill(0f)
        ceiling = MIN_CEILING_DB
        postInvalidateOnAnimation()
    }

    /** Layar tidak terlihat: hentikan dan ratakan. */
    fun stop() {
        rest()
        drawnAt = 0L
        level.fill(0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (drawnAt == 0L) 16f else (now - drawnAt).coerceIn(0L, 50L).toFloat()
        drawnAt = now

        val width = (width - paddingLeft - paddingRight).toFloat()
        val height = (height - paddingTop - paddingBottom).toFloat()
        if (width <= 0f || height <= 0f) return
        val slot = width / BARS
        val bar = slot * 0.5f
        val bottom = paddingTop + height

        val playing = updatedAt != 0L && now - updatedAt <= STALE_MS
        val rise = ease(dt, ATTACK_MS)
        val phase = (now % 100_000L) * (2.0 * PI * JITTER_HZ / 1000.0)
        var moving = false
        for (i in 0 until BARS) {
            val goal = when {
                simulating -> demoLevel(i, now)
                playing -> target[i]
                else -> 0f
            }
            val sustain = ((stableMs[i] - SUSTAIN_DELAY_MS) / SUSTAIN_RAMP_MS).coerceIn(0f, 1f)
            val tall = ((level[i] - TALL_LEVEL) / (1f - TALL_LEVEL)).coerceIn(0f, 1f) * TALL_HOLD
            val hold = if (playing && goal > 0f) maxOf(sustain, tall) else 0f
            val speed = if (goal > level[i]) rise
            else ease(dt, RELEASE_MS + (SUSTAIN_RELEASE_MS - RELEASE_MS) * hold)
            level[i] += (goal - level[i]) * speed
            if (goal == 0f && level[i] < 0.005f) level[i] = 0f
            if (level[i] > 0f || goal > 0f) moving = true

            // fase berbeda tiap bar agar tidak bergetar serempak
            jitter[i] = sin(phase + i * 1.9).toFloat() * jitterPx * level[i] * hold
            val h = barHeight(i)
            val x = paddingLeft + slot * i + (slot - bar) / 2f
            canvas.drawRoundRect(x, bottom - h, x + bar, bottom, bar / 2f, bar / 2f, paint)
        }
        // setelah semua rata, animasi berhenti total
        if (moving) postInvalidateOnAnimation() else drawnAt = 0L
    }

    private fun demoLevel(i: Int, now: Long): Float {
        val ms = (now % 100_000L).toFloat()
        val beat = abs(sin(ms * 0.0065f + i * 0.55f))
        val swell = 0.65f + 0.35f * sin(ms * 0.0023f + i * 0.21f)
        return 0.15f + 0.75f * beat * swell
    }

    private fun ease(dt: Float, tau: Float) = 1f - exp(-dt / tau)
}