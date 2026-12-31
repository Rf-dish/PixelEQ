package com.pixeleq.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import com.google.android.material.color.MaterialColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

private const val OUT_MS = 320f
private const val SCROLL_MS = 220f // bangkit dan rebah, singkat agar pas dengan vokal
private const val TILT = 40.0      // kemiringan bidang crawl (derajat)
private const val LINE_WIDTH = 0.82f // ruang sisa dipakai baris bawah yang tampak membesar
private const val ERROR_MS = 2800L
private const val UNSUNG_ALPHA = 97 // ~38%

/** Isi satu tampilan. [times]/[chars]: titik waktu -> posisi huruf pada [current]; null = tanpa sapuan. */
class LyricFrame(
    val id: Int,
    val before: List<String>, // sudah lewat, yang terdekat paling akhir
    val current: String,
    val after: List<String>,
    val times: LongArray? = null,
    val chars: IntArray? = null
)

/** Lirik crawl karaoke, beserta kepala maskot untuk status cari / gagal. */
class LyricsView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private enum class Mode { HIDDEN, SEARCHING, LINE, ERROR }

    private val density = resources.displayMetrics.density
    private val egg = EasterEgg.active
    private val onSurface = MaterialColors.getColor(
        this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 23f, resources.displayMetrics)
        color = if (egg) EasterEgg.GREEN else onSurface
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()
    private val kinetic = KineticPainter()
    private var cue: KineticCue? = null
    private val mascot = MascotPainter()
    private val droid = DroidPainter()
    private val pose = Pose()
    private val ease = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val snap = DecelerateInterpolator(1.5f) // cubic-out: melesat di awal, halus di akhir
    private val overshoot = OvershootInterpolator(1.6f)

    private var mode = Mode.HIDDEN
    private var since = 0L
    private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val edge = 20f * density // lebar tepi lembut sapuan
    private val base = text.color
    private val sweep = LinearGradient(0f, 0f, edge, 0f, base,
        (base and 0x00FFFFFF) or (UNSUNG_ALPHA shl 24), Shader.TileMode.CLAMP)
    private val sweepMatrix = Matrix()
    // kamera cukup jauh agar tidak terpotong, cukup dekat agar perspektifnya terasa
    private val plane = Matrix()
    private val fade = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var fadeKey = ""
    private var fullHeight = 0f

    private var frame: LyricFrame? = null
    private var main: StaticLayout? = null
    private val blocks = HashMap<String, StaticLayout>()
    private var direction = 1
    private var changedAt = 0L
    private var leavingSearch = 0L // saat maskot pencari mulai menghilang
    private var position = 0L
    private var positionAt = 0L
    private var speed = 0f
    private var open = 0f
    private var target = 0f
    private var animator: ValueAnimator? = null
    private val dismiss = Runnable { collapse() } // mode tetap ERROR agar tidak muncul lagi

    internal var header: View? = null
    /** 0 = header terbuka, 1 = menciut; di atas 0 baris aktif digambar oleh [LyricsHeaderView]. */
    var headerProgress = 0f
        set(value) {
            if (field == value) return
            field = value
            refresh()
        }
    private val docked get() = headerProgress > 0.001f
    private var compact: StaticLayout? = null

    private fun refresh() {
        invalidate()
        header?.invalidate()
    }

    fun showSearching() {
        if (mode == Mode.SEARCHING) return expand()
        enter(Mode.SEARCHING)
    }

    fun showError() {
        if (mode == Mode.ERROR) return
        enter(Mode.ERROR)
        postDelayed(dismiss, ERROR_MS)
    }

    /** Dipanggil berkala; di antara panggilan posisi dihitung sendiri agar sapuan mulus. */
    fun showLyrics(value: LyricFrame, positionMs: Long, playbackSpeed: Float) {
        val now = SystemClock.uptimeMillis()
        val expected = position + ((now - positionAt) * speed).toLong()
        val jumped = playbackSpeed != speed || abs(positionMs - expected) > 40
        position = positionMs
        positionAt = now
        speed = playbackSpeed
        val old = frame
        // dipanggil tiap ~16 ms: gambar ulang hanya bila jeda, seek, atau tempo berubah
        if (mode == Mode.LINE && old?.id == value.id) {
            if (jumped) refresh()
            return
        }
        leavingSearch = if (mode == Mode.SEARCHING) now else 0L
        direction = if (old == null || value.id > old.id) 1 else -1
        changedAt = now + if (leavingSearch > 0L) 120L else 0L
        frame = value
        build()
        contentDescription = value.current
        removeCallbacks(dismiss)
        mode = Mode.LINE
        expand()
        refresh()
    }

    fun showKinetic(value: KineticCue?) {
        if (cue === value) return
        cue = value
        refresh()
    }

    private fun build() {
        val value = frame ?: return
        blocks.clear()
        main = layout(value.current)
        compact = null
    }

    fun hide() {
        if (mode == Mode.HIDDEN) return
        removeCallbacks(dismiss)
        mode = Mode.HIDDEN
        cue = null
        collapse()
    }

    private fun enter(next: Mode) {
        removeCallbacks(dismiss)
        mode = next
        cue = null
        frame = null
        main = null
        compact = null
        blocks.clear()
        since = SystemClock.uptimeMillis()
        contentDescription = null
        expand()
        refresh()
    }

    private fun expand() = animateOpen(1f)
    private fun collapse() = animateOpen(0f)

    private fun animateOpen(to: Float) {
        if (target == to) return
        target = to
        animator?.cancel()
        if (to > 0f) visibility = VISIBLE
        animator = ValueAnimator.ofFloat(open, to).apply {
            duration = 340
            interpolator = ease
            addUpdateListener {
                open = it.animatedValue as Float
                alpha = open
                if (open == 0f && target == 0f) visibility = GONE
                requestLayout()
                refresh()
            }
            start()
        }
    }

    // tinggi area diatur di activity_main.xml
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fullHeight = MeasureSpec.getSize(heightMeasureSpec).toFloat()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (fullHeight * open).toInt())
    }

    private fun layout(value: String): StaticLayout {
        text.typeface = bold // semua baris bold agar susunannya tidak berubah saat aktif
        val space = (width * LINE_WIDTH).toInt().coerceAtLeast(1)
        return StaticLayout.Builder.obtain(value, 0, value.length, TextPaint(text), space)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val h = 56f * density // tinggi kepala maskot
        val cx = width / 2f
        val cy = fullHeight / 2f
        when (mode) {
            Mode.SEARCHING -> if (!docked) {
                searching(canvas, cx, cy, h, now, 1f)
                postInvalidateOnAnimation()
            }
            Mode.ERROR -> if (!docked) {
                dizzy(canvas, cx, cy, h, now, 1f)
                if (target > 0f) postInvalidateOnAnimation()
            }
            Mode.LINE, Mode.HIDDEN -> {
                val out = if (leavingSearch > 0L) ((now - leavingSearch) / OUT_MS).coerceIn(0f, 1f) else 1f
                if (out < 1f && !docked) {
                    val p = ease.getInterpolation(out)
                    head(canvas, cx, cy, h, 1f - 0.15f * p, 1f - p, 0f, false, 0f)
                }
                if (out < 1f) postInvalidateOnAnimation()
            }
        }
    }

    private fun searching(canvas: Canvas, cx: Float, cy: Float, h: Float, now: Long, alpha: Float) {
        val t = (now - since) / 1000f
        val swing = sin(t * 2f * PI.toFloat() / 1.8f)
        head(canvas, cx, cy, h, 1f, alpha, swing, false, t)
        magnifier(canvas, cx + swing * h * 0.34f, cy + h * 0.1f, h * 0.17f)
    }

    private fun dizzy(canvas: Canvas, cx: Float, cy: Float, h: Float, now: Long, alpha: Float) {
        val age = (now - since).toFloat()
        val jump = overshoot.getInterpolation((age / 450f).coerceIn(0f, 1f))
        val recoil = sin(jump * PI.toFloat()) * h * 0.14f
        val tilt = sin(age / 1000f * 4f) * 9f * ((age - 300f) / 500f).coerceIn(0f, 1f)
        canvas.save()
        canvas.translate(0f, -recoil)
        canvas.rotate(tilt, cx, cy)
        head(canvas, cx, cy, h, 0.85f + 0.15f * jump, alpha, 0f, age > 450f, age / 1000f)
        canvas.restore()
    }

    /**
     * Menggambar maskot / baris aktif yang sedang menuju header. [q] = kemajuan ukuran (0..1),
     * [slot] = lebar celah header. Mengembalikan true bila perlu frame berikutnya.
     */
    internal fun drawDocked(canvas: Canvas, cx: Float, cy: Float, slot: Int, q: Float): Boolean {
        if (!docked || open <= 0f) return false
        val now = SystemClock.uptimeMillis()
        val h = (56f - 28f * q) * density
        when (mode) {
            Mode.SEARCHING -> { searching(canvas, cx, cy, h, now, open); return true }
            Mode.ERROR -> { dizzy(canvas, cx, cy, h, now, open); return target > 0f }
            else -> {}
        }
        val value = frame ?: return false
        val big = main ?: return false
        val small = compact?.takeIf { it.width == slot } ?: single(value.current, slot).also { compact = it }
        val p = snap.getInterpolation(((now - changedAt) / SCROLL_MS).coerceIn(0f, 1f))
        val sung = value.times?.let { sungChars(value, now) }
        // silang-pudar dari susunan besar (bisa 2 baris) ke 1 baris ringkas
        val mix = ((q - 0.2f) / 0.6f).coerceIn(0f, 1f)
        val y = cy + (1f - p) * 8f * density
        val ratio = 14f / 23f
        drawBlock(canvas, big, cx, y, 1f - (1f - ratio) * q, (1f - mix) * p * open, sung)
        drawBlock(canvas, small, cx, y, (1f - (1f - ratio) * q) / ratio, mix * p * open, sung)
        return p < 1f || (sung != null && speed > 0f && sung < value.current.length)
    }

    private fun single(value: String, width: Int): StaticLayout {
        text.typeface = bold
        val paint = TextPaint(text).apply { textSize *= 14f / 23f }
        val cut = TextUtils.ellipsize(value, paint, width.toFloat(), TextUtils.TruncateAt.END).toString()
        return StaticLayout.Builder.obtain(cut, 0, cut.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(1)
            .build()
    }

    private fun drawBlock(
        canvas: Canvas, block: StaticLayout, cx: Float, cy: Float, scale: Float,
        alpha: Float, sung: Float?
    ) {
        if (alpha <= 0f) return
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scale, scale)
        canvas.translate(-block.width / 2f, -block.height / 2f)
        block.paint.color = base
        block.paint.alpha = (255 * alpha).toInt()
        if (sung == null) block.draw(canvas) else drawSweep(canvas, block, sung)
        canvas.restore()
    }

    private fun sungChars(value: LyricFrame, now: Long): Float {
        val times = value.times ?: return 0f
        val chars = value.chars ?: return 0f
        val t = position + ((now - positionAt) * speed).toLong()
        val i = times.indexOfLast { it <= t }
        if (i < 0) return 0f
        if (i == times.lastIndex) return chars[i].toFloat()
        val part = (t - times[i]).toFloat() / (times[i + 1] - times[i]).coerceAtLeast(1)
        return chars[i] + (chars[i + 1] - chars[i]) * part
    }

    /**
     * Crawl di antara [top] (tepat di bawah ikon) dan [bottom]. [solid] = batas tempat teks
     * kembali jelas; di atasnya hanya samar karena ada judul dan maskot. Koordinat kanvas.
     */
    internal fun drawCrawl(
        canvas: Canvas, cx: Float, top: Float, solid: Float, bottom: Float, pivot: Float
    ): Boolean {
        val strength = (1f - headerProgress * 2.5f) * open
        val value = frame ?: return false
        if (mode != Mode.LINE || strength <= 0f || bottom - top < 1f || pivot <= top) return false
        val now = SystemClock.uptimeMillis()
        if (now < changedAt) return true
        val p = snap.getInterpolation(((now - changedAt) / SCROLL_MS).coerceIn(0f, 1f))

        val texts = value.before + value.current + value.after
        val active = value.before.size
        val focus = main ?: return false
        val list = texts.mapIndexed { i, t ->
            if (i == active) focus else blocks.getOrPut(t) { layout(t) }
        }
        // jarak tiap baris di bidang datar, baris aktif = 0, ke atas positif
        val gap = 14f * density
        val u = FloatArray(list.size)
        for (i in active - 1 downTo 0) u[i] = u[i + 1] + (list[i].height + list[i + 1].height) / 2f + gap
        for (i in active + 1 until list.size) u[i] = u[i - 1] - (list[i].height + list[i - 1].height) / 2f - gap
        val old = (active - direction).takeIf { it in list.indices }
        val scroll = if (old != null) u[old] * (1f - p) else 0f

        val layer = canvas.saveLayer(0f, top, canvas.width.toFloat(), bottom, null)
        canvas.clipRect(0f, top, canvas.width.toFloat(), bottom)
        val distance = (pivot - top) * 1.1f
        val sinT = sin(Math.toRadians(TILT)).toFloat()
        val cosT = cos(Math.toRadians(TILT)).toFloat()
        var singing = false
        val t = position + ((now - positionAt) * speed).toLong()
        val effect = cue?.takeIf { t < it.end } // null = seluruh kode kinetik dilewati
        canvas.save()
        if (effect != null) canvas.translate(kinetic.shake(effect, t) * density, 0f)
        for (i in list.indices) {
            val at = u[i] - scroll
            val depth = distance + at * sinT
            if (depth <= distance * 0.5f) continue // terlalu dekat kamera
            val isActive = i == active
            if (isActive && docked) continue // diambil alih menuju header
            val lift = if (isActive) p else if (i == old) 1f - p else 0f
            val scale = distance / depth
            val y = pivot - at * cosT * scale
            val block = list[i]
            // baris aktif bangkit tegak; yang lain ikut rebah bersama bidang
            val lean = Math.toRadians(TILT * (1f - lift))
            val half = block.height / 2f * scale
            val dy = half * cos(lean).toFloat()
            val taper = half * sin(lean).toFloat() / distance
            val w = block.width / 2f
            val h = block.height.toFloat()
            val src = floatArrayOf(0f, 0f, block.width.toFloat(), 0f, block.width.toFloat(), h, 0f, h)
            val far = w * scale * (1f - taper)
            val near = w * scale * (1f + taper)
            val dst = floatArrayOf(cx - far, y - dy, cx + far, y - dy, cx + near, y + dy, cx - near, y + dy)
            plane.setPolyToPoly(src, 0, dst, 0, 4)
            val dim = if (i < active) (0.55f - 0.07f * (active - i - 1)).coerceAtLeast(0.25f) else 0.35f
            val sung = if (isActive) value.times?.let { sungChars(value, now) } else null
            if (sung != null) singing = speed > 0f && sung < value.current.length
            canvas.save()
            canvas.concat(plane)
            block.paint.color = base
            block.paint.alpha = (255 * (dim + (1f - dim) * lift) * strength).toInt()
            if (sung == null) block.draw(canvas) else drawSweep(canvas, block, sung)
            canvas.restore()
        }
        canvas.restore() // akhir getaran
        // pudar halus di tepi atas dan bawah area
        val key = "$top|$solid|$bottom"
        if (key != fadeKey) {
            fadeKey = key
            val span = bottom - top
            val first = ((solid - top) / span).coerceIn(0.05f, 0.6f)
            fade.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(0, 0x40000000, -0x1000000, -0x1000000, 0),
                floatArrayOf(0f, first, (first + 60f * density / span).coerceAtMost(0.85f), 0.9f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, top, canvas.width.toFloat(), bottom, fade)
        canvas.restoreToCount(layer)
        if (effect != null) {
            // di atas baris aktif, di luar lapisan pudar agar warnanya utuh
            val unit = 0.72f * density
            val y = (pivot - focus.height / 2f - 52f * density).coerceAtLeast(top + 50f * density)
            kinetic.draw(canvas, effect, t, cx, y, unit, strength.coerceIn(0f, 1f))
        }
        return p < 1f || singing || (effect != null && speed > 0f && t < effect.end)
    }

    /** Baris yang sudah lewat terang penuh, yang belum redup, yang sedang dinyanyikan bergradasi. */
    private fun drawSweep(canvas: Canvas, block: StaticLayout, sung: Float) {
        val paint = block.paint
        val full = paint.alpha
        val length = block.text.length
        val index = sung.toInt().coerceIn(0, length)
        val row = block.getLineForOffset(index)
        val start = block.getLineStart(row)
        val end = block.getLineEnd(row)
        for (i in 0 until block.lineCount) {
            canvas.save()
            canvas.clipRect(0, block.getLineTop(i), block.width, block.getLineBottom(i))
            paint.shader = null
            paint.alpha = if (i < row) full else full * UNSUNG_ALPHA / 255
            if (i == row) {
                val from = block.getPrimaryHorizontal(index)
                val to = if (index + 1 < end) block.getPrimaryHorizontal(index + 1) else block.getLineRight(row)
                val x = from + (to - from) * (sung - index).coerceIn(0f, 1f)
                val done = ((sung - start) / (end - start).coerceAtLeast(1)).coerceIn(0f, 1f)
                sweepMatrix.setTranslate(x - edge * (1f - done), 0f)
                sweep.setLocalMatrix(sweepMatrix)
                paint.shader = sweep
                paint.alpha = full
            }
            block.draw(canvas)
            canvas.restore()
        }
        paint.shader = null
    }

    private fun head(
        canvas: Canvas, cx: Float, cy: Float, h: Float, scale: Float, alpha: Float,
        lookX: Float, dizzy: Boolean, t: Float
    ) {
        pose.reset()
        pose.limbs = 0f
        pose.alpha = alpha
        pose.lookX = lookX
        pose.spin = t * 7f
        pose.expression = if (dizzy) Expression.DIZZY else Expression.HAPPY
        canvas.save()
        canvas.scale(scale, scale, cx, cy)
        if (egg) {
            val s = h * 1.45f
            pose.size = s
            pose.x = cx
            pose.y = cy + s * 0.865f
            // hanya kubah dan antena; badan robot dipotong
            canvas.clipRect(cx - s, pose.y - s * 1.2f, cx + s, pose.y - s * 0.635f)
            droid.draw(canvas, pose)
            if (dizzy) for (side in intArrayOf(-1, 1)) spiral(canvas, cx + side * s * 0.14f, pose.y - s * 0.77f, s * 0.065f, t)
        } else {
            val s = h * 0.9f
            pose.size = s
            pose.x = cx
            pose.y = cy + s * 0.55f
            mascot.draw(canvas, pose, MascotPainter.BODY, MascotPainter.FACE)
        }
        canvas.restore()
    }

    private fun spiral(canvas: Canvas, x: Float, y: Float, r: Float, t: Float) {
        line.style = Paint.Style.FILL
        line.color = EasterEgg.GREEN // menutup mata bulat
        canvas.drawCircle(x, y, r * 1.1f, line)
        line.style = Paint.Style.STROKE
        line.color = Color.WHITE
        line.strokeWidth = r * 0.28f
        path.reset()
        for (i in 0..36) {
            val a = i / 36f * 4f * PI.toFloat() + t * 7f
            val d = r * i / 36f
            val px = x + cos(a) * d
            val py = y + sin(a) * d
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        canvas.drawPath(path, line)
    }

    private fun magnifier(canvas: Canvas, x: Float, y: Float, r: Float) {
        line.color = if (egg) EasterEgg.GREEN else onSurface
        line.strokeWidth = r * 0.28f
        canvas.drawCircle(x, y, r, line)
        line.strokeWidth = r * 0.42f
        canvas.drawLine(x + r * 0.72f, y + r * 0.72f, x + r * 1.5f, y + r * 1.5f, line)
    }

    /** Titik tengah baris aktif (atau maskot) di dalam view ini. */
    internal val activeCenter get() = if (mode == Mode.LINE) fullHeight * 0.66f else fullHeight / 2f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w != oldw) build()
        header?.invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(dismiss)
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}

