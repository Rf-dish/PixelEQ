package com.pixeleq.app

import android.media.audiofx.*
import androidx.annotation.RequiresApi
import kotlin.math.abs

/** gains: minimal 5 band (dB), bass: 0..10, preamp: dB */
interface EqEngine {
    fun apply(gains: FloatArray, bass: Float, preamp: Float)
    /** false = efek hilang/diambil alih, perlu dibuat ulang */
    fun reapply(): Boolean
    fun release()
}

@RequiresApi(28)
class DpEngine : EqEngine {
    private val edges = floatArrayOf(120f, 460f, 1800f, 7000f, 20000f)
    private val fx = DynamicsProcessing(Int.MAX_VALUE, 0, DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, 5, false, 0, false, 0, true
    ).build()).apply {
        setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
        enabled = true
    }

    private val bands = Array(5) { DynamicsProcessing.EqBand(true, edges[it], 0f) }

    override fun apply(gains: FloatArray, bass: Float, preamp: Float) {
        var peak = 0f
        for (i in 0..4) {
            val g = gains[i] + if (i == 0) bass else if (i == 1) bass * 0.4f else 0f
            peak = maxOf(peak, g)
            bands[i].gain = g
            fx.setPreEqBandAllChannelsTo(i, bands[i])
        }
        fx.setInputGainAllChannelsTo(-peak * 0.4f + preamp)
    }

    override fun reapply() = fx.setEnabled(true) == AudioEffect.SUCCESS && fx.hasControl()
    override fun release() = fx.release()
}

class LegacyEngine : EqEngine {
    private val centers = intArrayOf(60, 230, 910, 3600, 16000)
    private val eq = Equalizer(1000, 0).apply { enabled = true }
    private val boost = runCatching { BassBoost(1000, 0).apply { enabled = true } }.getOrNull()

    // Dihitung sekali agar apply() tidak mengalokasi
    private val range = eq.bandLevelRange // milibel
    private val source = IntArray(eq.numberOfBands.toInt()) { b ->
        val hz = eq.getCenterFreq(b.toShort()) / 1000
        centers.indices.minByOrNull { abs(centers[it] - hz) }!!
    }

    override fun apply(gains: FloatArray, bass: Float, preamp: Float) {
        for (b in source.indices) {
            // Equalizer lama tidak punya input gain, jadi preamp masuk ke tiap band
            val level = ((gains[source[b]] + preamp) * 100).toInt()
                .coerceIn(range[0].toInt(), range[1].toInt())
            eq.setBandLevel(b.toShort(), level.toShort())
        }
        boost?.setStrength((bass * 100).toInt().coerceIn(0, 1000).toShort())
    }

    override fun reapply(): Boolean {
        boost?.enabled = true
        return eq.setEnabled(true) == AudioEffect.SUCCESS && eq.hasControl()
    }

    override fun release() {
        boost?.release()
        eq.release()
    }
}
