package com.pixeleq.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.widget.SwitchCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/** Pengali tempo seluruh intro: makin besar makin santai. 1.0 = sekitar 52 detik. */
private const val TIME_SCALE = 1.0f

// ================= NASKAH (waktu adegan, ms) =================
private const val SCENE_LENGTH = 52_400f

// Babak 1: sorotan, ancang-ancang, lompat
private const val JUMP = 4400f       // 'E' lepas dari kata
private const val LAND = 5900f       // mendarat di visualizer
private const val BOUNCE = 6300f     // tiga pantulan, masing-masing BOUNCE_MS
private const val BOUNCE_MS = 650f
private const val COIL = 8250f       // membungkuk sebelum terlempar
private const val LAUNCH = 8900f
private const val IMPACT = 9600f     // menembus tepi kanan
private const val EXITED = 9900f

// Babak 2: muncul lagi dan berjalan pelan
private const val PEEK = 10_900f
private const val STEP_IN = 12_100f
private const val RUB = 12_900f
private const val SHAKE_HEAD = 14_400f
private const val WALK_A = 14_900f
private const val WALK_B = 17_100f

// Babak 3: ambil 'l', bengkokkan, pasang earcup satu per satu
private const val GRAB_L = 21_000f
private const val BUILD = 27_400f    // tiba di tempat kerja, 'l' dipegang dua tangan
private const val SNAP = 30_500f     // akhirnya melengkung
private const val SET_DOWN = 31_400f // band ditaruh
private const val GRAB_1 = 32_900f   // tombol pertama tergenggam
private const val CUP_R = 34_700f    // earcup kanan terpasang
private const val GRAB_2 = 36_500f   // tombol kedua tergenggam
private const val SWAP = 37_450f     // dioper ke tangan kiri
private const val CUP_L = 38_300f    // earcup kiri terpasang
private const val PICK = 38_700f     // headset diangkat
private const val WEAR = 41_400f

// Babak 4: nyalakan EQ, pilih Auto, lalu pulang bertengger
private const val TOUR = 42_100f
private const val EQ_ON = 44_600f   // tangan menyalakan Global equalizer
private const val AUTO_ON = 47_200f // chip Auto diketuk
private const val HOME = 49_900f    // satu gerakan halus ke "quaizer"
private const val SEATED = 51_500f
private const val HOLD_L = 0.5f      // titik genggam pada 'l', dari garis dasar (x ukuran teks)

private const val SHAKE_MS = 350f    // getaran kamera (waktu nyata)
private const val ZOOM_CLOSE = 1.9f  // zoom saat menyorot 'E'
private const val ZOOM_FOLLOW = 1.6f // zoom saat mengikuti 'E'

/** Batang headset saat dirakit: ujung kiri [a], titik lengkung [c], ujung kanan [b]. */
private class Rod(val a: PointF, val c: PointF, val b: PointF, val half: Float) {
    fun along(q: Float): PointF {
        val p = 1f - q
        return PointF(
            p * p * a.x + 2f * p * q * c.x + q * q * b.x,
            p * p * a.y + 2f * p * q * c.y + q * q * b.y
        )
    }
}

/** Posisi huruf 'E' pada satu saat. */
private class Motion(
    val x: Float, val y: Float, val turn: Float = 0f, val squeeze: Float = 0f
)

/**
 * Intro sekali jalan. Posisi dihitung dari waktu dan posisi view asli tiap frame.
 * Kamera virtual menggeser overlay dan layar utama dengan transformasi yang sama,
 * lalu dikembalikan saat intro selesai atau dibatalkan. Perubahan setelan tidak dilakukan
 * di sini: [onEnableEq] dan [onSelectAuto] dipanggil tepat saat maskot menyentuhnya.
 */
