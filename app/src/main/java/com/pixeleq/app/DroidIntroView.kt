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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val SCENE = 11600f  // panjang naskah
private const val TEMPO = 1.4f    // makin besar makin santai (sekitar 16 detik)
private const val ZOOM = 1.9f

/**
 * Intro 23 September: mengintip (?), melihat headset "L" (!), mengambil dan mengamatinya
 * dengan bingung, memakainya, lalu duduk di tempatnya.
 */
@SuppressLint("ViewConstructor")
class DroidIntroView(
    context: Context,
    brand: BrandTitleView,
    visualizer: MiniVisualizerView,
    onDone: () -> Unit
) : MascotStage(context, brand, visualizer, (SCENE * TEMPO).toLong(), onDone) {
    private val droid = DroidPainter()
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = EasterEgg.GREEN
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private var scene: View? = null
    private var zoom = ZOOM
    private var camX = 0f
    private var camY = 0f

    private val shade = RadialGradient(
        0f, 0f, 1000f,
        intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(240, 0, 0, 0)),
        floatArrayOf(0f, 0.36f, 1f), Shader.TileMode.CLAMP
    )
    private val shadeMatrix = Matrix()
    private val vignette = Paint()
    private var spotX = 0f
    private var spotY = 0f

    override fun sceneTime(elapsed: Float) = elapsed / TEMPO

    private fun glide(a: Float, b: Float) = droidEase(seg(a, b))

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    private fun seat() = at(brand, brand.seatX, brand.seatY)

    private fun letterL() =
        at(brand, brand.letterLeft(4) + brand.letterWidth(4) / 2f, brand.baseY)

    /** Posisi mendatar robot pada waktu adegan; dipakai juga oleh kamera. */
    private fun droidX(): Float {
        val s = brand.mascotSize
        val peek = s * 0.62f
        val pick = letterL().x - s * 0.55f
        return when {
            t < 1400f -> mix(-s * 0.75f, peek, glide(500f, 1400f))
            t < 3900f -> peek
            t < 8700f -> mix(peek, pick, glide(3900f, 5300f))
            else -> mix(pick, seat().x, glide(8700f, 9900f))
        }
    }

    override fun onTick() {
        if (width == 0 || height == 0) return
        if (scene == null) {
            var view: View = brand
            while (view.parent !== parent) view = view.parent as? View ?: return
            scene = view
        }
        val target = scene ?: return
        zoom = mix(ZOOM, 1f, glide(9200f, 10900f))
        val ox = (target.left - left).toFloat()
        val oy = (target.top - top).toFloat()
        val fx = droidX() + brand.mascotSize * 0.8f
        val fy = seat().y - brand.mascotSize * 0.5f
        camX = (width * 0.5f - (fx - ox) * zoom - ox).coerceIn(width * (1f - zoom), 0f)
        camY = (height * 0.42f - (fy - oy) * zoom - oy).coerceIn(height * (1f - zoom), 0f)
        spotX = ox + camX + (fx - ox) * zoom
        spotY = oy + camY + (fy - oy) * zoom
        applyCamera()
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

    override fun cleanUp() {
        zoom = 1f
        camX = 0f
        camY = 0f
        applyCamera()
    }

    private fun hand(side: Int, x: Float, y: Float, p: Float) {
        val local = pose.toLocal(x, y)
        val restX = side * 0.45f
        pose.setHand(side, mix(restX, local.x, p), mix(-0.3f, local.y, p))
    }

    /** Simbol kecil di dekat kepala: muncul membal, lalu memudar. */
    private fun symbol(canvas: Canvas, text: String, from: Float, to: Float, s: Float) {
        if (t <= from || t >= to) return
        mark.textSize = s * 0.55f * overshoot(seg(from, from + 300f))
        mark.alpha = (255 * (1f - seg(to - 250f, to))).toInt()
        canvas.drawText(text, pose.x + s * 0.65f, pose.y - s * 1.0f, mark)
    }

    override fun onDraw(canvas: Canvas) {
        val target = scene ?: return
        val s = brand.mascotSize
        val seat = seat()
        val letter = letterL()
        val ox = (target.left - left).toFloat()
        val oy = (target.top - top).toFloat()
        val restY = letter.y - brand.textSize * 0.76f - dp(4f)

        canvas.save()
        canvas.translate(ox + camX, oy + camY)
        canvas.scale(zoom, zoom)
        canvas.translate(-ox, -oy)

        pose.reset()
        pose.size = s
        pose.x = droidX()
        pose.y = seat.y
        if (t % 2900f < 140f) pose.expression = Expression.BLINK
        val grip = move(500f, 1100f) - move(3800f, 4200f)
        val inspect = move(6200f, 6500f) - move(7500f, 7800f) // mengamati headset
        val wobble = sin(seg(6300f, 7700f) * 3f * PI.toFloat()) // kanan, kiri, kanan
        when {
            t < 1400f -> pose.rotation = 16f * (1f - 0.3f * move(1100f, 1400f))
            t < 3900f -> { // menoleh kanan-kiri, lalu terpaku pada headset
                pose.rotation = 11f * (1f - move(3500f, 3900f))
                pose.lookX = if (t < 2700f) {
                    (sin(seg(1600f, 2700f) * 2f * PI.toFloat()) * 1.4f).coerceIn(-1f, 1f)
                } else move(2700f, 3000f)
                pose.y -= hill(seg(3100f, 3400f)) * s * 0.1f // kaget kecil
            }
            t < 5300f -> {
                pose.walk = glide(3900f, 5300f) * 6f * PI.toFloat() + 0.001f
                pose.y -= kotlin.math.abs(sin(pose.walk)) * s * 0.07f
                pose.rotation = sin(pose.walk) * 4f
                pose.lookX = 0.8f
            }
            t < 8700f -> { // ambil, amati, pakai
                pose.lookX = 0.8f * (1f - move(5700f, 6200f))
                pose.lookY = move(5900f, 6300f) * (1f - move(7600f, 7900f))
                pose.headTilt = wobble * 13f * inspect
            }
            t < 9900f -> {
                pose.walk = glide(8700f, 9900f) * 4f * PI.toFloat() + 0.001f
                pose.y -= kotlin.math.abs(sin(pose.walk)) * s * 0.07f
                pose.lookX = 0.8f
            }
            t < 10500f -> {
                pose.sit = glide(9900f, 10400f)
                squash(hill(seg(9900f, 10400f)) * 0.16f)
            }
            else -> {
                brand.fillSitting(pose, SystemClock.uptimeMillis())
                pose.x = seat.x
                pose.y = seat.y
            }
        }
        if (grip > 0f) hand(-1, dp(4f), seat.y - s * 0.75f, grip)

        // headset: di atas "l" -> dipegang di depan dada -> diamati -> terpasang
        val take = glide(5700f, 6200f)
        val wear = glide(7800f, 8500f)
        val phonesX = mix(letter.x, pose.x, take)
        val heldY = mix(restY, pose.y - s * 0.3f, take)
        val phonesY = mix(heldY, pose.y - s * 0.73f, wear) - dp(8f) * hill(wear)
        val turn = -wobble * 0.22f * inspect // radian: diputar-putar saat diamati
        if (t >= 8500f) {
            pose.wearHeadset()
        } else {
            val reach = glide(5300f, 5700f)
            if (reach > 0f) {
                for (side in intArrayOf(-1, 1)) {
                    hand(side, phonesX + side * s * 0.39f * cos(turn),
                        phonesY + side * s * 0.39f * sin(turn), reach)
                }
            }
        }
        droid.draw(canvas, pose)
        if (t < 8500f) {
            canvas.save()
            canvas.rotate(turn * 180f / PI.toFloat(), phonesX, phonesY)
            painter.headset(canvas, phonesX, phonesY, s * 0.39f, 1f, 1f, 1f, 1f,
                MascotPainter.BODY, 1f)
            canvas.restore()
        }
        if (grip > 0.6f) { // telapak menempel di pinggir layar
            val y = seat.y - s * 0.75f
            mark.alpha = 255
            canvas.drawRoundRect(0f, y - s * 0.13f, s * 0.13f, y + s * 0.13f, s * 0.06f, s * 0.06f, mark)
            for (i in -1..1) canvas.drawCircle(s * 0.15f, y + i * s * 0.085f, s * 0.04f, mark)
        }
        symbol(canvas, "?", 800f, 2600f, s)
        symbol(canvas, "!", 3100f, 3900f, s)
        canvas.restore()

        val strength = move(0f, 500f) * (1f - glide(9200f, 10600f))
        if (strength > 0f) {
            shadeMatrix.setScale(dp(280f) / 1000f, dp(280f) / 1000f)
            shadeMatrix.postTranslate(spotX, spotY)
            shade.setLocalMatrix(shadeMatrix)
            vignette.shader = null
            vignette.shader = shade
            vignette.alpha = (255 * strength).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vignette)
        }
    }
}
