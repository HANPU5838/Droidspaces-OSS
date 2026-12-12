package com.droidspaces.app.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class PerformanceBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!PerformanceTuner.isDirty(context)) return
        PerformanceTuner.clear(context)
    }
}
