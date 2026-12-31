package com.pixeleq.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlin.math.PI
import kotlin.math.cos

private const val HIDE_BARS_AT = 650L    // sebelum gelap, memberi waktu animasi sistem
private const val SHOW_BARS_AT = 3400L   // layar sudah hampir terang
private const val END_AT = 3700L

/**
 * Mini-reboot: tepi layar berkedip putih, gelap total (bar sistem disembunyikan), lalu
 * lampu menyala lembut (di bawah 3 kedip per detik). Audio dan EQ tidak disentuh.
 */
@SuppressLint("ViewConstructor")
class GlitchView(context: Context) : View(context) {
    private val start = SystemClock.uptimeMillis()
    private val paint = Paint()
    private val density = resources.displayMetrics.density
    private val lamp = Color.rgb(0xE6, 0xE8, 0xEB)

    private val window = (context as? Activity)?.window
    private var barsHidden = false
    private var oldCutoutMode = 0
    private val hideBars = Runnable { setBarsHidden(true) }
    private val showBars = Runnable { setBarsHidden(false) }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun setBarsHidden(hidden: Boolean) {
        val window = window ?: return
        if (barsHidden == hidden) return
        barsHidden = hidden
        // agar area poni/kamera juga ikut gelap
        if (Build.VERSION.SDK_INT >= 28) {
            val attributes = window.attributes
            if (hidden) oldCutoutMode = attributes.layoutInDisplayCutoutMode
            attributes.layoutInDisplayCutoutMode = if (hidden) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            } else oldCutoutMode
            window.attributes = attributes
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (hidden) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(hideBars, HIDE_BARS_AT)
        postDelayed(showBars, SHOW_BARS_AT)
    }

    // juga terpanggil saat aksi dibatalkan (onPause), jadi bar selalu kembali
    override fun onDetachedFromWindow() {
        removeCallbacks(hideBars)
        removeCallbacks(showBars)
        setBarsHidden(false)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val e = (SystemClock.uptimeMillis() - start).toFloat()
        val w = width.toFloat()
        val h = height.toFloat()
        if (e < 800f) {
            val pulse = 0.5f - 0.5f * cos(e / 800f * 4f * PI.toFloat())
            paint.style = Paint.Style.STROKE
            for (i in 0..2) {
                paint.strokeWidth = density * (8f + 10f * i)
                paint.color = lamp
                paint.alpha = (pulse * (90 - 25 * i)).toInt()
                canvas.drawRect(0f, 0f, w, h, paint)
            }
        } else {
            val p = ((e - 1700f) / 2000f).coerceIn(0f, 1f)
            val dark = when {
                e < 1050f -> (e - 800f) / 250f
                e < 1700f -> 1f
                else -> (1f - p) * (0.6f + 0.4f * cos(p * 4f * PI.toFloat()))
            }
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            paint.alpha = (255 * dark).toInt()
            canvas.drawRect(0f, 0f, w, h, paint)
            // semburat abu-putih seperti lampu yang baru menyala
            if (p > 0f) {
                val glow = (0.5f - 0.5f * cos(p * 4f * PI.toFloat())) * (1f - p)
                paint.color = lamp
                paint.alpha = (80 * glow).toInt()
                canvas.drawRect(0f, 0f, w, h, paint)
            }
        }
        if (e < END_AT) postInvalidateOnAnimation()
        else post { (parent as? ViewGroup)?.removeView(this) }
    }
}
