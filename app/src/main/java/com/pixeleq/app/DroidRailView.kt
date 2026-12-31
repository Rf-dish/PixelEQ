package com.pixeleq.app

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.slider.Slider
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

// ================= TEMPO (ms; makin besar makin santai) =================
private const val POP_MS = 450f
private const val STAGGER_MS = 110f
private const val REACH_FROM = 500f   // tangan meraih ke belakang badan
private const val REACH_TO = 950f
private const val PULL_TO = 1550f     // tuas sudah ditarik ke depan
private const val PAN_MS = 600f       // kamera dan scroll menuju kartu slider
private const val MOVE_TO = 2100f     // slider sampai di target
private const val PUSH_END = 2400f
private const val FALL_END = 2400f
private const val RETURN_MS = 800f
private const val ZOOM = 0.2f         // tambahan skala saat zoom penuh

/**
 * Robot mini di ujung kanan baris label frekuensi. Overlay ini tidak menangkap sentuhan.
 * IDLE (Auto) -> PUSH (profil dipilih, kamera menyorot) -> FALL -> RETURN -> hilang.
 * [bands] berisi pasangan label + slider.
 */
@SuppressLint("ViewConstructor")
class DroidRailView(
    context: Context,
    private val sliders: List<Slider>,
    private val scene: View,
    private val bands: ViewGroup,
    private val chips: View,
    private val appbar: AppBarLayout,
    private val onGone: () -> Unit
) : View(context) {
    private enum class Phase { IDLE, PUSH, FALL, RETURN }

    private var phase = Phase.IDLE
    private var since = SystemClock.uptimeMillis()
    private var born = since
    private val from = FloatArray(sliders.size)
    private val to = FloatArray(sliders.size)
    private val pulledAtPush = FloatArray(sliders.size)
    private var styles = List(sliders.size) { 0 }
    private var camera = 0f // 0 = normal, 1 = zoom penuh
    private var cameraStart = 0f
    private var holdCamera = false // tetap zoom sampai jatuhnya selesai

    // posisi layar sebelum kamera bergeser, untuk dikembalikan
    private var panned = false
    private var savedScroll = 0
    private var savedExpanded = true
    private var scrolling: ObjectAnimator? = null

    private val droid = DroidPainter()
    private val pose = Pose()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val density = resources.displayMetrics.density
    private val mine = IntArray(2)
    private val spot = IntArray(2)

    /** True selama robot yang menggerakkan slider. */
    val driving get() = phase == Phase.PUSH

    /** True bila robot sedang jatuh atau sudah dalam perjalanan pergi. */
    val leaving get() = phase == Phase.FALL || phase == Phase.RETURN

    private fun dp(v: Float) = v * density
    private fun seg(a: Float, b: Float, t: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)
    private fun glide(a: Float, b: Float, t: Float) = droidEase(seg(a, b, t))
    private fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p
    private fun overshoot(p: Float): Float {
        val q = p - 1f
        return 1f + q * q * (2.7f * q + 1.7f)
    }

    private fun age(i: Int, now: Long) = (now - born).toFloat() - i * STAGGER_MS

    private fun enter(next: Phase) {
        phase = next
        since = SystemClock.uptimeMillis()
        cameraStart = camera
        postInvalidateOnAnimation()
    }

    /** Auto diaktifkan: pop dengan percikan, lalu tarik tuas. */
    fun appear() {
        enter(Phase.IDLE)
        born = since
        restoreView()
    }

    /** Profil dipilih. Aman dipanggil di tengah animasi: mulai lagi dari posisi sekarang. */
    fun push(target: FloatArray) {
        val now = SystemClock.uptimeMillis()
        val fallen = phase == Phase.FALL || phase == Phase.RETURN
        for (i in sliders.indices) {
            from[i] = sliders[i].value
            to[i] = target[i].coerceIn(sliders[i].valueFrom, sliders[i].valueTo)
            pulledAtPush[i] = if (fallen) 0f else glide(REACH_TO, PULL_TO, age(i, now))
        }
        if (fallen) born = now // muncul lagi dengan pop, bukan meloncat ke tempat
        enter(Phase.PUSH)
        panToCard()
    }

    /** [hold] = biarkan kamera menyorot sampai semua robot jatuh. */
    fun drop(hold: Boolean = false) {
        if (phase == Phase.FALL || phase == Phase.RETURN) return
        styles = List(sliders.size) { it % 3 }.shuffled(Random)
        holdCamera = hold
        enter(Phase.FALL)
        if (!hold) restoreView()
    }

    fun dismiss() {
        phase = Phase.RETURN
        applyCamera(0f)
        restoreView()
        val host = parent as? ViewGroup ?: return
        host.removeView(this)
        onGone()
    }

    // ---------------- Kamera ----------------

    private fun scroller(): NestedScrollView? {
        var view = bands.parent
        while (view != null && view !is NestedScrollView) view = view.parent
        return view as? NestedScrollView
    }

    private fun scrollTo(scroll: NestedScrollView, y: Int) {
        scrolling?.cancel()
        scrolling = ObjectAnimator.ofInt(scroll, "scrollY", scroll.scrollY, y).apply {
            duration = PAN_MS.toLong()
            interpolator = DROID_CURVE
            start()
        }
    }

    /** Geser layar: header menciut dan baris preset + kartu slider naik ke atas. */
    private fun panToCard() {
        val scroll = scroller() ?: return
        if (!panned) {
            panned = true
            savedScroll = scroll.scrollY
            savedExpanded = appbar.top > -appbar.totalScrollRange / 2
        }
        appbar.setExpanded(false, true)
        val row = chips.parent as View
        scrollTo(scroll, (row.top - dp(4f).toInt()).coerceAtLeast(0))
    }

    private fun restoreView() {
        if (!panned) return
        panned = false
        appbar.setExpanded(savedExpanded, true)
        scroller()?.let { scrollTo(it, savedScroll) }
    }

    /**
     * Zoom ke kartu slider. Digeser secukupnya agar robot di tepi kanan tetap terlihat,
     * dan zoom dibatasi di layar lebar agar label di kiri tidak terpotong.
     */
    private fun applyCamera(k: Float) {
        camera = k
        val fit = if (bands.width > 0) (scene.width - dp(16f)) / bands.width - 1f else ZOOM
        val z = 1f + min(ZOOM, fit.coerceAtLeast(0f)) * k
        var tx = 0f
        var ty = 0f
        if (k > 0f && scene.scaleX > 0f) {
            scene.getLocationInWindow(mine)
            bands.getLocationInWindow(spot)
            val bandsLeft = (spot[0] - mine[0]) / scene.scaleX
            val left = bandsLeft - dp(24f) // tepi kartu
            val right = bandsLeft + bands.width
            chips.getLocationInWindow(spot)
            val top = (spot[1] - mine[1]) / scene.scaleY
            tx = min(-(z - 1f) * left, scene.width - dp(8f) - z * right)
                .coerceIn(scene.width * (1f - z), 0f)
            ty = (-(z - 1f) * top).coerceIn(scene.height * (1f - z), 0f)
        }
        scene.pivotX = 0f
        scene.pivotY = 0f
        scene.scaleX = z
        scene.scaleY = z
        scene.translationX = tx
        scene.translationY = ty
    }

    // ---------------- Gambar ----------------

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        var t = (now - since).toFloat()
        if (phase == Phase.PUSH) {
            val p = glide(PAN_MS, MOVE_TO, t)
            for (i in sliders.indices) {
                sliders[i].value = (from[i] + (to[i] - from[i]) * p)
                    .coerceIn(sliders[i].valueFrom, sliders[i].valueTo)
            }
            if (t >= PUSH_END) {
                drop(hold = true)
                t = 0f
            }
        }
        if (phase == Phase.FALL && t >= FALL_END) {
            enter(Phase.RETURN)
            restoreView()
            t = 0f
        }
        when (phase) {
            Phase.PUSH -> applyCamera(mix(cameraStart, 1f, glide(0f, PAN_MS, t)))
            Phase.FALL -> applyCamera(
                if (holdCamera) cameraStart else cameraStart * (1f - glide(0f, RETURN_MS, t)))
            Phase.IDLE, Phase.RETURN ->
                applyCamera(cameraStart * (1f - glide(0f, RETURN_MS, t)))
        }
        if (phase == Phase.RETURN) {
            if (t >= RETURN_MS) post { if (phase == Phase.RETURN) dismiss() }
            else postInvalidateOnAnimation()
            return
        }

        getLocationInWindow(mine)
        val originX = mine[0]
        val originY = mine[1]
        val z = scene.scaleX
        canvas.save()
        if (phase != Phase.FALL) {
            appbar.getLocationInWindow(spot)
            canvas.clipRect(0f, spot[1] - originY + appbar.height * z, width.toFloat(), height.toFloat())
        }
        for (i in sliders.indices) {
            val label = bands.getChildAt(2 * i) as? TextView ?: continue
            label.getLocationInWindow(spot)
            // kaki di garis bawah label, di ujung kanan baris (tuas ikut di dalam kartu)
            val x = spot[0] - originX + (label.width - dp(27f)) * z
            val y = spot[1] - originY + label.height * z
            drawDroid(canvas, i, x, y, z, now)
        }
        canvas.restore()
        postInvalidateOnAnimation()
    }

    private fun drawDroid(canvas: Canvas, i: Int, x: Float, y: Float, z: Float, now: Long) {
        val t = (now - since).toFloat()
        val age = age(i, now)
        if (age < 0f) return
        val slider = sliders[i]
        val frac = (slider.value - slider.valueFrom) / (slider.valueTo - slider.valueFrom)

        pose.reset()
        pose.size = dp(22f) * z * overshoot(seg(0f, POP_MS, age))
        pose.x = x
        pose.y = y

        var reach = glide(REACH_FROM, REACH_TO, age)
        var pull = glide(REACH_TO, PULL_TO, age)
        var tilt = 0f
        var alpha = 1f
        var effort = 0f // 0..1: tenaga saat menggeser slider
        var beat = sin(now * 0.003f + i * 1.3f) // ayunan lengan
        when (phase) {
            Phase.PUSH -> {
                // bila profil dipilih sebelum tuas keluar, tuas dikeluarkan selagi kamera bergeser
                pull = maxOf(pull, pulledAtPush[i], glide(0f, PAN_MS, t))
                reach = maxOf(reach, pull)
                val dir = ((to[i] - from[i]) / 3f).coerceIn(-1f, 1f)
                val work = seg(PAN_MS, MOVE_TO, t)
                effort = sin(work * PI.toFloat())
                // tiga kali tarik-dorong selama slider bergerak
                val stroke = sin(work * 6f * PI.toFloat())
                tilt = (dir * 28f + stroke * 18f) * effort +
                    beat * 7f * (1f - seg(0f, PAN_MS, t))
                beat = mix(beat * 0.3f, stroke, effort)
                pose.x += dir * dp(3f) * z * effort
                if (effort > 0.05f) pose.walk = now * 0.008f
            }
            Phase.FALL -> {
                alpha = 1f - seg(0f, 250f, t)
                reach = 1f
                pull = 1f
            }
            else -> {
                // santai: tuas sesekali digoyang pelan oleh tangannya
                tilt = beat * 7f * pull
                beat *= 0.3f
            }
        }

        val leverX = mix(x, x + dp(19f) * z, pull)
        val leverY = y - dp(6f) * z

        if (phase == Phase.FALL) {
            if (alpha > 0f) lever(canvas, leverX, leverY, z, frac, 0f, 1f, alpha)
            fall(styles[i], t - i * 90f, z)
            droid.draw(canvas, pose)
        } else {
            pose.rotation = tilt * 0.3f + sin(now * 0.0025f + i) * 1.5f
            pose.lookX = if (reach > 0f) 0.8f else 0f
            if ((now + i * 700L) % 3400L < 140L) pose.expression = Expression.BLINK

            // tangan kiri ikut mengayun sebagai penyeimbang
            pose.setHand(-1, -0.48f - 0.12f * effort, -0.3f - 0.28f * effort - 0.2f * beat)

            // tangan kanan: santai -> ke belakang badan -> ikut gagang tuas
            var behind = 0
            if (reach > 0f) {
                val angle = tilt * PI.toFloat() / 180f
                val knob = pose.toLocal(
                    leverX + sin(angle) * dp(14f) * z, leverY - cos(angle) * dp(14f) * z)
                val backX = mix(0.45f, 0.08f, reach)
                val backY = mix(-0.3f, -0.42f, reach)
                pose.setHand(1, mix(backX, knob.x, pull), mix(backY, knob.y, pull))
                if (reach > 0.35f && pull < 0.45f) behind = 1
            }
            // selagi masih di belakang, tuas digambar sebelum badan
            if (pull < 0.45f && pull > 0f) lever(canvas, leverX, leverY, z, frac, tilt, pull, pull)
            droid.draw(canvas, pose, behind)
            if (pull >= 0.45f) {
                lever(canvas, leverX, leverY, z, frac, tilt, pull, pull)
                val hand = pose.toWorld(pose.handX(1), pose.handY(1))
                fill(EasterEgg.GREEN, 1f)
                canvas.drawCircle(hand.x, hand.y, dp(2.2f) * z, paint)
            }
        }

        if (age < 700f) sparks(canvas, i, age / 700f, z)
    }

    private fun fill(color: Int, alpha: Float) {
        paint.color = color
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
    }

    /** Tuas berporos roda gigi. [out] 0..1: membesar sambil berputar saat ditarik keluar. */
    private fun lever(
        canvas: Canvas, x: Float, y: Float, z: Float, frac: Float,
        tilt: Float, out: Float, alpha: Float
    ) {
        canvas.save()
        canvas.translate(x, y)
        val scale = z * (0.3f + 0.7f * out)
        canvas.scale(scale, scale)
        canvas.rotate(-130f * (1f - out))

        fill(Color.rgb(150, 158, 170), alpha)
        for (k in 0 until 8) {
            val a = k * PI.toFloat() / 4f + frac * 8f
            canvas.drawCircle(cos(a) * dp(5.5f), sin(a) * dp(5.5f), dp(1.7f), paint)
        }
        canvas.drawCircle(0f, 0f, dp(5f), paint)

        canvas.rotate(tilt)
        paint.strokeWidth = dp(2.5f)
        canvas.drawLine(0f, 0f, 0f, -dp(14f), paint)
        fill(EasterEgg.GREEN, alpha)
        canvas.drawCircle(0f, -dp(14f), dp(3f), paint)
        canvas.drawCircle(0f, 0f, dp(1.8f), paint)
        canvas.restore()
    }

    /** Percikan kembang api mini saat muncul. */
    private fun sparks(canvas: Canvas, seed: Int, p: Float, z: Float) {
        val out = 1f - (1f - p) * (1f - p)
        for (k in 0 until 10) {
            val a = k * PI.toFloat() / 5f + seed
            val r = dp(24f) * z * out
            fill(if (k % 2 == 0) EasterEgg.GREEN else Color.WHITE, 1f - p)
            canvas.drawCircle(pose.x + cos(a) * r,
                pose.y - dp(11f) * z + sin(a) * r + dp(12f) * p * p, dp(2f) * (1f - p * 0.5f), paint)
        }
    }

    /** 0 = salto belakang, 1 = terjungkal, 2 = jatuh ala kartun (badan dulu, kepala menyusul). */
    private fun fall(style: Int, time: Float, z: Float) {
        val t = time.coerceAtLeast(0f)
        val depth = height * 1.2f
        val startX = pose.x
        val startY = pose.y
        when (style) {
            0 -> {
                val flip = glide(350f, 1200f, t)
                val down = seg(550f, 2000f, t)
                pose.x = startX - dp(10f) * z * glide(0f, 350f, t) - dp(30f) * z * down
                pose.y = startY - dp(52f) * z * sin(flip * PI.toFloat()) + depth * down * down
                pose.rotation = -360f * flip
                pose.sy = 1f - 0.16f * sin(seg(100f, 350f, t) * PI.toFloat())
            }
            1 -> {
                val p = seg(200f, 2000f, t)
                pose.x = startX - dp(48f) * z * droidEase(p)
                pose.y = startY + depth * p * p * p
                pose.rotation = -(25f * glide(0f, 500f, t) + 380f * p * p)
                val flail = sin(t * 0.022f) * 0.12f
                val raise = glide(0f, 350f, t)
                pose.setHand(-1, -0.55f, mix(-0.3f, -1.0f + flail, raise))
                pose.setHand(1, 0.55f, mix(-0.3f, -1.0f - flail, raise))
                pose.expression = Expression.BLINK
            }
            else -> {
                val step = seg(0f, 650f, t)
                pose.x = startX - dp(24f) * z * droidEase(step)
                if (step > 0f && step < 1f) pose.walk = step * 3f * PI.toFloat() + 0.001f
                pose.lookY = glide(700f, 900f, t)
                val p = seg(1100f, 2100f, t)
                pose.y = startY + depth * p * p
                // kepala tertinggal, lalu menyusul dengan sedikit overshoot
                val q = seg(1100f, 2100f, min(t, 1350f))
                val lag = depth * q * q * (1f - overshoot(seg(1350f, 1850f, t)))
                pose.headY = if (pose.size > 0f) -lag / pose.size else 0f
            }
        }
    }
}
