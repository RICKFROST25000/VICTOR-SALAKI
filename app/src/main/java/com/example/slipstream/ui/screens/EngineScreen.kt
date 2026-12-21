package com.example.slipstream.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.slipstream.core.config.ResolverHealth
import com.example.slipstream.core.config.ResolverPolicyEngine
import com.example.slipstream.core.config.VpnProfilePreset
import com.example.slipstream.core.engine.ProfileTelemetrySnapshot
import com.example.slipstream.core.engine.ResolverHealthState
import com.example.slipstream.ui.AppStateViewModel
import com.example.slipstream.ui.LogLevel
import com.example.slipstream.ui.MainUiState
import com.example.slipstream.ui.components.CompactOutlineAction
import com.example.slipstream.ui.components.MetricChip
import com.example.slipstream.ui.components.SectionHeader
import com.example.slipstream.ui.components.StatusPill
import com.example.slipstream.ui.components.TelemetryCard
import com.example.slipstream.ui.components.copyToClipboard
import com.example.slipstream.ui.theme.AmberPacing
import com.example.slipstream.ui.theme.BorderSubtle
import com.example.slipstream.ui.theme.EmeraldLink
import com.example.slipstream.ui.theme.JetBrainsMonoFamily
import com.example.slipstream.ui.theme.ObsidianBg
import com.example.slipstream.ui.theme.SignalCyan
import com.example.slipstream.ui.theme.SignalRose
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun EngineScreen(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Resolver policy interactive inputs (mirrors resolver_policy.rs)
    var rttMs by rememberSaveable { mutableFloatStateOf(45f) }
    var lossPercent by rememberSaveable { mutableFloatStateOf(2f) }
    var badTicks by rememberSaveable { mutableIntStateOf(0) }
    var goodTicks by rememberSaveable { mutableIntStateOf(5) }
    var probeFailures by rememberSaveable { mutableIntStateOf(0) }

    // Authoritative pacing budget calculator (mirrors pacing.rs)
    var pacingRateKb by rememberSaveable { mutableFloatStateOf(120f) }
    var cwndKb by rememberSaveable { mutableFloatStateOf(24f) }

    var logFilter by rememberSaveable { mutableStateOf<LogLevel?>(null) }
    var inspectedPresetId by rememberSaveable { mutableStateOf(state.activePreset.id) }
    val inspectedPreset = VpnProfilePreset.fromIdOrDefault(inspectedPresetId)
    val inspectedStats = state.telemetryByProfile[inspectedPreset.id]
        ?: ProfileTelemetrySnapshot(profileId = inspectedPreset.id)

    val rttUs = (rttMs * 1000f).toDouble()
    val lossRatio = (lossPercent / 100f).toDouble()
    val score = ResolverPolicyEngine.compositeScore(rttUs, lossRatio)
    val shouldDuplicate = ResolverPolicyEngine.shouldDuplicateSetupPackets(lossRatio)
    val projectedHealth = ResolverPolicyEngine.evaluateHealth(
        currentHealth = ResolverHealth.ACTIVE,
        isPrimary = false,
        probeFailures = probeFailures,
        consecutiveBadTicks = badTicks,
        consecutiveGoodTicks = goodTicks
    )

    val mtu = 140
    val pacing = remember(pacingRateKb, cwndKb, rttUs, mtu) {
        ResolverPolicyEngine.computePacingBudget(
            pacingRateBytesPerSec = (pacingRateKb * 1024f).toLong(),
            lastPacingRateBytesPerSec = (pacingRateKb * 900f).toLong(),
            cwndBytes = (cwndKb * 1024f).toLong(),
            rttUs = rttUs.toLong(),
            mtu = mtu
        )
    }

    val filteredLogs = remember(state.logs, logFilter) {
        if (logFilter == null) state.logs else state.logs.filter { it.level == logFilter }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // Independent Three-Profile Telemetry Viewer
        item {
            val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
            TelemetryCard {
                SectionHeader(
                    "Independent Profile Telemetry",
                    "Historical metrics isolated across Balanced, High Speed, and High Reliability"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VpnProfilePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = inspectedPreset == preset,
                            onClick = { inspectedPresetId = preset.id },
                            label = { Text(preset.displayName, maxLines = 1) },
                            modifier = Modifier.testTag("stats_preset_${preset.id}")
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricChip(
                        label = "STATUS",
                        value = inspectedStats.connectionStatus.take(10),
                        accent = if (inspectedStats.connectionStatus == "CONNECTED") EmeraldLink else SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "DUP REQ/EFF",
                        value = "${inspectedStats.requestedPacketDuplication}/${inspectedStats.requestedSetupDuplication} → ${inspectedStats.effectivePacketDuplication}/${inspectedStats.effectiveSetupDuplication}",
                        accent = if (inspectedStats.duplicationWasCapped) AmberPacing else SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricChip(
                        label = "LAT AVG/P50/P95",
                        value = "${inspectedStats.avgLatencyMs?.toInt() ?: "—"}/${inspectedStats.p50LatencyMs?.toInt() ?: "—"}/${inspectedStats.p95LatencyMs?.toInt() ?: "—"}ms",
                        accent = SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "RESOLVERS",
                        value = "${inspectedStats.successfulResolverCount}/${inspectedStats.totalResolverCount}",
                        accent = EmeraldLink,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "Connection: uptime ${inspectedStats.uptimeSeconds}s · total ${inspectedStats.totalConnectionDurationSeconds}s · " +
                        "start ${inspectedStats.connectionStartTimeMs?.let { timeFmt.format(Date(it)) } ?: "—"} · " +
                        "last OK ${inspectedStats.lastSuccessfulConnectionMs?.let { timeFmt.format(Date(it)) } ?: "—"}\n" +
                        "Resolver: ${inspectedStats.activeResolver ?: "Unavailable"} (${inspectedStats.resolverHealthLabel}) · " +
                        "fails ${inspectedStats.resolverFailureCount} · recovery ${inspectedStats.resolverRecoveryTimeMs?.let { "${it}ms" } ?: "—"}\n" +
                        "Traffic Up: cur ${inspectedStats.uploadBps?.let { "$it B/s" } ?: "Unavailable"} / avg ${inspectedStats.avgUploadBps?.let { "$it B/s" } ?: "—"} / peak ${inspectedStats.peakUploadBps?.let { "$it B/s" } ?: "—"} / total ${inspectedStats.totalUploadBytes?.let { "$it B" } ?: "—"}\n" +
                        "Traffic Down: cur ${inspectedStats.downloadBps?.let { "$it B/s" } ?: "Unavailable"} / avg ${inspectedStats.avgDownloadBps?.let { "$it B/s" } ?: "—"} / peak ${inspectedStats.peakDownloadBps?.let { "$it B/s" } ?: "—"} / total ${inspectedStats.totalDownloadBytes?.let { "$it B" } ?: "—"}\n" +
                        "Packets: orig ${inspectedStats.originalPackets ?: "—"}, copies ${inspectedStats.transmittedCopies ?: "—"}, retrans ${inspectedStats.retransmissions ?: "—"}, " +
                        "loss ${inspectedStats.resolverPacketLossRatio?.let { String.format(Locale.US, "%.1f%%", it * 100.0) } ?: "—"}, " +
                        "overhead ${inspectedStats.estimatedDuplicationOverheadRatio?.let { String.format(Locale.US, "%.1f%%", it * 100.0) } ?: "Unavailable"}\n" +
                        "Recovery: attempts ${inspectedStats.totalReconnectAttempts}, ok ${inspectedStats.successfulReconnections}, failed ${inspectedStats.failedReconnections}, " +
                        "avg ${inspectedStats.avgRecoveryTimeMs?.let { "${it}ms" } ?: "—"}, last ${inspectedStats.lastNetworkRecoveryReason ?: "—"}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Persisted Resolver Diagnostics History
        item {
            val records = state.resolverHistory.values.sortedByDescending { it.lastUpdatedMs }
            TelemetryCard {
                SectionHeader(
                    "Resolver Diagnostics History",
                    "Ordinary DNS, tunnel initialization, and traffic forwarding are tracked separately"
                )
                if (records.isEmpty()) {
                    Text(
                        text = "No resolver diagnostics recorded yet. Run a live probe in Codec Lab or connect with telemetry-enabled engine.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    records.forEach { rec ->
                        val pillAccent = when (rec.healthState) {
                            ResolverHealthState.HEALTHY -> EmeraldLink
                            ResolverHealthState.DEGRADED -> AmberPacing
                            ResolverHealthState.UNAVAILABLE -> SignalRose
                            ResolverHealthState.TESTING -> SignalCyan
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.small,
                            color = ObsidianBg,
                            border = BorderStroke(1.dp, BorderSubtle)
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = rec.resolverAddress,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily)
                                    )
                                    StatusPill(
                                        label = "${rec.healthState.label.uppercase()} · ${rec.compatibility.label.uppercase()}",
                                        accent = pillAccent
                                    )
                                }
                                Text(
                                    text = "DNS: ${rec.dnsSuccessRate?.let { String.format(Locale.US, "%.0f%%", it * 100.0) } ?: "—"} · " +
                                        "Init: ${rec.tunnelInitSuccessRate?.let { String.format(Locale.US, "%.0f%%", it * 100.0) } ?: "—"} · " +
                                        "Fwd: ${if (rec.trafficForwardingOk) "OK" else "No"}\n" +
                                        "RTT avg/p95: ${rec.avgRttMs?.toInt() ?: "—"}/${rec.p95RttMs?.toInt() ?: "—"}ms · " +
                                        "Loss: ${rec.packetLossRatio?.let { String.format(Locale.US, "%.1f%%", it * 100.0) } ?: "—"} · " +
                                        "MTU U/D: ${rec.uploadMtu ?: "—"}/${rec.downloadMtu ?: "—"} · " +
                                        "Fails: ${rec.failureCount} · Rec: ${rec.recoveryTimeMs?.let { "${it}ms" } ?: "—"}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Adaptive Duplication Adjustment Log
        if (state.duplicationAdjustments.isNotEmpty()) {
            item {
                TelemetryCard {
                    SectionHeader(
                        "Adaptive Duplication Events",
                        "Loss-driven adjustments respecting profile and VPS caps"
                    )
                    state.duplicationAdjustments.take(6).forEach { adj ->
                        Text(
                            text = "${adj.previousNormal}/${adj.previousSetup} → ${adj.newNormal}/${adj.newSetup} (${if (adj.appliedViaRestart) "restart" else "live"}): ${adj.reason}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Resolver Score & Health Policy Calculator
        item {
            TelemetryCard {
                SectionHeader(
                    "Resolver Policy Engine",
                    "score = 1000 / (max(rttMs, 1) * (1 + loss * 50))"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricChip(
                        label = "COMPOSITE",
                        value = "%.2f".format(score),
                        accent = SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "SECONDARY",
                        value = projectedHealth.name,
                        accent = when (projectedHealth) {
                            ResolverHealth.ACTIVE -> EmeraldLink
                            ResolverHealth.STANDBY -> AmberPacing
                            ResolverHealth.DISABLED -> SignalRose
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                StatusPill(
                    label = if (shouldDuplicate) "SETUP DUPLICATION ON (>= 5% loss)" else "SETUP DUPLICATION OFF",
                    accent = if (shouldDuplicate) AmberPacing else EmeraldLink
                )

                Text(
                    text = "EWMA RTT: ${rttMs.roundToInt()} ms",
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(value = rttMs, onValueChange = { rttMs = it }, valueRange = 5f..500f)

                Text(
                    text = "EWMA Loss Ratio: %.1f%%".format(lossPercent),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(value = lossPercent, onValueChange = {
                    lossPercent = it
                    badTicks = if (it >= 10f) 3 else 0
                    goodTicks = if (it < 10f) 5 else 0
                }, valueRange = 0f..35f)

                Text(
                    text = "Probe Failures: $probeFailures / ${ResolverPolicyEngine.DISABLE_AFTER_PROBE_FAILURES} (disable threshold)",
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = probeFailures.toFloat(),
                    onValueChange = { probeFailures = it.roundToInt() },
                    valueRange = 0f..10f,
                    steps = 9
                )
            }
        }

        // Authoritative Pacing Poll Budget
        item {
            TelemetryCard {
                SectionHeader(
                    "Authoritative Pacing Budget",
                    "Derived from pacing rate, MTU=$mtu B, and RTT proxy"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricChip(
                        label = "TARGET QPS",
                        value = "%.0f".format(pacing.targetQps),
                        accent = SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "INFLIGHT",
                        value = "${pacing.targetInflightPolls}",
                        accent = EmeraldLink,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "GAIN",
                        value = "%.2fx".format(pacing.gain),
                        accent = if (pacing.usedCwndFallback) AmberPacing else SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text(
                    text = if (pacingRateKb <= 0f) {
                        "Pacing Rate: 0 KB/s (using CWND fallback)"
                    } else {
                        "Pacing Rate: ${pacingRateKb.roundToInt()} KB/s"
                    },
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(value = pacingRateKb, onValueChange = { pacingRateKb = it }, valueRange = 0f..512f)

                Text(
                    text = "Fallback CWND: ${cwndKb.roundToInt()} KB",
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(value = cwndKb, onValueChange = { cwndKb = it }, valueRange = 4f..128f)
            }
        }

        // Runtime Logs Header & Filters
        item {
            TelemetryCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        "Runtime Logs",
                        "${state.logs.size} events captured",
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompactOutlineAction(
                            text = "Copy",
                            onClick = {
                                val text = filteredLogs.joinToString("\n") {
                                    "${it.timestamp} [${it.level}] ${it.tag}: ${it.message}"
                                }
                                copyToClipboard(context, "MasterDnsVPN Logs", text, "Logs copied")
                            }
                        )
                        CompactOutlineAction(
                            text = "Clear",
                            onClick = { viewModel.clearLogs() },
                            modifier = Modifier.testTag("clear_logs_button")
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = logFilter == null, onClick = { logFilter = null }, label = { Text("All") })
                    FilterChip(selected = logFilter == LogLevel.INFO, onClick = { logFilter = LogLevel.INFO }, label = { Text("Info") })
                    FilterChip(selected = logFilter == LogLevel.WARN, onClick = { logFilter = LogLevel.WARN }, label = { Text("Warn") })
                    FilterChip(selected = logFilter == LogLevel.ERROR, onClick = { logFilter = LogLevel.ERROR }, label = { Text("Error") })
                }
                HorizontalDivider(color = BorderSubtle)
                if (filteredLogs.isEmpty()) {
                    Text(
                        text = "No log entries match this filter.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        items(filteredLogs.take(60), key = { it.id }) { entry ->
            val accent = when (entry.level) {
                LogLevel.INFO -> SignalCyan
                LogLevel.WARN -> AmberPacing
                LogLevel.ERROR -> SignalRose
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.small,
                color = ObsidianBg,
                border = BorderStroke(1.dp, BorderSubtle)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = entry.timestamp,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = buildString {
                                append("[${entry.tag}")
                                entry.severity?.let { append(" · ${it.label}") }
                                append("]")
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = accent
                        )
                        Text(
                            text = entry.message,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    entry.recommendedAction?.let { action ->
                        Text(
                            text = "Action: $action",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}
