package com.droidspaces.app.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class CpuPolicy(
    val id: String,
    val cpus: String,
    val governor: String,
    val minKhz: Long,
    val maxKhz: Long,
    val hwMinKhz: Long,
    val hwMaxKhz: Long,
) {
    val label: String get() = "CPU " + cpus.replace(' ', ',')
}

data class GpuState(
    val levels: Int,
    val minLevel: Int,
    val maxLevel: Int,
    val freqsKhz: List<Long>,
) {
    val currentLevel: Int get() = minLevel
    val currentKhz: Long get() = freqsKhz.getOrElse(minLevel) { 0L }
    val maxKhz: Long get() = freqsKhz.firstOrNull() ?: 0L
    val minKhz: Long get() = freqsKhz.lastOrNull() ?: 0L
    /** 只有 min_pwrlevel == max_pwrlevel 才说明 GPU 被钉死在某一档，否则它是自动升降频。 */
    val pinnedLevel: Int? get() = if (minLevel == maxLevel) minLevel else null
    fun levelForPreset(fraction: Double): Int =
        (levels - 1).coerceAtLeast(0).let { top -> (top * fraction).toInt().coerceIn(0, top) }
    fun khzForLevel(level: Int): Long = freqsKhz.getOrElse(level) { 0L }
}

data class PerfSnapshot(
    val cpu: List<CpuPolicy>,
    val gpu: GpuState?,
    val savedAt: Long,
)

enum class GpuPreset(val fraction: Double) {
    Power(1.0),
    Balanced(0.5),
    Performance(0.25),
    Max(0.0),
}

object PerformanceTuner {
    const val THERMAL_LIMIT_C = 78
    /** How long an applied profile stays active before the defaults come back. */
    const val AUTO_RESTORE_MS = 5 * 60 * 1000L
    const val ACTION_AUTO_RESTORE = "com.droidspaces.app.action.PERF_AUTO_RESTORE"
    private const val SNAPSHOT_FILE = "perf_snapshot.json"
    private const val DIRTY_FILE = "perf_dirty.flag"
    private const val PREFS = "perf_state"
    private const val KEY_AUTO_RESTORE_AT = "auto_restore_at"
    private const val REQUEST_CODE_AUTO_RESTORE = 4242
    private const val CPUFREQ_ROOT = "/sys/devices/system/cpu/cpufreq"
    private const val KGSL_ROOT = "/sys/class/kgsl/kgsl-3d0"

