package com.pixeleq.app

import android.media.audiofx.*
import androidx.annotation.RequiresApi
import kotlin.math.abs

/** gains: 5 band (dB), bass: 0..10 */
interface EqEngine {
    fun apply(gains: FloatArray, bass: Float)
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

    override fun apply(gains: FloatArray, bass: Float) {
        var peak = 0f
        for (i in 0..4) {
            val g = gains[i] + if (i == 0) bass else if (i == 1) bass * 0.4f else 0f
            peak = maxOf(peak, g)
            fx.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, edges[i], g))
        }
        fx.setInputGainAllChannelsTo(-peak * 0.4f)
    }

    override fun reapply() = fx.setEnabled(true) == AudioEffect.SUCCESS && fx.hasControl()
    override fun release() = fx.release()
}

class LegacyEngine : EqEngine {
    private val centers = intArrayOf(60, 230, 910, 3600, 16000)
    private val eq = Equalizer(1000, 0).apply { enabled = true }
    private val boost = runCatching { BassBoost(1000, 0).apply { enabled = true } }.getOrNull()

    override fun apply(gains: FloatArray, bass: Float) {
        val range = eq.bandLevelRange // milibel
        for (b in 0 until eq.numberOfBands) {
            val hz = eq.getCenterFreq(b.toShort()) / 1000
            val i = centers.indices.minByOrNull { abs(centers[it] - hz) }!!
            val level = (gains[i] * 100).toInt().coerceIn(range[0].toInt(), range[1].toInt())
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
