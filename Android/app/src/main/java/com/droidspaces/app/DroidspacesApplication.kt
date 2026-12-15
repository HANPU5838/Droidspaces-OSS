package com.droidspaces.app

import android.app.Application
import android.system.Os
import com.topjohnwu.superuser.Shell
import com.droidspaces.app.util.PerformanceTuner
import com.droidspaces.app.util.SystemInfoManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class DroidspacesApplication : Application() {
    // Use SupervisorJob to prevent child coroutine failures from cancelling the scope.
    // Private: only this class schedules onto it (avoids an app-wide unscoped launcher).
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()

        // Initialize Shell early - critical for instant root checks
        // This is done synchronously to avoid any delay on first root access
        // This shared shell is for quick host reads only (a test -f, a cat of our own files):
        // one command that never returns blocks every caller behind it. Whatever can block
        // or changes something goes through Root, in util/RootExec.kt
        Shell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_MOUNT_MASTER))

        // Set TMPDIR for native operations (if any)
        Os.setenv("TMPDIR", cacheDir.absolutePath, true)

        // Pre-load system info in parallel on boot (non-blocking)
        applicationScope.launch {
            SystemInfoManager.initialize(this@DroidspacesApplication)
        }

        if (PerformanceTuner.isDirty(this)) {
            applicationScope.launch {
                if (!PerformanceTuner.restoreFromSnapshot(this@DroidspacesApplication)) {
                    PerformanceTuner.clear(this@DroidspacesApplication)
                }
            }
        }

        // 温度守护不只在“性能调节”页打开时生效：进程活着就每 15 秒查一次，
        // 超限按快照恢复默认。（进程被回收后守护随之停止，要常驻得改用前台服务。）
        applicationScope.launch {
            while (true) {
                delay(15_000)
                if (!PerformanceTuner.isDirty(this@DroidspacesApplication)) continue
                val temperature = PerformanceTuner.readTemperatureC() ?: continue
                if (temperature >= PerformanceTuner.THERMAL_LIMIT_C) {
                    PerformanceTuner.restoreFromSnapshot(this@DroidspacesApplication)
                }
            }
        }

        // 自动恢复计时：应用性能限制后 5 分钟自动还原，避免设备一直被锁在某个档位。
        // 进程内每秒检查一次，AlarmManager（markApplied）在进程被杀时兜底。
        applicationScope.launch {
            while (true) {
                delay(1_000)
                if (PerformanceTuner.isAutoRestoreDue(this@DroidspacesApplication)) {
                    PerformanceTuner.restoreFromSnapshot(this@DroidspacesApplication)
                }
            }
        }
    }
}