/** Lapisan tembus sentuh di atas seluruh layar: membawa baris aktif ke celah header. */
class LyricsHeaderView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private var source: LyricsView? = null
    private var brand: BrandTitleView? = null
    private var button: View? = null // tombol mata: batas kanan sekaligus tinggi baris header
    private val own = IntArray(2)
    private val from = IntArray(2)
    private val title = IntArray(2)
    private val eye = IntArray(2)

    fun bind(lyrics: LyricsView, brandTitle: BrandTitleView, toggle: View) {
        source = lyrics
        brand = brandTitle
        button = toggle
        lyrics.header = this
    }

    override fun onDraw(canvas: Canvas) {
        val lyrics = source ?: return
        val name = brand ?: return
        val toggle = button ?: return
        val f = lyrics.headerProgress
        val density = resources.displayMetrics.density
        getLocationInWindow(own)
        lyrics.getLocationInWindow(from)
        name.getLocationInWindow(title)
        toggle.getLocationInWindow(eye)
        val startX = from[0] + lyrics.width / 2f
        val startY = from[1] + lyrics.activeCenter
        var again = lyrics.drawCrawl(
            canvas, startX - own[0],
            eye[1] + toggle.height + 4f * density - own[1],
            from[1] - own[1].toFloat(),
            (from[1] + lyrics.height - own[1]).toFloat(),
            startY - own[1]
        )
        if (f <= 0.001f) {
            if (again) postInvalidateOnAnimation()
            return
        }
        // ujung judul atau maskot "L", mana yang lebih kanan
        val occupied = maxOf(name.letterLeft("Equalizer".length), name.seatX + name.mascotSize * 0.65f)
        val left = title[0] + occupied + 10f * density
        val right = eye[0] - 6f * density
        val slot = (right - left).toInt()
        if (slot <= 0) return
        val q = f * (2f - f) // ukuran dan posisi datar lebih cepat mengecil agar tak menyentuh judul
        val x = startX + ((left + right) / 2f - startX) * q
        val y = startY + (eye[1] + toggle.height / 2f - startY) * f
        again = lyrics.drawDocked(canvas, x - own[0], y - own[1], slot, q) || again
        if (again) postInvalidateOnAnimation()
    }
}
