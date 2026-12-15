package com.droidspaces.app.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Alarm backstop for the auto-restore timer: fires when the applied profile's
 * deadline passes even if the app process was killed in the meantime. The
 * in-process monitor in DroidspacesApplication normally wins the race and
 * cancels this alarm through PerformanceTuner.clear().
 */
class PerformanceAutoRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PerformanceTuner.ACTION_AUTO_RESTORE) return
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                if (PerformanceTuner.isDirty(context)) {
                    PerformanceTuner.restoreFromSnapshot(context)
                }
            }
            pendingResult.finish()
        }
    }
}
