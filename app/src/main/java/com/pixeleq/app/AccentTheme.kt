package com.pixeleq.app

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.SystemClock
import android.util.TypedValue
import android.view.animation.LinearInterpolator
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.slider.Slider
import kotlin.math.abs
import kotlin.math.exp

private const val CROSSFADE_MS = 1500L
private const val MOOD_MS = 500L
private const val MAX_HUE_SHIFT = 13f // derajat
private const val BREATH_SATURATION = 0.2f // porsi tambahan, abu-abu tetap abu-abu
private const val BREATH_LIGHTNESS = 0.07f
private const val WARM_HUE = 30f     // jingga
private const val COOL_HUE = 210f    // biru

/** Warna paksa suasana untuk bagian yang mewarnai dirinya sendiri (mini player). */
data class MoodSkin(val card: Int, val content: Int, val accent: Int)

/** Dipasang sebagai tag pada view di dalam subtree yang dilewati [AccentTheme]. */
interface MoodSkinnable {
    /** null = kembali ke warna normal. */
    fun applyMoodSkin(skin: MoodSkin?)
}

/**
 * Membaca FFT menjadi [warmth] -1 (treble) .. 1 (bass) dan [breath] 0..1
 * (bass menghentak), relatif terhadap rata-rata sekitar 6 detik terakhir.
 */
class MoodMeter {
    var warmth = 0f
        private set
    var breath = 0f
        private set
    private var tiltBase = 0f
    private var bassBase = 0f
    private var last = 0L

    fun reset() {
        warmth = 0f
        breath = 0f
        last = 0L
    }

    fun update(fft: ByteArray, rateMilliHz: Int, nowMs: Long) {
        val bass = bandDb(fft, rateMilliHz, 40f, 250f)
        val treble = bandDb(fft, rateMilliHz, 2500f, 12000f)
        if (bass < 3f && treble < 3f) return reset() // hening
        val tilt = bass - treble
        val dt = if (last == 0L) 0f else (nowMs - last).coerceIn(0L, 1000L).toFloat()
        if (last == 0L) {
            tiltBase = tilt
            bassBase = bass
        }
        last = nowMs
        tiltBase += (tilt - tiltBase) * ease(dt, 6000f)
        bassBase += (bass - bassBase) * ease(dt, 6000f)
        val wantWarmth = ((tilt - tiltBase) / 6f).coerceIn(-1f, 1f)
        val wantBreath = ((bass - bassBase) / 5f).coerceIn(0f, 1f)
        warmth += (wantWarmth - warmth) * ease(dt, 400f)
        breath += (wantBreath - breath) * ease(dt, if (wantBreath > breath) 200f else 900f)
    }

    private fun ease(dt: Float, tau: Float) = 1f - exp(-dt / tau)
}

/**
 * Mewarnai semua widget di bawah [root], kecuali subtree [skip] (mini player).
 * Saat override suasana aktif, [skip] diberi tahu lewat [MoodSkinnable].
 */
