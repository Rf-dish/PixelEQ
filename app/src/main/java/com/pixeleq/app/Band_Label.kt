package com.pixeleq.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.appcompat.widget.AppCompatTextView
import com.google.android.material.color.MaterialColors
import kotlin.math.abs
import kotlin.math.roundToInt

/** "+3.0 dB", "0.0 dB", "-2.5 dB" ditulis ke [out]; mengembalikan jumlah huruf. */
private fun writeDb(tenths: Int, out: CharArray): Int {
    var n = 0
    if (tenths != 0) out[n++] = if (tenths > 0) '+' else '-'
    val value = abs(tenths)
    if (value >= 100) out[n++] = '0' + value / 100 % 10
    out[n++] = '0' + value / 10 % 10
    out[n++] = '.'
    out[n++] = '0' + value % 10
    out[n++] = ' '
    out[n++] = 'd'
    out[n++] = 'B'
    return n
}

/** Versi String untuk aksesibilitas. */
fun formatDb(value: Float): String {
    val out = CharArray(10)
    return String(out, 0, writeDb((value * 10f).roundToInt(), out))
}

/**
 * Label frekuensi beserta nilai dB-nya. Nilai digambar sendiri, sehingga berubah tanpa
 * setText(), tanpa requestLayout() dan tanpa membuat String. Tetap TextView agar robot
 * easter egg bisa berpijak di barisnya. Kolom angka di kiri; tepi kanan milik robot.
 */
@SuppressLint("ViewConstructor")
class BandLabel(context: Context, label: String) : AppCompatTextView(context) {
    private val chars = CharArray(10)
    private var tenths = 0
    private var length = writeDb(0, chars)

    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT // "dB" diam di tempat walau jumlah digit berubah
        fontFeatureSettings = "tnum"
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        color = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, Color.GRAY)
    }
    private var valueRight = 0f

    /** Diatur [AccentTheme], termasuk saat suasana musim gugur. */
    var valueColor: Int
        get() = value.color
        set(color) {
            if (value.color == color) return
            value.color = color
            invalidate()
        }

    init {
        text = label
        value.textSize = textSize
        // lebar kolom sama untuk semua band, jadi angkanya lurus satu garis
        val column = Prefs.LABELS.maxOf { paint.measureText(it) }
        valueRight = column +12f * resources.displayMetrics.density + value.measureText("+00.0 dB")
    }

    fun setDb(db: Float) {
        val next = (db * 10f).roundToInt()
        if (next == tenths) return
        tenths = next
        length = writeDb(next, chars)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawText(chars, 0, length, paddingLeft + valueRight,baseline.toFloat(), value)
    }
}