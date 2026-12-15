package com.droidspaces.app.ui.screen

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SettingsBackupRestore
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droidspaces.app.R
import com.droidspaces.app.ui.component.SectionHeader
import com.droidspaces.app.ui.component.StatusPill
import com.droidspaces.app.ui.theme.JetBrainsMono
import com.droidspaces.app.ui.util.FullScreenLoading
import com.droidspaces.app.ui.util.LoadingIndicator
import com.droidspaces.app.ui.util.LoadingSize
import com.droidspaces.app.util.AnimationUtils
import com.droidspaces.app.util.CpuPolicy
import com.droidspaces.app.util.GpuPreset
import com.droidspaces.app.util.GpuState
import com.droidspaces.app.util.PerformanceTuner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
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
        abs(current.start - want.start) <= span * 0.01f &&
            abs(current.endInclusive - want.endInclusive) <= span * 0.01f
    }
}

private fun formatKhz(khz: Long): String =
    if (khz >= 1_000_000L) String.format(Locale.US, "%.2f GHz", khz / 1_000_000.0)
    else String.format(Locale.US, "%d MHz", khz / 1000L)

private fun formatCountdown(ms: Long): String {
    val totalSeconds = ((ms + 999L) / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%02d:%02d", totalSeconds / 60L, totalSeconds % 60L)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerformanceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current

    var cpuPolicies by remember { mutableStateOf<List<CpuPolicy>>(emptyList()) }
    var gpuState by remember { mutableStateOf<GpuState?>(null) }
    var temperature by remember { mutableStateOf<Int?>(null) }
    val pendingCpu = remember { mutableStateMapOf<String, ClosedFloatingPointRange<Float>>() }
    var pendingGpu by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var hasSnapshot by remember { mutableStateOf(false) }
    var autoRemainingMs by remember { mutableLongStateOf(0L) }

    suspend fun reload() {
        cpuPolicies = PerformanceTuner.readCpu()
        gpuState = PerformanceTuner.readGpu()
        temperature = PerformanceTuner.readTemperatureC()
        hasSnapshot = PerformanceTuner.hasSnapshot(context)
        autoRemainingMs = if (PerformanceTuner.isDirty(context)) {
            PerformanceTuner.remainingAutoRestoreMs(context)
        } else {
            0L
        }
        loaded = true
    }

    val selectedCpuPreset by remember(cpuPolicies) {
        derivedStateOf {
            CpuPreset.values().firstOrNull { presetSelected(it, cpuPolicies, pendingCpu) }
        }
    }

    LaunchedEffect(Unit) {
        reload()
    }

    // Countdown for the auto-restore timer. Only touches local state and the
    // clock, so it can tick twice a second without hammering the root shell.
    LaunchedEffect(Unit) {
        var lastDirty = false
        while (true) {
            val dirty = PerformanceTuner.isDirty(context)
            if (dirty) {
                autoRemainingMs = PerformanceTuner.remainingAutoRestoreMs(context)
                if (PerformanceTuner.isAutoRestoreDue(context)) {
                    busy = true
                    val restored = PerformanceTuner.restoreFromSnapshot(context)
                    if (restored) {
                        Toast.makeText(context, R.string.perf_restored, Toast.LENGTH_SHORT).show()
                        reload()
                    }
                    busy = false
                }
            } else {
                autoRemainingMs = 0L
                // The Application watchdog (or the alarm) may have restored while we
                // were showing the applied values, so pick up the real sysfs state.
                if (lastDirty) reload()
            }
            lastDirty = dirty
            delay(500)
        }
    }

    // Temperature watchdog. A slow poll (5 s) keeps the root shell quiet; the
    // Application-level watchdog does the same check while this screen is gone.
    LaunchedEffect(Unit) {
        while (true) {
            temperature = PerformanceTuner.readTemperatureC()
            val limit = PerformanceTuner.THERMAL_LIMIT_C
            if (PerformanceTuner.isDirty(context) && (temperature ?: 0) >= limit) {
                busy = true
                val restored = PerformanceTuner.restoreFromSnapshot(context)
                if (restored) {
                    Toast.makeText(context, R.string.perf_thermal_restore, Toast.LENGTH_LONG).show()
                    reload()
                }
                busy = false
            }
            delay(5000)
        }
    }

    val tempFraction = ((temperature ?: 0).toFloat() / PerformanceTuner.THERMAL_LIMIT_C).coerceIn(0f, 1f)
    val animatedTemp by animateFloatAsState(
        targetValue = tempFraction,
        animationSpec = AnimationUtils.mediumSpec(),
        label = "perf_temperature"
    )
    val tempAccent = when {
        tempFraction >= 0.9f -> MaterialTheme.colorScheme.error
        tempFraction >= 0.75f -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = context.getString(R.string.perf_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                }
            )
        },
        bottomBar = {
            PerformanceBottomBar(
                canApply = loaded && !busy,
                canRestore = loaded && !busy && hasSnapshot,
                busy = busy,
                autoRemainingMs = autoRemainingMs,
                onApply = {
                    if (busy) return@PerformanceBottomBar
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
                        // Even a partial apply leaves sysfs modified, so the snapshot is
                        // dirty and the timer must run to put the defaults back.
                        if (PerformanceTuner.isDirty(context)) {
                            PerformanceTuner.markApplied(context)
                        }
                        pendingCpu.clear()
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
                onRestore = {
                    if (busy) return@PerformanceBottomBar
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
                }
            )
        }
    ) { padding ->
        if (!loaded) {
            FullScreenLoading(message = context.getString(R.string.loading), modifier = Modifier.padding(padding))
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PerformanceHeroCard(
                temperature = temperature,
                tempAccent = tempAccent,
                tempProgress = { animatedTemp },
                isActive = autoRemainingMs > 0L,
                note = context.getString(R.string.perf_global_note)
            )

            SectionHeader(text = context.getString(R.string.perf_cpu_section))

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CpuPreset.values().forEach { preset ->
                    val selected = selectedCpuPreset == preset
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            cpuPolicies.forEach { policy ->
                                pendingCpu[policy.id] = presetRange(policy, preset)
                            }
                        },
                        label = {
                            Text(
                                text = context.getString(presetLabel(preset)),
                                style = MaterialTheme.typography.labelLarge
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            selected = selected,
                            enabled = true,
                            borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            selectedBorderColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }

            cpuPolicies.forEach { policy ->
                CpuClusterCard(
                    policy = policy,
                    pendingCpu = pendingCpu
                ) { range ->
                    pendingCpu[policy.id] = range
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
                GpuCard(
                    gpu = gpu,
                    level = pendingGpu ?: gpu.pinnedLevel,
                    onSelect = { preset ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        pendingGpu = gpu.levelForPreset(preset.fraction)
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

private fun presetLabel(preset: CpuPreset): Int = when (preset) {
    CpuPreset.Power -> R.string.perf_preset_power
    CpuPreset.Balanced -> R.string.perf_preset_balanced
    CpuPreset.Performance -> R.string.perf_preset_performance
    CpuPreset.Max -> R.string.perf_preset_max
}

private fun gpuPresetLabel(preset: GpuPreset): Int = when (preset) {
    GpuPreset.Power -> R.string.perf_preset_power
    GpuPreset.Balanced -> R.string.perf_preset_balanced
    GpuPreset.Performance -> R.string.perf_preset_performance
    GpuPreset.Max -> R.string.perf_preset_max
}

@Composable
private fun PerformanceHeroCard(
    temperature: Int?,
    tempAccent: Color,
    tempProgress: () -> Float,
    isActive: Boolean,
    note: String,
) {
    val context = LocalContext.current
    val statusText = context.getString(
        if (isActive) R.string.perf_status_active else R.string.perf_status_auto
    )
    val statusAccent = if (isActive) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPill(label = statusText, color = statusAccent)
                    Text(
                        text = context.getString(
                            R.string.perf_temperature,
                            temperature?.toString() ?: "-"
                        ),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        progress = tempProgress,
                        modifier = Modifier.size(72.dp),
                        color = tempAccent,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        strokeWidth = 6.dp,
                        strokeCap = StrokeCap.Round
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = temperature?.let { "$it℃" } ?: "--",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = context.getString(R.string.perf_temperature_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                }
            }
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun CpuClusterCard(
    policy: CpuPolicy,
    pendingCpu: Map<String, ClosedFloatingPointRange<Float>>,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit,
) {
    val context = LocalContext.current
    val pending = pendingCpu[policy.id]
    val range = pending ?: (policy.minKhz.toFloat()..policy.maxKhz.toFloat())
    val modified = range.start != policy.minKhz.toFloat() || range.endInclusive != policy.maxKhz.toFloat()
    val borderColor by animateColorAsState(
        targetValue = if (modified) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        animationSpec = AnimationUtils.fastSpec(),
        label = "cpu_card_border"
    )
    Surface(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = String.format(
                            Locale.US,
                            context.getString(R.string.perf_cpu_cluster),
                            policy.cpus.replace(' ', ',')
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = policy.governor,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = JetBrainsMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${formatKhz(range.start.roundToLong())} – ${formatKhz(range.endInclusive.roundToLong())}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = JetBrainsMono,
                    color = if (modified) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            RangeSlider(
                value = range,
                onValueChange = onRangeChange,
                valueRange = policy.hwMinKhz.toFloat()..policy.hwMaxKhz.toFloat(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "${formatKhz(policy.hwMinKhz)} – ${formatKhz(policy.hwMaxKhz)}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = JetBrainsMono,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
            )
        }
    }
}

@Composable
private fun GpuCard(
    gpu: GpuState,
    level: Int?,
    onSelect: (GpuPreset) -> Unit,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (level != null) context.getString(R.string.perf_gpu_level, level)
                        else context.getString(R.string.perf_gpu_auto),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (level != null) formatKhz(gpu.khzForLevel(level))
                        else "${formatKhz(gpu.minKhz)} – ${formatKhz(gpu.maxKhz)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = JetBrainsMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                GpuPreset.values().forEach { preset ->
                    val selected = level != null && level == gpu.levelForPreset(preset.fraction)
                    FilterChip(
                        selected = selected,
                        onClick = { onSelect(preset) },
                        label = {
                            Text(
                                text = context.getString(gpuPresetLabel(preset)),
                                style = MaterialTheme.typography.labelLarge
                            )
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            selected = selected,
                            enabled = true,
                            borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            selectedBorderColor = MaterialTheme.colorScheme.primary
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun PerformanceBottomBar(
    canApply: Boolean,
    canRestore: Boolean,
    busy: Boolean,
    autoRemainingMs: Long,
    onApply: () -> Unit,
    onRestore: () -> Unit,
) {
    val context = LocalContext.current
    val remainingFraction = (autoRemainingMs.toFloat() / PerformanceTuner.AUTO_RESTORE_MS.toFloat()).coerceIn(0f, 1f)
    val animatedRemaining by animateFloatAsState(
        targetValue = remainingFraction,
        animationSpec = AnimationUtils.fastSpec(),
        label = "auto_restore_progress"
    )
    val applyFill = if (canApply) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val applyAccent = if (canApply) MaterialTheme.colorScheme.primary
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val restoreFill = if (canRestore) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f)
    val restoreAccent = if (canRestore) MaterialTheme.colorScheme.onSurfaceVariant
    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                thickness = 1.dp
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AnimatedVisibility(
                    visible = autoRemainingMs > 0L,
                    enter = expandVertically(animationSpec = AnimationUtils.mediumSpec()) + fadeIn(animationSpec = AnimationUtils.mediumSpec()),
                    exit = shrinkVertically(animationSpec = AnimationUtils.mediumSpec()) + fadeOut(animationSpec = AnimationUtils.fastSpec())
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Default.Timer,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = context.getString(
                                        R.string.perf_auto_restore_in,
                                        formatCountdown(autoRemainingMs)
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { animatedRemaining },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            strokeCap = StrokeCap.Round
                        )
                    }
                }

                // The action pill: a tinted wrapper around the two peer actions.
                // The buttons are rounder than the wrapper on purpose.
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Surface(
                            onClick = onRestore,
                            enabled = canRestore,
                            modifier = Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(16.dp)),
                            shape = RoundedCornerShape(16.dp),
                            color = restoreFill,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.SettingsBackupRestore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = restoreAccent
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = context.getString(R.string.perf_restore),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = restoreAccent,
                                    maxLines = 1
                                )
                            }
                        }
                        Surface(
                            onClick = onApply,
                            enabled = canApply,
                            modifier = Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(16.dp)),
                            shape = RoundedCornerShape(16.dp),
                            color = applyFill,
                            border = BorderStroke(1.dp, applyAccent.copy(alpha = 0.2f))
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (busy) {
                                    LoadingIndicator(size = LoadingSize.Small, color = applyAccent)
                                } else {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = applyAccent
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = context.getString(
                                        if (busy) R.string.perf_applying else R.string.perf_apply
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = applyAccent,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