    private fun snapshotFile(context: Context) = File(context.filesDir, SNAPSHOT_FILE)
    private fun dirtyFile(context: Context) = File(context.filesDir, DIRTY_FILE)
    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun autoRestorePendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, PerformanceAutoRestoreReceiver::class.java)
            .setAction(ACTION_AUTO_RESTORE)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE_AUTO_RESTORE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun armAutoRestoreAlarm(context: Context, triggerAt: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = autoRestorePendingIntent(context)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !alarmManager.canScheduleExactAlarms() ->
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ->
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
            else -> alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
        }
    }

    private fun cancelAutoRestoreAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        alarmManager.cancel(autoRestorePendingIntent(context))
    }

    /** Milliseconds until the profile restores itself; 0 when nothing is pending. */
    fun autoRestoreRemainingMs(context: Context): Long {
        val at = prefs(context).getLong(KEY_AUTO_RESTORE_AT, 0L)
        if (at <= 0L) return 0L
        return (at - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    fun isAutoRestoreDue(context: Context): Boolean {
        if (!isDirty(context)) return false
        val at = prefs(context).getLong(KEY_AUTO_RESTORE_AT, 0L)
        return at > 0L && System.currentTimeMillis() >= at
    }

    /**
     * (Re)starts the auto-restore timer after a profile has been applied. The
     * in-process monitor in DroidspacesApplication restores at the exact time;
     * the alarm is the backstop in case the process is killed first.
     */
    fun markApplied(context: Context) {
        val triggerAt = System.currentTimeMillis() + AUTO_RESTORE_MS
        prefs(context).edit().putLong(KEY_AUTO_RESTORE_AT, triggerAt).apply()
        armAutoRestoreAlarm(context, triggerAt)
    }

    suspend fun restoreIfDue(context: Context): Boolean {
        if (!isAutoRestoreDue(context)) return false
        return restoreFromSnapshot(context)
    }

    private suspend fun exec(vararg commands: String): Shell.Result =
        withContext(Dispatchers.IO) { Shell.cmd(*commands).exec() }

    suspend fun readCpu(): List<CpuPolicy> {
        val script = buildString {
            append("for p in ")
            append(CPUFREQ_ROOT)
            append("/policy*; do [ -d \"\$p\" ] || continue; ")
            append("echo \"\${p##*/}|\$(cat \$p/related_cpus 2>/dev/null)|\$(cat \$p/scaling_governor 2>/dev/null)|")
            append("\$(cat \$p/scaling_min_freq 2>/dev/null)|\$(cat \$p/scaling_max_freq 2>/dev/null)|")
            append("\$(cat \$p/cpuinfo_min_freq 2>/dev/null)|\$(cat \$p/cpuinfo_max_freq 2>/dev/null)\"; done")
        }
        return exec(script).out.mapNotNull { line ->
            val parts = line.trim().split('|')
            if (parts.size < 7) return@mapNotNull null
            val min = parts[3].toLongOrNull() ?: return@mapNotNull null
            val max = parts[4].toLongOrNull() ?: return@mapNotNull null
            val hwMin = parts[5].toLongOrNull() ?: min
            val hwMax = parts[6].toLongOrNull() ?: max
            CpuPolicy(
                id = parts[0],
                cpus = parts[1].trim(),
                governor = parts[2],
                minKhz = min,
                maxKhz = max,
                hwMinKhz = hwMin.coerceAtLeast(1),
                hwMaxKhz = hwMax.coerceAtLeast(hwMin + 1),
            )
        }.sortedBy { it.id.removePrefix("policy").toIntOrNull() ?: 0 }
    }

    suspend fun readGpu(): GpuState? {
        val script = "G=$KGSL_ROOT; [ -d \"\$G\" ] || { echo none; exit 0; }; " +
            "echo \"\$(cat \$G/num_pwrlevels 2>/dev/null)|\$(cat \$G/min_pwrlevel 2>/dev/null)|" +
            "\$(cat \$G/max_pwrlevel 2>/dev/null)|\$(cat \$G/gpu_available_frequencies 2>/dev/null)\""
        val line = exec(script).out.firstOrNull()?.trim() ?: return null
        if (line == "none") return null
        val parts = line.split('|')
        if (parts.size < 4) return null
        val levels = parts[0].toIntOrNull() ?: return null
        val minLevel = parts[1].toIntOrNull() ?: return null
        val maxLevel = parts[2].toIntOrNull() ?: 0
        val rawFreqs = parts[3].split(' ').mapNotNull { it.trim().toLongOrNull() }
        if (levels <= 0 || rawFreqs.isEmpty()) return null
        // kgsl 的 gpu_available_frequencies 单位是 Hz（如 903000000 = 903 MHz），
        // 统一换算成 kHz，和 CPU 的 scaling_*_freq 用同一个单位，UI 才能按 MHz/GHz 正确显示。
        val freqs = if (rawFreqs.max() > 100_000_000L) rawFreqs.map { it / 1000L } else rawFreqs
        return GpuState(
            levels = levels,
            minLevel = minLevel.coerceIn(0, levels - 1),
            maxLevel = maxLevel.coerceIn(0, levels - 1),
            freqsKhz = freqs,
        )
    }

    suspend fun readTemperatureC(): Int? {
        val script = "for z in /sys/class/thermal/thermal_zone*/temp; do cat \"\$z\" 2>/dev/null; done | sort -n | tail -1"
        val raw = exec(script).out.firstOrNull()?.trim()?.toLongOrNull() ?: return null
        return (raw / 1000L).toInt()
    }

    fun hasSnapshot(context: Context): Boolean = snapshotFile(context).isFile

    fun isDirty(context: Context): Boolean = dirtyFile(context).isFile

    suspend fun saveSnapshot(context: Context, cpu: List<CpuPolicy>, gpu: GpuState?): PerfSnapshot {
        val snapshot = PerfSnapshot(cpu, gpu, System.currentTimeMillis())
        val cpuArray = JSONArray()
        cpu.forEach { policy ->
            cpuArray.put(
                JSONObject()
                    .put("id", policy.id)
                    .put("cpus", policy.cpus)
                    .put("governor", policy.governor)
                    .put("min", policy.minKhz)
                    .put("max", policy.maxKhz)
                    .put("hwMin", policy.hwMinKhz)
                    .put("hwMax", policy.hwMaxKhz)
            )
        }
        val root = JSONObject()
            .put("savedAt", snapshot.savedAt)
            .put("cpu", cpuArray)
        gpu?.let {
            root.put(
                "gpu",
                JSONObject()
                    .put("levels", it.levels)
                    .put("minLevel", it.minLevel)
                    .put("maxLevel", it.maxLevel)
                    .put("freqs", JSONArray(it.freqsKhz))
            )
        }
        withContext(Dispatchers.IO) {
            snapshotFile(context).writeText(root.toString())
            dirtyFile(context).writeText("1")
        }
        return snapshot
    }

    suspend fun loadSnapshot(context: Context): PerfSnapshot? = withContext(Dispatchers.IO) {
        val file = snapshotFile(context)
        if (!file.isFile) return@withContext null
        runCatching {
            val root = JSONObject(file.readText())
            val cpuJson = root.optJSONArray("cpu") ?: JSONArray()
            val cpu = buildList {
                for (index in 0 until cpuJson.length()) {
                    val item = cpuJson.getJSONObject(index)
                    add(
                        CpuPolicy(
                            id = item.getString("id"),
                            cpus = item.optString("cpus"),
                            governor = item.optString("governor"),
                            minKhz = item.optLong("min"),
                            maxKhz = item.optLong("max"),
                            hwMinKhz = item.optLong("hwMin"),
                            hwMaxKhz = item.optLong("hwMax"),
                        )
                    )
                }
            }
            val gpuJson = root.optJSONObject("gpu")
            val gpu = gpuJson?.let {
                val freqs = it.optJSONArray("freqs") ?: JSONArray()
                GpuState(
                    levels = it.optInt("levels"),
                    minLevel = it.optInt("minLevel"),
                    maxLevel = it.optInt("maxLevel"),
                    freqsKhz = List(freqs.length()) { index -> freqs.optLong(index) },
                )
            }
            PerfSnapshot(cpu, gpu, root.optLong("savedAt"))
        }.getOrNull()
    }

    suspend fun applyCpu(policy: CpuPolicy, minKhz: Long, maxKhz: Long): Boolean {
        val min = minKhz.coerceIn(policy.hwMinKhz, policy.hwMaxKhz)
        val max = maxKhz.coerceIn(min, policy.hwMaxKhz)
        val script = buildString {
            append("P=")
            append(ContainerCommandBuilder.quote("$CPUFREQ_ROOT/${policy.id}"))
            append("; ")
            append("[ -d \"\$P\" ] || exit 2; ")
            append("if [ $min -gt \$(cat \$P/scaling_max_freq) ]; then echo $max > \$P/scaling_max_freq || exit 3; fi; ")
            append("echo $min > \$P/scaling_min_freq || exit 4; ")
            append("echo $max > \$P/scaling_max_freq || exit 5")
        }
        return exec(script).isSuccess
    }

    suspend fun applyGpu(level: Int): Boolean {
        val script = "G=$KGSL_ROOT; [ -d \"\$G\" ] || exit 2; " +
            "M=\$(cat \$G/max_pwrlevel 2>/dev/null); " +
            "if [ -n \"\$M\" ] && [ $level -lt \$M ]; then echo $level > \$G/max_pwrlevel || exit 3; fi; " +
            "echo $level > \$G/min_pwrlevel || exit 4; " +
            "echo $level > \$G/max_pwrlevel || exit 5"
        return exec(script).isSuccess
    }

    suspend fun restoreAll(cpu: List<CpuPolicy>, gpu: GpuState?): Boolean {
        var success = true
        cpu.forEach { policy ->
            // Restore the hardware range, never the min/max captured at apply time:
            // that pair can be a transient boost (min == max) and would leave the
            // cluster pinned. The snapshot still supplies the governor and GPU levels.
            val script = buildString {
                append("P=")
                append(ContainerCommandBuilder.quote("$CPUFREQ_ROOT/${policy.id}"))
                append("; [ -d \"\$P\" ] || exit 0; ")
                append("echo ")
                append(ContainerCommandBuilder.quote(policy.governor))
                append(" > \$P/scaling_governor 2>/dev/null; ")
                append("echo ${policy.hwMaxKhz} > \$P/scaling_max_freq 2>/dev/null; ")
                append("echo ${policy.hwMinKhz} > \$P/scaling_min_freq 2>/dev/null; ")
                append("echo ${policy.hwMaxKhz} > \$P/scaling_max_freq 2>/dev/null")
            }
            if (!exec(script).isSuccess) success = false
        }
        gpu?.let {
            val script = "G=$KGSL_ROOT; [ -d \"\$G\" ] || exit 0; " +
                "echo ${it.maxLevel} > \$G/max_pwrlevel 2>/dev/null; " +
                "echo ${it.minLevel} > \$G/min_pwrlevel 2>/dev/null; " +
                "echo ${it.maxLevel} > \$G/max_pwrlevel 2>/dev/null"
            if (!exec(script).isSuccess) success = false
        }
        return success
    }

    suspend fun restoreFromSnapshot(context: Context): Boolean {
        val snapshot = loadSnapshot(context) ?: return false
        val restored = restoreAll(snapshot.cpu, snapshot.gpu)
        val cpuNow = readCpu()
        val verified = snapshot.cpu.all { origin ->
            val current = cpuNow.firstOrNull { it.id == origin.id } ?: return@all false
            current.minKhz == origin.hwMinKhz && current.maxKhz == origin.hwMaxKhz
        }
        if (restored && verified) {
            clear(context)
            return true
        }
        return false
    }

    fun clear(context: Context) {
        snapshotFile(context).delete()
        dirtyFile(context).delete()
        prefs(context).edit().remove(KEY_AUTO_RESTORE_AT).apply()
        cancelAutoRestoreAlarm(context)
    }
}