class AccentTheme(
    private val root: View,
    private val skip: View,
    private val lock: Int? = null // warna tetap (easter egg): abaikan cover art dan suasana
) {
    private val context = root.context
    private val night = context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    // latar dasar yang pasti solid
    private val base = if (night) Color.rgb(17, 19, 24) else Color.WHITE
    private val warmBase = if (night) Color.rgb(34, 21, 15) else Color.rgb(255, 246, 238) // cokelat espresso hangat
    private val warmCard = if (night) Color.rgb(50, 32, 23) else Color.rgb(255, 234, 216) // kayu hangat
    // mini player sedikit lebih terang dari kartu agar tetap terlihat mengambang
    private val miniCard = if (night) Color.rgb(59, 38, 27) else Color.rgb(255, 226, 202)
    private val miniContent = if (night) Color.rgb(255, 241, 228) else Color.rgb(62, 36, 21)
    private val surface = opaque(attr(android.R.attr.colorBackground, base))
    private val primary = opaque(attr(androidx.appcompat.R.attr.colorPrimary,
        if (night) Color.rgb(168, 199, 250) else Color.rgb(11, 87, 208)))
    private val text = if (night) Color.WHITE else Color.BLACK

    private var accent = primary // baseColor: warna album, tanpa pergeseran suhu
    private var strength = 0f // 0 = tema bawaan
    private var target: Int? = null
    private var overrideTint: Int? = null // paksa warna suasana (mis. AUTUMN_MOOD)
    private var animator: ValueAnimator? = null

    // suhu warna: selalu dihitung ulang dari accent, tidak pernah ditumpuk
    private var warmth = 0f
    private var breath = 0f
    private var warmthTarget = 0f
    private var breathTarget = 0f
    private var moodAnimator: ValueAnimator? = null
    private var paintedAt = 0L
    private var warmDir = 0f // -1..1: arah dan porsi hue menuju jingga
    private var coolDir = 0f // -1..1: arah dan porsi hue menuju biru
    private var paintedColor: Int? = null
    private var paintedStrength = 0f
    private var paintedOverride = false

    // setiap painter menyimpan warna aslinya saat dibuat
    private val painters by lazy { mutableListOf<(Int?) -> Unit>().also { collect(root, it) } }

    /**
     * TypedValue.data hanya berisi warna jika tipenya warna. Untuk ColorStateList,
     * isinya indeks string (mis. 0xa7), jadi warnanya harus dibaca lewat resourceId.
     */
    private fun attr(id: Int, fallback: Int): Int {
        val value = TypedValue()
        if (!context.theme.resolveAttribute(id, value, true)) return fallback
        return when {
            value.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT -> value.data
            value.resourceId != 0 ->
                runCatching { ContextCompat.getColor(context, value.resourceId) }.getOrDefault(fallback)
            else -> fallback
        }
    }

    /** Komposit warna tembus pandang di atas latar solid. */
    private fun opaque(color: Int) = ColorUtils.compositeColors(color, base)

    private fun contrast(foreground: Int, background: Int) =
        ColorUtils.calculateContrast(foreground, opaque(background))

    /** Aksen yang sedang tampil, untuk jendela di luar [root] (mis. dialog). */
    val activeAccent: Int
        get() = lock ?: if (strength == 0f) primary else shifted(accent)

    /** Warna kartu saat suasana aktif; null bila tidak ada override. */
    val moodCard: Int?
        get() = if (overrideTint != null) warmCard else null

    /** Panggil setelah semua widget (termasuk slider) dibuat. */
    fun applyLock() {
        val color = lock ?: return
        strength = 1f
        painters.forEach { paint -> paint(color) }
    }

    /** Memaksa warna tema suasana (mis. daun gugur). Kirim null untuk kembali ke cover art. */
    fun setOverride(tint: Int?, instant: Boolean = false) {
        if (lock != null || tint == overrideTint) return
        overrideTint = tint
        skinMiniPlayer()
        val effective = tint ?: target
        animator?.cancel()
        val toColor = effective?.let { readable(it) } ?: primary
        val toStrength = if (effective == null) 0f else 1f
        val toWarm = if (effective == null) 0f else direction(toColor, WARM_HUE)
        val toCool = if (effective == null) 0f else direction(toColor, COOL_HUE)
        // ikut hangatkan latar utama aplikasi saat suasana musim gugur aktif
        root.setBackgroundColor(if (tint != null) warmBase else surface)
        if (instant) {
            accent = toColor
            strength = toStrength
            warmDir = toWarm
            coolDir = toCool
            repaint(force = true)
            return
        }
        val fromColor = accent
        val fromStrength = strength
        val fromWarm = warmDir
        val fromCool = coolDir
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CROSSFADE_MS
            addUpdateListener {
                val f = it.animatedValue as Float
                accent = ColorUtils.blendARGB(fromColor, toColor, f)
                strength = fromStrength + (toStrength - fromStrength) * f
                warmDir = fromWarm + (toWarm - fromWarm) * f
                coolDir = fromCool + (toCool - fromCool) * f
                repaint(force = f == 1f)
            }
            start()
        }
    }

    fun update(tint: Int?) {
        if (lock != null || tint == target) return
        target = tint
        if (overrideTint != null) return // sedang di-override oleh suasana lagu
        animator?.cancel()
        val fromColor = accent
        val fromStrength = strength
        val fromWarm = warmDir
        val fromCool = coolDir
        val toColor = tint?.let { readable(it) } ?: primary
        val toStrength = if (tint == null) 0f else 1f
        val toWarm = if (tint == null) 0f else direction(toColor, WARM_HUE)
        val toCool = if (tint == null) 0f else direction(toColor, COOL_HUE)
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = CROSSFADE_MS
            addUpdateListener {
                val f = it.animatedValue as Float
                accent = ColorUtils.blendARGB(fromColor, toColor, f)
                strength = fromStrength + (toStrength - fromStrength) * f
                warmDir = fromWarm + (toWarm - fromWarm) * f
                coolDir = fromCool + (toCool - fromCool) * f
                repaint()
            }
            start()
        }
    }

    /** warmth -1 (dingin) .. 1 (hangat), breath 0..1; keduanya 0 = warna album murni. */
    fun setMood(warm: Float, pulse: Float) {
        if (lock != null) return
        val w = warm.coerceIn(-1f, 1f)
        val b = pulse.coerceIn(0f, 1f)
        val calm = w == 0f && b == 0f
        if (w == warmthTarget && b == breathTarget) return
        if (!calm && abs(w - warmthTarget) < 0.03f && abs(b - breathTarget) < 0.03f) return
        warmthTarget = w
        breathTarget = b
        moodAnimator?.cancel()
        val fromWarmth = warmth
        val fromBreath = breath
        moodAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MOOD_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                warmth = fromWarmth + (w - fromWarmth) * f
                breath = fromBreath + (b - fromBreath) * f
                // maksimal sekitar 15 repaint per detik, frame terakhir selalu digambar
                if (f == 1f || SystemClock.uptimeMillis() - paintedAt >= 66L) repaint()
            }
            start()
        }
    }

    /** Langsung kembali ke warna album, dipakai saat layar tidak terlihat. */
    fun clearMood() {
        if (lock != null) return
        moodAnimator?.cancel()
        warmth = 0f
        breath = 0f
        warmthTarget = 0f
        breathTarget = 0f
        repaint()
    }

    private fun repaint(force: Boolean = false) {
        val isOver = overrideTint != null
        val color = if (strength == 0f) null else shifted(accent)
        if (!force && color == paintedColor && strength == paintedStrength && isOver == paintedOverride) return
        paintedColor = color
        paintedStrength = strength
        paintedOverride = isOver
        paintedAt = SystemClock.uptimeMillis()
        painters.forEach { paint -> paint(color) }
        // ulangi untuk mini player yang baru dibuat setelah override aktif
        if (isOver) skinMiniPlayer()
    }

    private fun skinMiniPlayer() {
        val skin = overrideTint?.let { MoodSkin(miniCard, miniContent, readable(it)) }
        findSkinnable(skip)?.applyMoodSkin(skin)
    }

    private fun findSkinnable(view: View): MoodSkinnable? {
        (view.tag as? MoodSkinnable)?.let { return it }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) findSkinnable(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun direction(color: Int, anchor: Float): Float {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        val delta = (anchor - hsl[0] + 540f) % 360f - 180f // jarak hue terpendek
        return (delta / MAX_HUE_SHIFT).coerceIn(-1f, 1f) // tidak melewati anchor
    }

    private fun shifted(color: Int): Int {
        val offset = MAX_HUE_SHIFT * if (warmth >= 0f) warmth * warmDir else -warmth * coolDir
        if (offset == 0f && breath == 0f) return color
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[0] = (hsl[0] + offset + 360f) % 360f
        hsl[1] = (hsl[1] * (1f + BREATH_SATURATION * breath)).coerceAtMost(1f)
        // tema gelap makin terang, tema terang makin pekat
        hsl[2] = (hsl[2] + (if (night) 1f else -1f) * BREATH_LIGHTNESS * breath).coerceIn(0f, 1f)
        return ensureContrast(ColorUtils.HSLToColor(hsl))
    }

    private fun ensureContrast(start: Int): Int {
        var color = start
        var tries = 0
        while (contrast(color, surface) < 4.5 && tries++ < 10) {
            color = ColorUtils.blendARGB(color, text, 0.15f)
        }
        return color
    }

    /** Ubah warna gelap cover menjadi aksen dengan kontras minimal 4.5 terhadap latar. */
    private fun readable(tint: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(tint, hsv)
        if (hsv[1] > 0.12f) hsv[1] = if (night) minOf(hsv[1], 0.45f) else maxOf(hsv[1], 0.6f)
        hsv[2] = if (night) 0.95f else 0.55f
        return ensureContrast(Color.HSVToColor(hsv))
    }

    private fun on(color: Int) =
        if (contrast(Color.WHITE, color) > contrast(Color.BLACK, color))
            Color.WHITE else Color.BLACK

    private fun checkedList(checked: Int, normal: Int) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(checked, normal)
    )

    private fun normalColor(list: ColorStateList?, fallback: Int) =
        list?.getColorForState(intArrayOf(android.R.attr.state_enabled), list.defaultColor) ?: fallback

    private fun collect(view: View, out: MutableList<(Int?) -> Unit>) {
        if (view === skip) return
        when (view) {
            is MiniVisualizerView -> out.add { c -> view.color = c ?: view.defaultColor }
            is BrandTitleView -> out.add { c -> view.setAccent(c) }
            is BandLabel -> {
                val original = view.valueColor
                out.add { c -> view.valueColor = c ?: original }
            }
            is CollapsingToolbarLayout -> out.add { c ->
                view.setExpandedTitleColor(c ?: text)
                view.setCollapsedTitleTextColor(c ?: text)
                view.setContentScrimColor(if (overrideTint != null) warmBase else surface)
            }
            is MaterialCardView -> {
                val original = view.cardBackgroundColor.defaultColor
                out.add { c ->
                    view.setCardBackgroundColor(
                        when {
                            overrideTint != null -> warmCard
                            c == null -> original
                            else -> ColorUtils.blendARGB(original, c, 0.1f * strength)
                        }
                    )
                }
            }
            is SwitchCompat -> {
                val thumb = view.thumbTintList
                val track = view.trackTintList
                out.add { c ->
                    view.thumbTintList = if (c == null) thumb
                        else checkedList(on(c), normalColor(thumb, if (night) Color.LTGRAY else Color.WHITE))
                    view.trackTintList = if (c == null) track
                        else checkedList(c, normalColor(track, ColorUtils.blendARGB(surface, text, 0.3f)))
                }
            }
            is Chip -> {
                val bg = view.chipBackgroundColor
                val label = view.textColors
                out.add { c ->
                    view.chipBackgroundColor = if (c == null) bg else
                        checkedList(ColorUtils.blendARGB(surface, c, 0.35f), normalColor(bg, surface))
                    view.setTextColor(if (c == null) label else ColorStateList.valueOf(text))
                }
            }
            is Slider -> {
                val thumb = view.thumbTintList
                val active = view.trackActiveTintList
                val halo = view.haloTintList
                val tick = view.tickActiveTintList
                out.add { c ->
                    view.thumbTintList = c?.let { ColorStateList.valueOf(it) } ?: thumb
                    view.trackActiveTintList = c?.let { ColorStateList.valueOf(it) } ?: active
                    view.haloTintList = c?.let { ColorStateList.valueOf(ColorUtils.setAlphaComponent(it, 60)) } ?: halo
                    view.tickActiveTintList = c?.let { ColorStateList.valueOf(on(it)) } ?: tick
                }
            }
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i), out)
    }
}