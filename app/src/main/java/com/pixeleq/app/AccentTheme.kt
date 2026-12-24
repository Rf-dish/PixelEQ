package com.pixeleq.app

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.slider.Slider

/** Mewarnai semua widget di bawah [root], kecuali subtree [skip] (mini player). */
class AccentTheme(private val root: View, private val skip: View) {
    private val context = root.context
    private val night = context.resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    // latar dasar yang pasti solid
    private val base = if (night) Color.rgb(17, 19, 24) else Color.WHITE
    private val surface = opaque(attr(android.R.attr.colorBackground, base))
    private val primary = opaque(attr(androidx.appcompat.R.attr.colorPrimary,
        if (night) Color.rgb(168, 199, 250) else Color.rgb(11, 87, 208)))
    private val text = if (night) Color.WHITE else Color.BLACK

    private var accent = primary
    private var strength = 0f // 0 = tema bawaan
    private var target: Int? = null
    private var animator: ValueAnimator? = null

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

    fun update(tint: Int?) {
        if (tint == target) return
        target = tint
        animator?.cancel()
        val fromColor = accent
        val fromStrength = strength
        val toColor = tint?.let { readable(it) } ?: primary
        val toStrength = if (tint == null) 0f else 1f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 450
            addUpdateListener {
                val f = it.animatedValue as Float
                accent = ColorUtils.blendARGB(fromColor, toColor, f)
                strength = fromStrength + (toStrength - fromStrength) * f
                val color = if (strength == 0f) null else accent
                painters.forEach { paint -> paint(color) }
            }
            start()
        }
    }

    /** Ubah warna gelap cover menjadi aksen dengan kontras minimal 4.5 terhadap latar. */
    private fun readable(tint: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(tint, hsv)
        if (hsv[1] > 0.12f) hsv[1] = if (night) minOf(hsv[1], 0.45f) else maxOf(hsv[1], 0.6f)
        hsv[2] = if (night) 0.95f else 0.55f
        var color = Color.HSVToColor(hsv)
        var tries = 0
        while (contrast(color, surface) < 4.5 && tries++ < 10) {
            color = ColorUtils.blendARGB(color, text, 0.15f)
        }
        return color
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
            is CollapsingToolbarLayout -> out.add { c ->
                view.setExpandedTitleColor(c ?: text)
                view.setCollapsedTitleTextColor(c ?: text)
            }
            is MaterialCardView -> {
                val original = view.cardBackgroundColor.defaultColor
                out.add { c ->
                    view.setCardBackgroundColor(
                        if (c == null) original else ColorUtils.blendARGB(original, c, 0.1f * strength))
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