@SuppressLint("ViewConstructor")
class IntroView(
    context: Context,
    brand: BrandTitleView,
    visualizer: MiniVisualizerView,
    private val miniPlayer: View,
    private val leftSwitch: SwitchCompat,
    private val rightSwitch: SwitchCompat,
    private val masterSwitch: SwitchCompat,
    private val onEnableEq: () -> Unit,
    private val onSelectAuto: () -> Unit,
    onDone: () -> Unit
) : MascotStage(context, brand, visualizer, (SCENE_LENGTH * TIME_SCALE).toLong(), onDone) {
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)

    private var eqEnabled = false
    private var autoSelected = false
    private var autoSpot: PointF? = null // dikunci: chip melebar setelah terpilih

    // Kamera virtual
    private var scene: View? = null // layar utama di bawah overlay
    private var zoom = 1f
    private var camX = 0f
    private var camY = 0f

    // Vignette: satu shader dipakai ulang, hanya matriksnya yang berubah
    private val shade = RadialGradient(
        0f, 0f, 1000f,
        intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(240, 0, 0, 0)),
        floatArrayOf(0f, 0.36f, 1f), Shader.TileMode.CLAMP
    )
    private val shadeMatrix = Matrix()
    private val vignette = Paint()
    private var spotX = 0f
    private var spotY = 0f

    // Sentuhan ditahan agar layar tidak bergeser selama intro
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun sceneTime(elapsed: Float) = elapsed / TIME_SCALE

    override fun onTick() {
        visualizer.simulating = t >= 3600f && t < 10_200f
        brand.closeE = move(5600f, 7000f)
        brand.showL = t < GRAB_L
        brand.closeL = move(23_400f, 24_400f)
        brand.invalidate()
        miniPlayer.translationX = dp(56f) * (move(24_200f, 24_800f) - move(SEATED - 200f, SEATED + 400f))
        updateCamera()
        if (!eqEnabled && t >= EQ_ON) {
            eqEnabled = true
            onEnableEq()
        }
        if (!autoSelected && t >= AUTO_ON) {
            autoSelected = true
            onSelectAuto()
        }
    }

    override fun cleanUp() {
        visualizer.simulating = false
        miniPlayer.translationX = 0f
        zoom = 1f
        camX = 0f
        camY = 0f
        applyCamera()
    }

    // ---------------- Kamera ----------------

    private fun findScene(): View? {
        var view: View = brand
        while (view.parent !== parent) view = view.parent as? View ?: return null
        return view
    }

    private fun applyCamera() {
        val target = scene ?: return
        target.pivotX = 0f
        target.pivotY = 0f
        target.scaleX = zoom
        target.scaleY = zoom
        target.translationX = camX
        target.translationY = camY
    }

    private fun updateCamera() {
        if (width == 0 || height == 0) return
        if (scene == null) scene = findScene()
        val target = scene ?: return

        val shakeLength = SHAKE_MS / TIME_SCALE
        val shake = if (t >= IMPACT && t < IMPACT + shakeLength)
            1f - (t - IMPACT) / shakeLength else 0f

        val closeUp = mix(1f, ZOOM_CLOSE, move(800f, 3600f))
        val follow = mix(closeUp, ZOOM_FOLLOW, move(JUMP, LAND))
        zoom = mix(follow, 1f, move(IMPACT + shakeLength, 11_300f))

        // rata-rata beberapa saat ke belakang: kamera mengikuti dengan sedikit tertinggal
        var fx = 0f
        var fy = 0f
        val origin = at(visualizer, 0f, 0f)
        for (i in 0..4) {
            val m = letterMotion((t - i * 110f).coerceAtLeast(0f)) { fraction ->
                PointF(origin.x + visualizer.width * fraction, origin.y)
            }
            fx += m.x / 5f
            fy += (m.y - brand.textSize * 0.36f) / 5f
        }

        // jaga agar tepi layar utama tidak pernah terlihat, termasuk saat bergetar
        val ox = (target.left - left).toFloat()
        val oy = (target.top - top).toFloat()
        val margin = min(dp(10f), width * (zoom - 1f) / 2f)
        val marginY = min(dp(10f), height * (zoom - 1f) / 2f)
        camX = (width * 0.5f - (fx - ox) * zoom - ox)
            .coerceIn(width * (1f - zoom) + margin, -margin)
        camY = (height * 0.45f - (fy - oy) * zoom - oy)
            .coerceIn(height * (1f - zoom) + marginY, -marginY)
        spotX = ox + camX + (fx - ox) * zoom
        spotY = oy + camY + (fy - oy) * zoom

        if (shake > 0f) {
            val power = shake * shake
            camX += sin(t * 0.11f) * min(dp(10f), margin) * power
            camY += cos(t * 0.083f) * min(dp(7f), marginY) * power
        }
        applyCamera()
    }

    private fun drawVignette(canvas: Canvas) {
        val strength = move(600f, 2600f) * (1f - move(IMPACT, 10_700f))
        if (strength <= 0f) return
        val wide = hypot(width.toFloat(), height.toFloat()) * 3f
        var radius = mix(wide, dp(250f), move(600f, 3400f))
        radius = mix(radius, dp(420f), move(JUMP, LAND))
        shadeMatrix.setScale(radius / 1000f, radius / 1000f)
        shadeMatrix.postTranslate(spotX, spotY)
        shade.setLocalMatrix(shadeMatrix)
        vignette.shader = null // dipasang ulang agar matriks baru terbaca di Android 8
        vignette.shader = shade
        vignette.alpha = (255 * strength).toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignette)
    }

    // ---------------- Gambar ----------------

    override fun onDraw(canvas: Canvas) {
        val color = brand.mascotColor
        val target = scene
        val ox = if (target == null) 0f else (target.left - left).toFloat()
        val oy = if (target == null) 0f else (target.top - top).toFloat()

        canvas.save()
        canvas.translate(ox + camX, oy + camY)
        canvas.scale(zoom, zoom)
        canvas.translate(-ox, -oy)
        if (t < EXITED) drawLetterE(canvas, color)
        else if (t >= PEEK) drawMascotStory(canvas, color)
        painter.impact(canvas, width - dp(4f), wallPoint().y - brand.textSize * 0.36f,
            dp(52f), seg(IMPACT, IMPACT + 1300f), color)
        canvas.restore()

        drawVignette(canvas) // di ruang layar, tidak ikut di-zoom
    }

    private fun wallPoint() = PointF(width - dp(8f), at(visualizer, 0f, 0f).y - dp(20f))

    private fun vizAt(fraction: Float) =
        vizTop(at(visualizer, 0f, 0f).x + visualizer.width * fraction)

    /** Gerak 'E' pada saat [time]; [ground] = tinggi pijakan pada pecahan lebar visualizer. */
    private fun letterMotion(time: Float, ground: (Float) -> PointF): Motion {
        val home = at(brand, brand.letterLeft(0) + brand.letterWidth(0) / 2f, brand.baseY)
        val stops = floatArrayOf(0.34f, 0.48f, 0.62f, 0.74f)
        return when {
            time < JUMP -> { // dua kali meronta, lalu ancang-ancang panjang
                val shake = hill(seg(1400f, 2100f, time)) + 1.5f * hill(seg(2500f, 3300f, time)) +
                    0.5f * hill(seg(3900f, JUMP, time))
                Motion(
                    home.x + sin(time * 0.05f) * dp(1.4f) * shake,
                    home.y,
                    sin(time * 0.033f) * 5f * shake,
                    ease(seg(3300f, 4200f, time)) * 0.38f
                )
            }
            time < LAND -> {
                // melengkung ke atas dan ke kanan supaya tidak melintasi huruf judul
                val p = seg(JUMP, LAND, time)
                val end = ground(stops[0])
                val q = 1f - p
                Motion(
                    q * q * home.x + 2f * q * p * (home.x + dp(80f)) + p * p * end.x,
                    q * q * home.y + 2f * q * p * (home.y - dp(130f)) + p * p * end.y,
                    360f * ease(p),
                    -0.22f * hill(min(1f, p * 3f))
                )
            }
            time < BOUNCE -> {
                val end = ground(stops[0])
                Motion(end.x, end.y, squeeze = hill(seg(LAND, BOUNCE, time)) * 0.44f)
            }
            time < COIL -> {
                val k = ((time - BOUNCE) / BOUNCE_MS).toInt().coerceIn(0, 2)
                val p = seg(BOUNCE + k * BOUNCE_MS, BOUNCE + (k + 1) * BOUNCE_MS, time)
                val a = ground(stops[k])
                val b = ground(stops[k + 1])
                val contact = (1f - min(p, 1f - p) / 0.16f).coerceIn(0f, 1f)
                Motion(
                    mix(a.x, b.x, p),
                    mix(a.y, b.y, p) - 4f * dp(48f + 10f * (k % 2)) * p * (1f - p),
                    (b.x - a.x) / width * 60f * hill(p),
                    contact * 0.32f - (1f - contact) * 0.08f
                )
            }
            time < LAUNCH -> {
                val end = ground(stops[3])
                Motion(end.x, end.y, squeeze = ease(seg(COIL, LAUNCH - 100f, time)) * 0.42f)
            }
            else -> { // menghantam tepi kanan lalu tembus keluar
                val a = ground(stops[3])
                val wall = wallPoint()
                if (time < IMPACT) {
                    val p = seg(LAUNCH, IMPACT, time)
                    Motion(
                        mix(a.x, wall.x, p),
                        mix(a.y, wall.y, p) - 4f * dp(60f) * p * (1f - p),
                        540f * p,
                        -0.18f * hill(p)
                    )
                } else {
                    val p = seg(IMPACT, EXITED, time)
                    Motion(wall.x + dp(100f) * p, wall.y + dp(12f) * p, 540f + 180f * p, -0.2f)
                }
            }
        }
    }

    private fun drawLetterE(canvas: Canvas, color: Int) {
        val m = letterMotion(t, ::vizAt)
        drawGlyph(canvas, "E", m.x, m.y, m.turn, m.squeeze,
            ColorUtils.blendARGB(brand.titleColor, color, seg(1400f, 3800f)))
    }

    private fun drawGlyph(
        canvas: Canvas, letter: String, x: Float, y: Float,
        turn: Float, squeeze: Float, tint: Int
    ) {
        glyph.textSize = brand.textSize
        glyph.color = tint
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(1f + squeeze, 1f - squeeze)
        canvas.rotate(turn, 0f, -brand.textSize * 0.36f)
        canvas.drawText(letter, 0f, 0f, glyph)
        canvas.restore()
    }

    private fun blinking() {
        if (t % 3100f < 160f) pose.expression = Expression.BLINK
    }

    private fun drawMascotStory(canvas: Canvas, color: Int) {
        val s = dp(40f)
        val letterL = at(brand, brand.letterLeft(4) + brand.letterWidth(4) / 2f, brand.baseY)
        val landing = vizTop(width - dp(64f))
        val edge = PointF(width - s * 0.15f, landing.y)
        val midway = vizAt(0.60f)
        val belowL = vizTop(letterL.x + s * 1.2f)
        val onTitle = PointF(letterL.x + s * 0.62f, letterL.y - brand.textSize * 0.52f)
        val back = vizTop(letterL.x + dp(20f))
        val autoTop = at(leftSwitch, 0f, 0f).y - dp(6f)
        val card = PointF(width * 0.16f, autoTop)
        val bench = PointF(width * 0.40f, at(leftSwitch, 0f, leftSwitch.height.toFloat()).y)

        brand.fillSitting(pose, SystemClock.uptimeMillis())
        val seat = at(brand, pose.x, pose.y)
        val seatSize = pose.size

        pose.reset()
        pose.size = s
        pose.spin = t * 0.011f
        when {
            t < STEP_IN -> { // mengintip dari balik tepi kanan
                val p = move(PEEK, PEEK + 700f)
                pose.x = mix(width + s * 0.7f, edge.x, p)
                pose.y = edge.y
                pose.rotation = -16f + sin(t * 0.006f) * 4f
                pose.expression = Expression.DIZZY
            }
            t < RUB -> {
                walk(edge, landing, STEP_IN, RUB, 2, 0.7f)
                pose.expression = Expression.DIZZY
            }
            t < SHAKE_HEAD -> { // berdiri sempoyongan sambil gosok kepala
                pose.x = landing.x
                pose.y = landing.y
                val busy = hill(seg(RUB, SHAKE_HEAD)).coerceAtMost(0.5f) * 2f
                pose.rotation = -8f * busy + sin(t * 0.0045f) * 5f
                squash(0.07f * busy)
                if (t >= RUB + 200f && t < SHAKE_HEAD - 150f) {
                    pose.rightHandX = 0.2f + 0.14f * cos(t * 0.01f)
                    pose.rightHandY = -0.98f + 0.06f * sin(t * 0.01f)
                }
                pose.expression = Expression.DIZZY
            }
            t < WALK_A -> { // menggeleng agar sadar
                pose.x = landing.x
                pose.y = landing.y
                pose.rotation = sin(t * 0.03f) * 12f * hill(seg(SHAKE_HEAD, WALK_A))
                pose.expression = Expression.BLINK
            }
            t < WALK_B -> { // separuh jalan, pelan, lalu berhenti dan menoleh
                walk(landing, midway, WALK_A, 16_600f, 6, 0.75f)
                pose.lookX = -0.8f + 1.6f * hill(seg(16_600f, WALK_B))
                blinking()
            }
            t < 18_900f -> {
                walk(midway, belowL, WALK_B, 18_600f, 6, 0.75f)
                pose.lookX = -0.6f
                pose.lookY = -move(18_500f, 18_900f)
                blinking()
            }
            t < 20_600f -> { // ancang-ancang dan naik ke judul
                leap(belowL, onTitle, 19_350f, 20_250f, dp(36f))
                pose.lookY = -1f + seg(19_350f, 20_250f)
                if (t < 19_350f) pose.lookY = -1f
            }
            t < 22_900f -> { // genggam 'l', goyang, cabut, pandangi
                pose.x = onTitle.x
                pose.y = onTitle.y
                val grip = move(20_600f, GRAB_L)
                val pull = move(22_000f, 22_400f)
                val tug = hill(seg(GRAB_L, 22_000f)) * sin(t * 0.02f)
                val lean = grip * (1f - pull)
                pose.rotation = -12f * lean + tug * 6f + 10f * hill(seg(21_950f, 22_450f))
                squash(0.1f * lean)
                pose.lookX = -grip
                // dihitung setelah badan miring, jadi tangan tidak lepas saat bergoyang
                val hold = pose.toLocal(
                    letterL.x + tug * dp(1.5f), letterL.y - brand.textSize * HOLD_L)
                pose.setHand(-1,
                    mix(mix(pose.handX(-1), hold.x, grip), -0.62f, pull),
                    mix(mix(pose.handY(-1), hold.y, grip), -0.42f, pull))
                if (t >= GRAB_L && t < 22_000f) pose.expression = Expression.HURT // mengejan
                else if (t >= 22_200f) {
                    pose.expression = Expression.EXCITED
                    pose.lookX = -0.8f
                }
            }
            t < 24_950f -> { // turun ke visualizer, menunggu jalan dibuka
                leap(onTitle, back, 23_200f, 24_100f, dp(20f))
                pose.lookY = move(24_200f, 24_600f)
                pose.lookX = -0.5f * move(24_200f, 24_600f)
                blinking()
            }
            t < 26_400f -> {
                leap(back, card, 25_300f, 26_100f, dp(28f))
                blinking()
            }
            t < BUILD -> { // membawa 'l' ke tempat kerja
                walk(card, bench, 26_400f, BUILD, 6, 0.75f)
                pose.lookX = 0.5f
                blinking()
            }
            t < TOUR -> buildHeadset(bench)
            t < 45_650f -> turnOnEq(bench)
            t < 46_800f -> { // satu lompatan turun ke chip Auto
                leap(masterStand(), autoStand(bench), 46_000f, 46_800f, dp(30f), 0.7f)
                pose.lookY = 0.8f
                pose.lookX = -0.7f
                blinking()
            }
            t < 47_800f -> { // ketuk Auto
                val spot = autoStand(bench)
                pose.x = spot.x
                pose.y = spot.y
                val tap = move(46_850f, AUTO_ON) - move(AUTO_ON + 150f, AUTO_ON + 450f)
                pose.lookY = 0.9f
                pose.lookX = 0.7f
                pose.rotation = 8f * tap
                squash(0.12f * tap)
                chip(R.id.chipAuto)?.let {
                    reachHand(1, at(it, it.width / 2f, it.height * 0.3f), tap)
                }
                if (t >= AUTO_ON) pose.expression = Expression.EXCITED else blinking()
            }
            t < HOME -> { // jalan mendatar ke kanan di atas deretan chip
                val from = autoStand(bench)
                val to = PointF(chipStand(R.id.chipBass, from).x.coerceAtLeast(from.x), from.y)
                walk(from, to, 47_800f, 49_600f, 9, 0.75f)
                pose.lookX = 0.8f - 1.6f * move(49_600f, HOME)
                pose.lookY = -move(49_600f, HOME)
                squash(0.16f * hill(seg(49_600f, HOME)))
                blinking()
            }
            t < SEATED -> { // melayang sekali, halus, ke atas "quaizer"
                val auto = autoStand(bench)
                val fromX = chipStand(R.id.chipBass, auto).x.coerceAtLeast(auto.x)
                val p = move(HOME, SEATED)
                pose.x = mix(fromX, seat.x, p)
                pose.y = mix(auto.y, seat.y, p) - dp(36f) * hill(p)
                pose.rotation = -8f * hill(p)
                pose.size = mix(s, seatSize, p)
                cheer(hill(p))
                pose.expression = Expression.EXCITED
            }
            else -> {
                brand.fillSitting(pose, SystemClock.uptimeMillis())
                pose.x = seat.x
                pose.y = seat.y
                pose.sit = move(SEATED, SEATED + 450f)
                squash(hill(seg(SEATED, SEATED + 400f)) * 0.22f)
            }
        }
        // tangan kiri terus memegang 'l' sampai dirakit, termasuk saat melompat dan berjalan
        if (t >= 22_400f && t < BUILD) {
            val bob = if (pose.walk == 0f) 0f else sin(pose.walk) * 0.04f
            pose.setHand(-1, -0.62f, -0.42f + bob)
        }
        if (t >= WEAR + 400f && t < SEATED) pose.wearHeadset()
        drawThumbCovers(canvas)
        painter.draw(canvas, pose, color, brand.mascotFace)
        drawDizzyStars(canvas, color)
        drawLetterL(canvas, color)
        drawBuild(canvas, color, bench)
        drawTapRing(canvas, color)
        if (t >= SEATED) {
            val shine = hill(seg(SEATED + 200f, SCENE_LENGTH))
            painter.sparkle(canvas, pose.x + pose.size * 0.7f, pose.y - pose.size,
                dp(7f) * shine, color, shine)
        }
    }

    // ---------------- Perakitan headset ----------------

    /** Kelengkungan 'l': dua kali gagal, menahan sekuat tenaga, lalu menyerah melengkung. */
    private fun bendAt() = when {
        t < 28_000f -> 0f
        t < 28_600f -> mix(0f, 0.22f, move(28_000f, 28_600f))
        t < 28_850f -> mix(0.22f, 0.05f, seg(28_600f, 28_850f))
        t < 29_500f -> mix(0.05f, 0.34f, move(28_850f, 29_500f))
        t < 29_750f -> mix(0.34f, 0.12f, seg(29_500f, 29_750f))
        t < SNAP -> mix(0.12f, 0.42f, seg(29_850f, SNAP))
        else -> mix(0.42f, 1f, overshoot(seg(SNAP, SNAP + 280f)))
    }

    /** Seberapa keras maskot sedang berusaha, 0..1. */
    private fun effort() = when {
        t < 28_850f -> hill(seg(28_000f, 28_850f))
        t < 29_750f -> hill(seg(28_850f, 29_750f))
        t < SNAP -> seg(29_750f, 30_100f)
        else -> 0f
    }

    /** Bentuk dan posisi headset; dipegang = ikut badan, ditaruh = diam di [bench]. */
    private fun rod(bench: PointF): Rod {
        val s = pose.size
        val full = s * 0.47f
        if (t >= SET_DOWN && t < PICK) {
            val y = bench.y - s * 0.04f
            return Rod(PointF(bench.x - full, y), PointF(bench.x, y - full * 1.65f),
                PointF(bench.x + full, y), full)
        }
        if (t < SET_DOWN) {
            // berawal tegak persis di posisi 'l', lalu diputar mendatar di depan perut
            val turn = move(BUILD, BUILD + 600f)
            val half = mix(brand.textSize * 0.424f, full, turn)
            val x = mix(-0.62f, 0f, turn)
            val y = mix(-0.42f + brand.textSize * (HOLD_L - 0.36f) / s, -0.04f, turn)
            val bend = bendAt()
            val angle = -PI.toFloat() / 2f * (1f - turn)
            val span = half * mix(0.85f, 1f, bend) / s
            val dx = cos(angle) * span
            val dy = sin(angle) * span
            return Rod(pose.toWorld(x - dx, y - dy),
                pose.toWorld(x, y - 1.65f * half * bend / s),
                pose.toWorld(x + dx, y + dy), half)
        }
        val admire = move(39_100f, 39_400f) - move(39_800f, 40_000f)
        val y = mix(-0.04f - 0.16f * admire, -0.68f, move(WEAR, WEAR + 300f))
        return Rod(pose.toWorld(-0.47f, y), pose.toWorld(0f, y - 0.7755f),
            pose.toWorld(0.47f, y), full)
    }

    /** Pusat earcup pada salah satu ujung band. */
    private fun cupSpot(r: Rod, side: Int): PointF {
        val end = if (side < 0) r.a else r.b
        return PointF(end.x, end.y + r.half * 0.06f)
    }

    /** Menggerakkan tangan ke titik layar; panggil setelah badan selesai dimiringkan. */
    private fun reachHand(side: Int, target: PointF, p: Float) {
        val local = pose.toLocal(target.x, target.y)
        pose.setHand(side,
            mix(pose.handX(side), local.x, p), mix(pose.handY(side), local.y, p))
    }

    /** Mengembalikan tangan ke posisi santai. */
    private fun relaxHand(side: Int, p: Float) = pose.setHand(side,
        mix(pose.handX(side), side * 0.57f, p), mix(pose.handY(side), -0.34f, p))

    private fun buildHeadset(bench: PointF) {
        pose.x = bench.x
        pose.y = bench.y
        when {
            t < SET_DOWN -> bendBand(bench)
            t < 35_150f -> fetchCup(bench, thumbCenter(leftSwitch),
                31_700f, 32_500f, GRAB_1, 33_500f, 34_350f, CUP_R, 1)
            t < PICK -> fetchCup(bench, thumbCenter(rightSwitch),
                35_150f, 36_100f, GRAB_2, 37_100f, 38_000f, CUP_L, -1)
            else -> finishHeadset(bench)
        }
    }

    /** Dua tangan di ujung 'l': gemetar dan mengerut, lalu lega. */
    private fun bendBand(bench: PointF) {
        val effort = effort()
        pose.x += sin(t * 0.17f) * dp(1.4f) * effort
        pose.rotation = sin(t * 0.11f) * 3.5f * effort
        squash(0.15f * effort)
        squash(-0.11f * hill(seg(SNAP + 100f, SNAP + 800f))) // menghela napas
        pose.lookY = 0.9f
        when {
            effort > 0.25f -> pose.expression = Expression.HURT
            t >= SNAP + 600f -> pose.expression = Expression.EXCITED
            t >= SNAP -> pose.expression = Expression.BLINK
        }
        val r = rod(bench)
        reachHand(-1, r.a, move(BUILD, BUILD + 450f))
        reachHand(1, r.b, move(BUILD, BUILD + 450f))
        val release = move(SET_DOWN - 300f, SET_DOWN)
        relaxHand(-1, release)
        relaxHand(1, release)
    }

    /**
     * Satu perjalanan: datangi [knob], sentuh dan genggam, bawa pulang, pasang di ujung
     * [side]. Selalu diambil tangan kanan; untuk ujung kiri dioper di tengah jalan.
     */
    private fun fetchCup(
        bench: PointF, knob: PointF, go: Float, arrive: Float, grab: Float,
        back: Float, home: Float, click: Float, side: Int
    ) {
        val s = pose.size
        val stand = PointF(knob.x - s * 0.8f, knob.y + s * 0.45f)
        when {
            t < arrive -> {
                walk(bench, stand, go, arrive, 5, 0.75f)
                pose.lookX = if (t < go) 0f else 0.8f
                blinking()
            }
            t < back -> {
                pose.x = stand.x
                pose.y = stand.y
                val reach = move(arrive, grab)
                val pulled = move(grab + 250f, grab + 550f)
                pose.lookX = 1f
                pose.lookY = 0.3f * (1f - pulled)
                pose.rotation = 7f * reach * (1f - pulled) - 8f * hill(seg(grab + 200f, grab + 600f))
                squash(0.1f * hill(seg(grab - 50f, grab + 300f)))
                reachHand(1, knob, reach) // ujung tangan tepat di tombol saat digenggam
                pose.setHand(1,
                    mix(pose.handX(1), 0.68f, pulled), mix(pose.handY(1), -0.5f, pulled))
                if (pulled >= 1f) pose.expression = Expression.EXCITED
            }
            t < home -> {
                walk(stand, bench, back, home, 5, 0.75f)
                pose.lookX = -0.8f
                pose.setHand(1, 0.68f, -0.5f)
                if (side < 0) { // dioper: kedua tangan bertemu di depan dada
                    val meet = move(back + 50f, SWAP)
                    val part = move(SWAP, SWAP + 300f)
                    pose.setHand(1,
                        mix(mix(0.68f, 0f, meet), 0.57f, part),
                        mix(mix(-0.5f, -0.36f, meet), -0.34f, part))
                    pose.setHand(-1,
                        mix(mix(-0.57f, 0f, meet), -0.68f, part),
                        mix(mix(-0.34f, -0.36f, meet), -0.5f, part))
                }
                blinking()
            }
            else -> { // tekan earcup sampai terpasang, baru dilepas
                pose.lookX = side * 0.5f
                pose.lookY = 0.9f
                squash(0.1f * hill(seg(click - 80f, click + 200f)))
                pose.setHand(side, side * 0.68f, -0.5f)
                reachHand(side, cupSpot(rod(bench), side), move(home, click))
                relaxHand(side, move(click + 150f, click + 400f))
                if (t >= click) pose.expression = Expression.EXCITED
            }
        }
    }

    /** Angkat, pandangi, lap, lalu pakai. */
    private fun finishHeadset(bench: PointF) {
        val hold = move(PICK, PICK + 300f)
        val admire = move(39_100f, 39_400f) - move(39_800f, 40_000f)
        pose.lookY = 0.9f - 0.4f * admire
        pose.rotation = (sin(t * 0.003f) * 3f + 6f * admire) * hold
        blinking()
        if (admire > 0.5f || t >= 41_000f) pose.expression = Expression.EXCITED

        val r = rod(bench)
        reachHand(-1, r.a, hold)
        reachHand(1, r.b, hold)
        if (t in 40_000f..41_000f) { // mengelap: tangan kanan menyusuri lengkung band
            val q = 0.5f + 0.5f * cos(seg(40_000f, 41_000f) * 4f * PI.toFloat())
            reachHand(1, r.along(q), 1f)
        }
        val release = move(WEAR + 400f, WEAR + 700f) // headset sudah di kepala
        relaxHand(-1, release)
        relaxHand(1, release)
    }

    private fun drawBuild(canvas: Canvas, color: Int, bench: PointF) {
        if (t < BUILD || t >= WEAR + 400f) return
        val r = rod(bench)
        val tone = painter.headsetColor(color)
        val cupRadius = r.half * 0.34f
        painter.rod(canvas, r.a, r.c, r.b, r.half * 0.21f, color)
        for (side in intArrayOf(1, -1)) {
            val fitted = if (side > 0) CUP_R else CUP_L
            if (t < fitted) continue
            val spot = cupSpot(r, side)
            painter.cup(canvas, spot.x, spot.y, cupRadius, tone, color, 1f)
            val click = hill(seg(fitted, fitted + 350f))
            painter.sparkle(canvas, spot.x + side * cupRadius, spot.y - cupRadius,
                dp(6f) * click, color, click)
        }

        // kepalan di atas band selama dipegang
        if (t < SET_DOWN - 300f || t >= PICK + 250f) {
            painter.grip(canvas, pose, -1, color, brand.mascotFace)
            if (t >= BUILD + 400f) painter.grip(canvas, pose, 1, color, brand.mascotFace)
        }

        // tombol yang sedang dibawa: pusatnya selalu di ujung tangan
        if (t >= GRAB_1 && t < CUP_R) drawCarried(canvas, color, leftSwitch, GRAB_1, 1)
        if (t >= GRAB_2 && t < CUP_L) {
            drawCarried(canvas, color, rightSwitch, GRAB_2, if (t < SWAP) 1 else -1)
        }

        val shine = hill(seg(40_900f, 41_600f))
        painter.sparkle(canvas, r.b.x, r.c.y, dp(8f) * shine, color, shine)
        painter.sparkle(canvas, r.a.x + r.half * 0.7f, r.c.y - r.half * 0.2f,
            dp(5f) * shine, color, shine)

        val effort = effort()
        if (effort > 0f) for (i in 0..2) {
            val phase = ((t + i * 230f) % 690f) / 690f
            val side = if (i == 1) 1 else -1
            painter.drop(canvas,
                pose.x + side * pose.size * (0.48f + 0.3f * phase + 0.05f * i),
                pose.y - pose.size * (0.95f - 0.35f * phase * phase),
                pose.size * 0.05f, color, (1f - phase) * effort)
        }
    }

    private fun drawCarried(
        canvas: Canvas, color: Int, view: SwitchCompat, since: Float, side: Int
    ) {
        val hand = pose.toWorld(pose.handX(side), pose.handY(side))
        val grow = move(since + 200f, since + 900f)
        val tone = painter.headsetColor(color)
        painter.cup(canvas, hand.x, hand.y,
            mix(thumbRadius(view), pose.size * 0.16f, grow),
            tone, ColorUtils.blendARGB(tone, color, grow), 1f)
        painter.grip(canvas, pose, side, color, brand.mascotFace)
    }

    // ---------------- Global EQ dan profil Auto ----------------

    /** Pijakan di kiri sakelar utama, sejauh jangkauan tangan kanan. */
    private fun masterStand(): PointF {
        val knob = thumbCenter(masterSwitch)
        // dihitung dari tepi view agar tidak ikut bergeser saat thumb meluncur
        val x = at(masterSwitch, masterSwitch.width.toFloat(), 0f).x - dp(68f)
        return PointF(x, knob.y + dp(18f))
    }

    /** Jalan ke kanan, naik sekali, lalu dorong thumb sampai menyala. */
    private fun turnOnEq(bench: PointF) {
        val stand = masterStand()
        val below = PointF(stand.x, bench.y)
        if (t < 43_000f) {
            walk(bench, below, TOUR, 43_000f, 6, 0.75f)
            pose.lookX = 0.8f
            blinking()
            return
        }
        leap(below, stand, 43_350f, 43_900f, dp(26f), 0.7f)
        pose.lookX = 0.8f
        pose.lookY = -0.3f
        val push = move(43_900f, EQ_ON) - move(EQ_ON + 400f, EQ_ON + 700f)
        pose.rotation += 8f * push
        squash(0.1f * hill(seg(EQ_ON - 150f, EQ_ON + 150f)))
        // tangan mengikuti thumb asli, jadi terlihat mendorongnya
        reachHand(1, thumbCenter(masterSwitch), push)
        if (t >= EQ_ON) pose.expression = Expression.EXCITED else blinking()
    }

    private fun chip(id: Int): View? =
        brand.rootView.findViewById<View>(id)?.takeIf { it.width > 0 }

    /** Pijakan di atas chip, sedikit ke kiri agar tangan kanan bisa mengetuknya. */
    private fun chipStand(id: Int, fallback: PointF): PointF {
        val view = chip(id) ?: return fallback
        val top = at(view, view.width / 2f, view.height * 0.17f)
        val margin = dp(30f)
        return PointF(
            (top.x - dp(22f)).coerceIn(margin, width - margin),
            top.y.coerceAtMost(height - dp(8f))
        )
    }

    private fun autoStand(fallback: PointF) =
        autoSpot ?: chipStand(R.id.chipAuto, fallback).also { autoSpot = it }

    private fun drawTapRing(canvas: Canvas, color: Int) {
        if (t < AUTO_ON || t >= AUTO_ON + 500f) return
        val view = chip(R.id.chipAuto) ?: return
        val p = seg(AUTO_ON, AUTO_ON + 500f)
        val center = at(view, view.width / 2f, view.height / 2f)
        painter.tapRing(canvas, center.x, center.y,
            view.width / 2f + dp(8f) * p, dp(16f) + dp(8f) * p, dp(2f), color, 1f - p)
    }

    private fun drawDizzyStars(canvas: Canvas, color: Int) {
        if (t >= WALK_A) return
        val fade = seg(PEEK, PEEK + 500f) * (1f - seg(SHAKE_HEAD, WALK_A))
        for (i in 0..2) {
            val angle = t * 0.0045f + i * 2.1f
            painter.sparkle(canvas, pose.x + cos(angle) * pose.size * 0.55f,
                pose.y - pose.size * 1.15f + sin(angle) * pose.size * 0.16f,
                pose.size * 0.13f, color, fade)
        }
    }

    /** 'l' dari judul: sejak digenggam, posisinya selalu mengikuti tangan kiri. */
    private fun drawLetterL(canvas: Canvas, color: Int) {
        if (t < GRAB_L || t >= BUILD) return
        val pull = move(22_000f, 22_400f)
        val hand = pose.toWorld(pose.handX(-1), pose.handY(-1))
        val wiggle = sin(t * 0.02f) * 12f * hill(seg(GRAB_L, 22_000f))
        glyph.textSize = brand.textSize
        glyph.color = ColorUtils.blendARGB(brand.titleColor, painter.headsetColor(color), pull)
        canvas.save()
        canvas.translate(hand.x, hand.y)
        canvas.scale(mix(1f, pose.sx, pull), mix(1f, pose.sy, pull))
        canvas.rotate(wiggle + pose.rotation * pull) // berputar di titik genggam
        canvas.drawText("l", 0f, brand.textSize * HOLD_L, glyph)
        canvas.restore()
        painter.grip(canvas, pose, -1, color, brand.mascotFace)
    }

    private fun thumbCenter(view: SwitchCompat): PointF {
        val b = view.thumbDrawable?.bounds
        return if (b == null || b.isEmpty) at(view, view.width - dp(36f), view.height / 2f)
        else at(view, b.exactCenterX(), b.exactCenterY())
    }

    private fun thumbRadius(view: SwitchCompat): Float {
        val size = view.thumbDrawable?.bounds?.height() ?: 0
        return if (size > 0) min(size / 2f, dp(12f)) else dp(10f)
    }

    /**
     * Lingkaran toggle "dipinjam": sejak digenggam, thumb asli ditutup sewarna track lalu
     * penutupnya memudar setelah headset dipakai. Status toggle tidak disentuh.
     */
    private fun drawThumbCovers(canvas: Canvas) {
        val fade = 1f - seg(WEAR + 500f, WEAR + 1100f)
        if (t < GRAB_1 || fade <= 0f) return
        for ((view, since) in arrayOf(leftSwitch to GRAB_1, rightSwitch to GRAB_2)) {
            if (t < since) continue
            val from = thumbCenter(view)
            val track = view.trackTintList
                ?.getColorForState(view.drawableState, Color.DKGRAY) ?: Color.DKGRAY
            ink.color = ColorUtils.compositeColors(track, brand.faceColor)
            ink.alpha = (255 * fade).toInt()
            canvas.drawCircle(from.x, from.y, thumbRadius(view) + dp(1f), ink)
        }
    }
}