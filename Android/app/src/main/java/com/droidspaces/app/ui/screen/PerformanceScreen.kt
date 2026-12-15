package com.droidspaces.app.ui.screen

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droidspaces.app.R
import com.droidspaces.app.ui.component.SectionHeader
import com.droidspaces.app.util.CpuPolicy
import com.droidspaces.app.util.GpuPreset
import com.droidspaces.app.util.GpuState
import com.droidspaces.app.util.PerformanceTuner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToLong

private enum class CpuPreset(val minFraction: Double, val maxFraction: Double) {
    Power(0.0, 0.0),
    Balanced(0.0, 0.5),
    Performance(0.4, 1.0),
    Max(1.0, 1.0),
}

private fun presetRange(policy: CpuPolicy, preset: CpuPreset): ClosedFloatingPointRange<Float> {
    val span = (policy.hwMaxKhz - policy.hwMinKhz).toDouble()
    val min = policy.hwMinKhz + span * preset.minFraction
    val max = policy.hwMinKhz + span * preset.maxFraction
    return min.toFloat()..max.toFloat()
}

private fun presetSelected(
    preset: CpuPreset,
    policies: List<CpuPolicy>,
    pending: Map<String, ClosedFloatingPointRange<Float>>,
): Boolean {
    if (policies.isEmpty()) return false
    return policies.all { policy ->
        val want = presetRange(policy, preset)
        val current = pending[policy.id] ?: (policy.minKhz.toFloat()..policy.maxKhz.toFloat())
        val span = (policy.hwMaxKhz - policy.hwMinKhz).toFloat().coerceAtLeast(1f)
        kotlin.math.abs(current.start - want.start) <= span * 0.01f &&
            kotlin.math.abs(current.endInclusive - want.endInclusive) <= span * 0.01f
    }
}

