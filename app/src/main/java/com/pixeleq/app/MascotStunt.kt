package com.pixeleq.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.Rect
import android.media.AudioManager
import android.os.SystemClock
import android.view.ViewGroup
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

private const val ACTIVE_LENGTH = 5000L
private const val QUIET_LENGTH = 4800L

// ================= TRAMPOLIN (ms) =================
private const val JUMP_OFF = 350f      // lepas dari judul
private const val CONTACT_MS = 270f    // lama kaki menapak tiap pantulan
private const val LAND_1 = 1150f       // bar A
private const val LAND_2 = 2120f       // bar A lagi
private const val LAND_3 = 3090f       // bar B
private const val HOME_AT = 4260f      // kembali duduk di judul
private const val PRESS_DP = 6f        // seberapa dalam bar tertekan
private const val REBOUND_DP = 5f      // seberapa tinggi bar membal
private const val SUPPORT_LEVEL = 0.45f
private const val NARROW_STANCE = 0.4f

private const val POLL_MS = 500L
private const val SILENT_POLLS = 3 // jeda antar lagu tidak dianggap berhenti
private const val SLEEP_CHANCE = 0.18f

/** Sekali aksi dari judul ke visualizer dan kembali. Tidak menangkap sentuhan. */
@SuppressLint("ViewConstructor")
private class StuntView(
    context: Context,
    brand: BrandTitleView,
    visualizer: MiniVisualizerView,
    private val lively: Boolean,
    private val onClosed: () -> Unit // juga dipanggil saat dibatalkan
) : MascotStage(context, brand, visualizer, if (lively) ACTIVE_LENGTH else QUIET_LENGTH, {}) {
    private val startedAt = IntArray(2)
    private val now = IntArray(2)
    // bar pijakan, dipilih sekali saat aksi dimulai lalu dikunci
    private var barA = -1
    private var barB = -1

    init {
        visualizer.getLocationInWindow(startedAt)
    }

    override fun onTick() {
        // layar di-scroll atau tata letak bergeser: batalkan agar tidak meleset
        visualizer.getLocationInWindow(now)
        if (brand.collapse > 0.01f || abs(now[1] - startedAt[1]) > 2) post { cancel() }
        if (lively) pushBars()
    }

    private fun pickBars() {
        if (barA >= 0) return
        // bagian tengah-kanan, di bawah tempat duduk maskot
        val middle = visualizer.barCount * 2 / 5..visualizer.barCount * 4 / 5
        barA = middle.maxByOrNull { visualizer.barSteadiness(it) } ?: middle.first
        barB = middle.filter { abs(it - barA) >= 3 }
            .maxByOrNull { visualizer.barSteadiness(it) } ?: barA
    }

    /** Tekanan bar akibat satu pijakan yang mulai pada [land]: turun, lalu membal naik. */
    private fun pressAt(land: Float): Float {
        val off = land + CONTACT_MS
        if (t < land || t > off + 260f) return 0f
        if (t > off) return -dp(REBOUND_DP) * cos(seg(off, off + 260f) * PI.toFloat() / 2f)
        val q = seg(land, off)
        return if (q < 0.65f) dp(PRESS_DP) * hill(q / 0.65f)
        else -dp(REBOUND_DP) * hill((q - 0.65f) / 0.7f)
    }

    private fun supportFor(first: Float, last: Float) = SUPPORT_LEVEL *
        seg(first - 400f, first) * (1f - seg(last + CONTACT_MS + 100f, last + CONTACT_MS + 500f))

    private fun pushBars() {
        pickBars()
        visualizer.setBarPress(barA, pressAt(LAND_1) + pressAt(LAND_2), supportFor(LAND_1, LAND_2))
        visualizer.setBarPress(barB, pressAt(LAND_3), supportFor(LAND_3, LAND_3))
    }

    override fun cleanUp() {
        visualizer.releaseBars()
        brand.showMascot = true
        onClosed()
    }

    override fun onDraw(canvas: Canvas) {
        val color = brand.mascotColor
        val origin = at(brand, 0f, 0f)
        brand.fillSitting(pose, SystemClock.uptimeMillis())
        pose.x += origin.x
        pose.y += origin.y
        val seat = PointF(pose.x, pose.y)
        val viz = at(visualizer, 0f, 0f)
        fun bar(fraction: Float) = vizTop(viz.x + visualizer.width * fraction)
        if (lively) drawBounce(seat) else if (!drawTeleport(canvas, seat, bar(0.66f), color)) return
        painter.draw(canvas, pose, color, brand.mascotFace)
    }

    private fun freePose() {
        val size = pose.size
        pose.reset()
        pose.size = size
        pose.wearHeadset()
    }

    /** Titik kaki tepat di tengah puncak bar ke-[index], koordinat overlay. */
    private fun barSpot(index: Int): PointF {
        val origin = at(visualizer, 0f, 0f)
        return PointF(
            origin.x + visualizer.getBarCenterX(index),
            origin.y + visualizer.getBarTopY(index))
    }

    /** Judul -> bar A -> bar A -> bar B -> judul, seperti di atas trampolin. */
    private fun drawBounce(seat: PointF) {
        pickBars()
        when {
            t < JUMP_OFF -> squash(hill(seg(0f, JUMP_OFF)) * 0.18f) // ancang-ancang
            t < LAND_1 -> fly(seat, barSpot(barA), JUMP_OFF, LAND_1, dp(40f), fromSeat = true)
            t < LAND_1 + CONTACT_MS -> stand(barA, LAND_1)
            t < LAND_2 -> fly(barSpot(barA), barSpot(barA), LAND_1 + CONTACT_MS, LAND_2, dp(34f))
            t < LAND_2 + CONTACT_MS -> stand(barA, LAND_2)
            t < LAND_3 -> fly(barSpot(barA), barSpot(barB), LAND_2 + CONTACT_MS, LAND_3, dp(34f))
            t < LAND_3 + CONTACT_MS -> stand(barB, LAND_3)
            t < HOME_AT ->
                fly(barSpot(barB), seat, LAND_3 + CONTACT_MS, HOME_AT, dp(55f), toSeat = true)
            else -> { // sudah pose duduk: kaki turun menjuntai sambil teredam
                pose.sit = move(HOME_AT, HOME_AT + 350f)
                squash(hill(seg(HOME_AT, HOME_AT + 400f)) * 0.2f)
            }
        }
    }

    /** Menapak: badan memipih saat bar tertekan, lalu meregang saat dipantulkan. */
    private fun stand(index: Int, land: Float) {
        freePose()
        pose.expression = Expression.EXCITED
        pose.stance = NARROW_STANCE
        val q = seg(land, land + CONTACT_MS)
        squash(if (q < 0.65f) 0.2f * hill(q / 0.65f) else -0.1f * seg(0.65f, 1f, q))
        val spot = barSpot(index)
        pose.x = spot.x
        pose.y = spot.y - feetDepth()
    }

    /** Melayang parabola. [a] dan [b] titik kaki (atau titik duduk di judul). */
    private fun fly(
        a: PointF, b: PointF, from: Float, to: Float, height: Float,
        fromSeat: Boolean = false, toSeat: Boolean = false
    ) {
        freePose()
        pose.expression = Expression.EXCITED
        val p = seg(from, to)
        squash(-0.1f * abs(1f - 2f * p) * ((1f - p) / 0.12f).coerceAtMost(1f))
        // kaki merapat di dekat bar, kembali normal di puncak lompatan dan dekat judul
        val open = if ((fromSeat && p < 0.5f) || (toSeat && p > 0.5f)) 1f else hill(p)
        pose.stance = mix(NARROW_STANCE, 1f, open)
        val startY = if (fromSeat) a.y else a.y - feetDepth()
        val endY = if (toSeat) b.y else b.y - feetDepth()
        pose.x = mix(a.x, b.x, p)
        pose.y = mix(startY, endY, p) - 4f * height * p * (1f - p)
        cheer(0.7f * hill(p))
    }

    /** Jarak telapak kaki di bawah titik badan, mengikuti squash. */
    private fun feetDepth() = pose.size * 0.065f * pose.sy

    /**
     * Visualizer diam: terpeleset, jatuh (FALLING), terbanting dan meringis (HURT),
     * lalu pecah dan tersusun lagi di judul. False bila tinggal serpihan saja.
     */
    private fun drawTeleport(canvas: Canvas, seat: PointF, floor: PointF, color: Int): Boolean {
        if (t < 450f) { // hampir terpeleset
            squash(hill(seg(0f, 450f)) * 0.18f)
            if (t >= 250f) pose.expression = Expression.FALLING
            return true
        }
        if (t >= 4400f) return true
        val size = pose.size
        val middle = size * 0.55f
        if (t < 1450f) {
            freePose()
            pose.expression = Expression.FALLING
            val p = seg(450f, 1450f)
            // terangkat sedikit, lalu jatuh makin cepat
            pose.x = mix(seat.x, floor.x, p)
            pose.y = mix(seat.y, floor.y, p * p) - dp(22f) * hill(min(1f, p * 2.2f))
            pose.rotation = sin(t * 0.018f) * 14f * hill(p)
            squash(-0.14f * p)
            val flail = sin(t * 0.03f) * 0.14f
            pose.leftHandX = -0.66f
            pose.leftHandY = -0.9f + flail
            pose.rightHandX = 0.66f
            pose.rightHandY = -0.9f - flail
            return true
        }
        if (t < 2800f) {
            hurtPose(floor)
            val fade = 1f - seg(1450f, 2500f)
            pose.x += sin(t * 0.09f) * dp(1.8f) * fade // getar kesakitan
            squash(0.34f * (1f - seg(1450f, 1900f)) + 0.08f)
            return true
        }
        val dissolve = seg(2800f, 3500f)
        painter.fragments(canvas, floor.x, floor.y - middle, size, dissolve, color)
        if (t >= 3500f) {
            val build = seg(3500f, 4300f)
            painter.fragments(canvas, seat.x, seat.y - middle, size, 1f - ease(build), color)
            pose.alpha = ((build - 0.7f) / 0.3f).coerceIn(0f, 1f)
            return true
        }
        hurtPose(floor)
        pose.alpha = 1f - (dissolve * 3f).coerceAtMost(1f)
        return true
    }

    private fun hurtPose(floor: PointF) {
        freePose()
        pose.expression = Expression.HURT
        pose.x = floor.x
        pose.y = floor.y
    }
}

