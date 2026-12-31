package com.pixeleq.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.color.MaterialColors
import kotlin.math.ceil
import kotlin.math.min

private const val VISIBLE_MS = 9000L

/** Lama balon notifikasi singkat (mis. Bluetooth terhubung) sebelum memudar. */
const val NOTICE_MS = 4000L

/**
 * Balon dialog maskot, sebagai overlay di atas layar. Ketuk balon = [onTap]. Sentuhan di
 * luar balon menutupnya dan tetap diteruskan ke layar di bawah. Memudar sendiri.
 *
 * [above] = true: balon di atas maskot (ekor ke bawah), maksimal dua baris.
 */
@SuppressLint("ViewConstructor")
class SpeechBubble(
    context: Context,
    private val brand: BrandTitleView,
    private val message: String,
    private val onTap: () -> Unit,
    private val onClosed: () -> Unit,
    private val visibleMs: Long = VISIBLE_MS,
    private val above: Boolean = false
) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(
            brand, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = brand.faceColor
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
    }
    private val box = RectF()
    private val tail = Path()
    private var layout: StaticLayout? = null
    private var closing = false
    private val timeout = Runnable { close() }

    init {
        contentDescription = message
        alpha = 0f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        animate().alpha(1f).setDuration(220L)
        postDelayed(timeout, visibleMs)
        announceForAccessibility(message)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeout)
        super.onDetachedFromWindow()
    }

    fun close(animated: Boolean = true) {
        if (closing && animated) return
        closing = true
        removeCallbacks(timeout)
        animate().cancel()
        if (animated) animate().alpha(0f).setDuration(200L).withEndAction { remove() }
        else remove()
    }

    private fun remove() {
        val host = parent as? android.view.ViewGroup ?: return
        host.removeView(this)
        onClosed()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = brand.dp(14f)
        val margin = brand.dp(12f)
        val textWidth = min(width - 2f * (margin + pad), brand.dp(280f)).toInt()
        if (textWidth <= 0) return
        val text = layout ?: StaticLayout.Builder
            .obtain(message, 0, message.length, textPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .apply {
                // ruang di atas maskot terbatas: nama perangkat yang panjang dipotong
                if (above) setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END)
            }
            .build()
            .also { layout = it }

        // ekor menunjuk ke maskot yang duduk di judul
        val mine = IntArray(2)
        val title = IntArray(2)
        getLocationInWindow(mine)
        brand.getLocationInWindow(title)
        val tipX = title[0] - mine[0] + brand.seatX
        val tipY = title[1] - mine[1] + if (above) {
            brand.seatY - brand.mascotSize * 1.25f // sedikit di atas headset
        } else {
            brand.baseY + brand.dp(8f)
        }

        var widest = 0f
        for (i in 0 until text.lineCount) widest = maxOf(widest, text.getLineWidth(i))
        val boxWidth = ceil(widest) + 2f * pad
        val left = (tipX - brand.dp(40f))
            .coerceAtMost(width - margin - boxWidth)
            .coerceAtLeast(margin)
        val padY = if (above) brand.dp(10f) else pad
        val boxHeight = text.height + 2f * padY
        val top = if (above) {
            // jangan sampai masuk ke bawah status bar
            @Suppress("DEPRECATION")
            val inset = rootWindowInsets?.systemWindowInsetTop ?: 0
            val minTop = maxOf(0, inset - mine[1]) + brand.dp(4f)
            (tipY - brand.dp(8f) - boxHeight).coerceAtLeast(minTop)
        } else {
            tipY + brand.dp(10f)
        }
        box.set(left, top, left + boxWidth, top + boxHeight)
        // pangkal ekor menempel pada sisi balon yang menghadap maskot
        val base = if (above) box.bottom - 1f else box.top + 1f

        tail.reset()
        tail.moveTo(tipX, tipY)
        tail.lineTo(tipX - brand.dp(9f), base)
        tail.lineTo(tipX + brand.dp(11f), base)
        tail.close()
        canvas.drawPath(tail, fill)
        canvas.drawRoundRect(box, brand.dp(18f), brand.dp(18f), fill)
        canvas.save()
        canvas.translate(left + pad, top + padY)
        text.draw(canvas)
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (closing) return false
        val inside = box.contains(event.x, event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (!inside) {
                close()
                return false
            }
            MotionEvent.ACTION_UP -> if (inside) performClick()
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        close()
        onTap()
        return true
    }
}

/**
 * Memantau perangkat audio Bluetooth (TWS/headset/speaker) yang baru tersambung.
 * Memakai [AudioDeviceCallback], jadi deteksinya tetap jalan tanpa izin BLUETOOTH_CONNECT.
 * Perangkat yang sudah tersambung saat [start] dipanggil tidak dilaporkan.
 */
class BluetoothAudioWatcher(
    private val context: Context,
    private val onConnected: (name: String) -> Unit,
    private val onDisconnected: (name: String) -> Unit
) {
    private val audio = context.getSystemService(AudioManager::class.java)

    // id perangkat -> nama. Satu headset bisa muncul dua kali (A2DP + SCO).
    private val known = mutableMapOf<Int, String>()

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            for (device in added) {
                if (!isBluetooth(device) || device.id in known) continue
                val name = device.productName?.toString().orEmpty()
                val isNew = name !in known.values
                known[device.id] = name
                if (isNew) onConnected(name)
            }
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            for (device in removed) {
                val name = known.remove(device.id) ?: continue
                if (name !in known.values) onDisconnected(name)
            }
        }
    }

    fun start() {
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter(::isBluetooth)
            .forEach { known[it.id] = it.productName?.toString().orEmpty() }
        audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        audio.unregisterAudioDeviceCallback(callback)
        known.clear()
    }

    /** Teks balon; tanpa izin (Android 12+) atau tanpa nama memakai teks umum. */
    fun message(name: String): String {
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        // sistem mengisi model ponsel bila perangkat tidak punya nama
        return if (allowed && name.isNotBlank() && name != Build.MODEL) {
            context.getString(R.string.bluetooth_connected, name)
        } else {
            context.getString(R.string.bluetooth_connected_generic)
        }
    }

    private fun isBluetooth(device: AudioDeviceInfo) = device.isSink && when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
        else -> false
    }
}