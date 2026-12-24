package com.pixeleq.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.media.session.PlaybackState
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat

class ProgressRingView(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.5f * resources.displayMetrics.density
    }
    private var state: PlaybackState? = null
    private var duration = 0L

    val accent: Int = TypedValue().let {
        context.theme.resolveAttribute(android.R.attr.colorAccent, it, true)
        // ColorStateList harus dibaca lewat resourceId, bukan data
        if (it.resourceId != 0) ContextCompat.getColor(context, it.resourceId) else it.data
    }

    var color = accent
        set(value) { field = value; invalidate() }

    fun update(newState: PlaybackState?, newDuration: Long) {
        state = newState
        duration = newDuration
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val s = state ?: return
        if (duration <= 0 || s.position < 0) return // mis. siaran langsung
        val playing = s.state == PlaybackState.STATE_PLAYING
        var position = s.position
        if (playing) position += ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong()
        val progress = (position.toFloat() / duration).coerceIn(0f, 1f)
        val p = paint.strokeWidth / 2
        paint.color = color
        paint.alpha = 50
        canvas.drawOval(p, p, width - p, height - p, paint)
        paint.alpha = 255
        canvas.drawArc(p, p, width - p, height - p, -90f, 360f * progress, false, paint)
        // hanya dijadwalkan ulang selama diputar; berhenti sendiri saat view tidak digambar
        if (playing) postInvalidateDelayed(500)
    }
}