/** Menjadwalkan aksi idle tiap 12-20 detik selama layar aktif dan header terbuka. */
class StuntDirector(
    private val activity: Activity,
    private val brand: BrandTitleView,
    private val visualizer: MiniVisualizerView
) {
    private var stunt: StuntView? = null
    private var running = false
    private var glitch: GlitchView? = null
    private val next = Runnable { perform() }

    private val prefs = Prefs(activity.applicationContext)
    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var mood: MoodView? = null
    private var playing: Boolean? = null // null = belum pernah dicek
    private var silent = 0
    private var asleep = false
    private val poll = object : Runnable {
        override fun run() {
            watch()
            if (running) brand.postDelayed(this, POLL_MS)
        }
    }

    private val jumpPaused get() = prefs.pauseMascotJumpOnLyrics && LyricsController.lyricsActive

    private fun watch() {
        val active = audio.isMusicActive
        silent = if (active) 0 else silent + 1
        val before = playing
        val now = active || (before == true && silent < SILENT_POLLS)
        playing = now
        if (before == null && !now && !sleepRolled) {
            sleepRolled = true
            asleep = Random.nextFloat() < SLEEP_CHANCE
        }
        val started = before == false && now
        if (!now) mood?.calm()
        if (jumpPaused) stunt?.cancel()
        if (brand.egg || !brand.motionEnabled) {
            mood?.cancel()
            return
        }
        if (now && !started) {
            if (mood?.waking != true) mood?.cancel()
            return
        }
        if (!now) stunt?.cancel()
        if (mood == null) showMood()
        if (started) {
            mood?.wake()
            asleep = false
        }
    }

    private fun showMood() {
        if (!brand.showMascot || brand.collapse >= 0.01f || brand.width == 0) return
        val view = MoodView(activity, brand, visualizer, asleep) { mood = null }
        mood = view
        activity.findViewById<ViewGroup>(android.R.id.content).addView(view)
        view.post {
            if (mood !== view) return@post
            brand.showMascot = false
            view.start()
        }
    }

    fun start() {
        if (running) return
        running = true
        schedule()
        brand.post(poll)
    }

    fun stop() {
        running = false
        brand.removeCallbacks(next)
        brand.removeCallbacks(poll)
        mood?.cancel()
        mood = null
        stunt?.cancel()
        stunt = null
        glitch?.let { (it.parent as? ViewGroup)?.removeView(it) }
        glitch = null
        brand.cancelDroidIdle()
    }

    private companion object {
        var sleepRolled = false // undian tidur cukup sekali per proses aplikasi
    }

    private fun schedule() {
        brand.removeCallbacks(next)
        if (running) brand.postDelayed(next,
            if (brand.egg) Random.nextLong(35_000L, 70_000L) else Random.nextLong(12_000L, 20_000L))
    }

    private fun perform() {
        val area = Rect()
        val ready = activity.hasWindowFocus() && brand.motionEnabled && brand.showMascot &&
            brand.collapse < 0.01f && visualizer.getGlobalVisibleRect(area) &&
            area.height() == visualizer.height
        if (!ready || mood != null || playing == false) return schedule()
        if (!brand.egg && jumpPaused) return schedule()
        if (brand.egg) {
            if (Random.nextBoolean()) {
                brand.playPanel()
            } else {
                brand.playGlitch()
                glitch = GlitchView(activity).also {
                    activity.findViewById<ViewGroup>(android.R.id.content).addView(it)
                }
            }
            return schedule()
        }
        val view = StuntView(activity, brand, visualizer, visualizer.hasSignal) {
            stunt = null
            schedule()
        }
        stunt = view
        activity.findViewById<ViewGroup>(android.R.id.content).addView(view)
        view.post {
            if (stunt !== view) return@post
            brand.showMascot = false
            view.start()
        }
    }
}