private fun formatKhz(khz: Long): String =
    if (khz >= 1_000_000L) String.format(Locale.US, "%.2f GHz", khz / 1_000_000.0)
    else String.format(Locale.US, "%d MHz", khz / 1000L)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerformanceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var cpuPolicies by remember { mutableStateOf<List<CpuPolicy>>(emptyList()) }
    var gpuState by remember { mutableStateOf<GpuState?>(null) }
    var temperature by remember { mutableStateOf<Int?>(null) }
    var pendingCpu by remember { mutableStateOf<Map<String, ClosedFloatingPointRange<Float>>>(emptyMap()) }
    var pendingGpu by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }

    suspend fun reload() {
        cpuPolicies = PerformanceTuner.readCpu()
        gpuState = PerformanceTuner.readGpu()
        temperature = PerformanceTuner.readTemperatureC()
        loaded = true
    }

    LaunchedEffect(Unit) {
        reload()
        while (true) {
            temperature = PerformanceTuner.readTemperatureC()
            val limit = PerformanceTuner.THERMAL_LIMIT_C
            if (PerformanceTuner.isDirty(context) && (temperature ?: 0) >= limit) {
                val ok = PerformanceTuner.restoreFromSnapshot(context)
                if (ok) {
                    Toast.makeText(context, R.string.perf_thermal_restore, Toast.LENGTH_LONG).show()
                    reload()
                }
            }
            delay(5000)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(context.getString(R.string.perf_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = context.getString(R.string.perf_global_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.Speed,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(
                    text = context.getString(
                        R.string.perf_temperature,
                        temperature?.toString() ?: "-"
                    ),
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            SectionHeader(text = context.getString(R.string.perf_cpu_section))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CpuPreset.values().forEach { preset ->
                    FilterChip(
                        selected = presetSelected(preset, cpuPolicies, pendingCpu),
                        onClick = {
                            val ranges = cpuPolicies.associate { policy ->
                                policy.id to presetRange(policy, preset)
                            }
                            pendingCpu = ranges
                        },
                        label = {
                            Text(
                                context.getString(
                                    when (preset) {
                                        CpuPreset.Power -> R.string.perf_preset_power
                                        CpuPreset.Balanced -> R.string.perf_preset_balanced
                                        CpuPreset.Performance -> R.string.perf_preset_performance
                                        CpuPreset.Max -> R.string.perf_preset_max
                                    }
                                )
                            )
                        }
                    )
                }
            }

            if (!loaded) {
                Text(context.getString(R.string.loading), style = MaterialTheme.typography.bodyMedium)
            }

            cpuPolicies.forEach { policy ->
                val range = pendingCpu[policy.id]
                    ?: (policy.minKhz.toFloat()..policy.maxKhz.toFloat())
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = String.format(
                                    Locale.US,
                                    context.getString(R.string.perf_cpu_cluster),
                                    policy.cpus.replace(' ', ',')
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${formatKhz(range.start.roundToLong())} – ${formatKhz(range.endInclusive.roundToLong())}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        RangeSlider(
                            value = range,
                            onValueChange = { pendingCpu = pendingCpu + (policy.id to it) },
                            valueRange = policy.hwMinKhz.toFloat()..policy.hwMaxKhz.toFloat()
                        )
                        Text(
                            text = "${formatKhz(policy.hwMinKhz)} – ${formatKhz(policy.hwMaxKhz)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            SectionHeader(text = context.getString(R.string.perf_gpu_section))

            val gpu = gpuState
            if (gpu == null) {
                Text(
                    text = context.getString(R.string.perf_gpu_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                // 未应用任何档位时 min_pwrlevel != max_pwrlevel，GPU 是自动升降频，
                // 这时不能拿 minLevel 冒充「当前档位」，否则一打开页面就显示成省电档。
                val level = pendingGpu ?: gpu.pinnedLevel
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (level != null) context.getString(R.string.perf_gpu_level, level)
                                else context.getString(R.string.perf_gpu_auto),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (level != null) formatKhz(gpu.khzForLevel(level))
                                else "${formatKhz(gpu.minKhz)} – ${formatKhz(gpu.maxKhz)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GpuPreset.values().forEach { preset ->
                                FilterChip(
                                    selected = level != null && level == gpu.levelForPreset(preset.fraction),
                                    onClick = { pendingGpu = gpu.levelForPreset(preset.fraction) },
                                    label = {
                                        Text(
                                            context.getString(
                                                when (preset) {
                                                    GpuPreset.Power -> R.string.perf_preset_power
                                                    GpuPreset.Balanced -> R.string.perf_preset_balanced
                                                    GpuPreset.Performance -> R.string.perf_preset_performance
                                                    GpuPreset.Max -> R.string.perf_preset_max
                                                }
                                            )
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        if (busy) return@Button
                        busy = true
                        scope.launch {
                            val applied = runCatching {
                                if (!PerformanceTuner.hasSnapshot(context)) {
                                    PerformanceTuner.saveSnapshot(context, cpuPolicies, gpuState)
                                }
                                var ok = true
                                cpuPolicies.forEach { policy ->
                                    val range = pendingCpu[policy.id]
                                    val written = PerformanceTuner.applyCpu(
                                        policy,
                                        range?.start?.roundToLong() ?: policy.minKhz,
                                        range?.endInclusive?.roundToLong() ?: policy.maxKhz
                                    )
                                    if (!written) ok = false
                                }
                                pendingGpu?.let { if (!PerformanceTuner.applyGpu(it)) ok = false }
                                ok
                            }.getOrDefault(false)
                            // 应用后回到 sysfs 的真实值，不让旧的待选区继续盖在界面上。
                            pendingCpu = emptyMap()
                            pendingGpu = null
                            reload()
                            busy = false
                            Toast.makeText(
                                context,
                                if (applied) R.string.perf_applied else R.string.perf_apply_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    enabled = !busy && loaded,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(context.getString(R.string.perf_apply))
                }
                OutlinedButton(
                    onClick = {
                        if (busy) return@OutlinedButton
                        busy = true
                        scope.launch {
                            val restored = PerformanceTuner.restoreFromSnapshot(context)
                            reload()
                            busy = false
                            Toast.makeText(
                                context,
                                if (restored) R.string.perf_restored else R.string.perf_restore_failed,
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    enabled = !busy && loaded && PerformanceTuner.hasSnapshot(context),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(context.getString(R.string.perf_restore))
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
