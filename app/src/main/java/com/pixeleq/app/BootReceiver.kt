package com.pixeleq.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != "android.intent.action.QUICKBOOT_POWERON") return
        val p = Prefs(context)
        if (p.autoStart && p.enabled) runCatching {
            ContextCompat.startForegroundService(context, Intent(context, EqService::class.java))
        }
    }
}
