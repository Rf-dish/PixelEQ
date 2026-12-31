package com.pixeleq.app

import android.graphics.Color
import java.util.Calendar

/** Ubah ke true untuk mengetes easter egg kapan saja. */
const val DEBUG_FORCE_EASTER_EGG = false

object EasterEgg {
    val GREEN = Color.rgb(0x3D, 0xDC, 0x84)

    /** Aktif tiap 23 September. */
    val active: Boolean
        get() {
            val now = Calendar.getInstance()
            return DEBUG_FORCE_EASTER_EGG || (now.get(Calendar.MONTH) == Calendar.SEPTEMBER &&
                now.get(Calendar.DAY_OF_MONTH) == 23)
        }
}
