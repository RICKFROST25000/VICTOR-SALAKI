package com.example.slipstream.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.slipstream.R
import com.example.slipstream.core.config.MasterDnsEncryptionMethod
import com.example.slipstream.core.config.VpnProfilePreset
import com.example.slipstream.core.engine.ProfileTelemetrySnapshot
import com.example.slipstream.ui.MainUiState
import com.example.slipstream.ui.VpnStatus
import com.example.slipstream.ui.components.CodeBlock
import com.example.slipstream.ui.components.MetricChip
import com.example.slipstream.ui.components.StatusPill
import com.example.slipstream.ui.components.TelemetryCard
import com.example.slipstream.ui.theme.AmberPacing
import com.example.slipstream.ui.theme.BorderSubtle
import com.example.slipstream.ui.theme.EmeraldLink
import com.example.slipstream.ui.theme.JetBrainsMonoFamily
import com.example.slipstream.ui.theme.ObsidianBg
import com.example.slipstream.ui.theme.SignalCyan
import com.example.slipstream.ui.theme.SignalRose
import com.example.slipstream.vpn.HevConfigWriter
import com.example.slipstream.vpn.HevVpnConfig
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun TunnelScreen(
    state: MainUiState,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onRefreshReadiness: () -> Unit,
    onOpenConfigTab: () -> Unit,
    onOpenCodecTab: () -> Unit,
    onSelectPreset: (VpnProfilePreset) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var showYamlPreview by rememberSaveable { mutableStateOf(false) }
    var showNativeDetails by rememberSaveable { mutableStateOf(false) }

    val config = state.masterDnsConfig
    val vpnConfig = state.localVpnConfig
    val readiness = state.readiness
    val isStarting = state.vpnStatus == VpnStatus.STARTING_CLIENT ||
        state.vpnStatus == VpnStatus.VERIFYING_SOCKS5 ||
        state.vpnStatus == VpnStatus.AWAITING_VPN_PERMISSION ||
        state.vpnStatus == VpnStatus.STARTING_VPN

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.vpnStatus, state.connectedSinceMs) {
        if (state.vpnStatus == VpnStatus.CONNECTED && state.connectedSinceMs != null) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1000L)
            }
        }
    }

    val statusAccent = when (state.vpnStatus) {
        VpnStatus.CONNECTED -> EmeraldLink
        VpnStatus.STARTING_CLIENT,
        VpnStatus.VERIFYING_SOCKS5,
        VpnStatus.AWAITING_VPN_PERMISSION,
        VpnStatus.STARTING_VPN -> SignalCyan
        VpnStatus.ERROR -> SignalRose
        VpnStatus.DISCONNECTED -> if (readiness?.canStartEndToEnd == true) SignalCyan else AmberPacing
    }
    val statusLabel = when (state.vpnStatus) {
        VpnStatus.CONNECTED -> "TUNNEL ACTIVE"
        VpnStatus.STARTING_CLIENT -> "STARTING CLIENT"
        VpnStatus.VERIFYING_SOCKS5 -> "PROBING SOCKS5"
        VpnStatus.AWAITING_VPN_PERMISSION -> "VPN PERMISSION"
        VpnStatus.STARTING_VPN -> "STARTING HEV"
        VpnStatus.ERROR -> state.lastErrorCode?.label ?: "ERROR"
        VpnStatus.DISCONNECTED -> if (readiness?.canStartEndToEnd == true) "READY" else "SETUP NEEDED"
    }

    val hevYaml = remember(vpnConfig) {
        runCatching {
            HevConfigWriter.buildYaml(
                HevVpnConfig(
                    localSocksHost = vpnConfig.localSocksHost,
                    localSocksPort = vpnConfig.localSocksPort,
                    username = if (vpnConfig.socksAuthEnabled) vpnConfig.socksUsername else "",
                    password = if (vpnConfig.socksAuthEnabled) vpnConfig.socksPassword else "",
                    udpMode = vpnConfig.hevUdpMode
                )
            )
        }.getOrElse { "# Config validation error: ${it.message}" }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // Hero Banner
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                border = BorderStroke(1.dp, statusAccent.copy(alpha = 0.35f)),
                color = ObsidianBg
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    Image(
                        painter = painterResource(id = R.drawable.tunnel_hero_bg_1797776381744),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alpha = 0.55f,
                        modifier = Modifier.matchParentSize()
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        ObsidianBg.copy(alpha = 0.65f),
                                        ObsidianBg.copy(alpha = 0.92f)
                                    )
                                )
                            )
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(label = statusLabel, accent = statusAccent)
                            Text(
                                text = "NET: ${state.activeNetworkLabel}" + if (state.activeNetworkValidated) " ✓" else "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        state.recoveryStatusLabel?.let { recMsg ->
                            Text(
                                text = recMsg,
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberPacing
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            SignalPulseOrb(
                                accent = statusAccent,
                                active = state.vpnStatus == VpnStatus.CONNECTED || isStarting
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = config.profileName.ifBlank { "MasterDnsVPN" },
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = config.domains.firstOrNull() ?: "No domain configured",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                                    color = SignalCyan
                                )
                                Text(
                                    text = state.vpnMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (state.vpnStatus == VpnStatus.ERROR) {
                                        SignalRose
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            when {
                                state.vpnStatus == VpnStatus.CONNECTED -> {
                                    Button(
                                        onClick = onDisconnectClick,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("disconnect_vpn_button"),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = SignalRose,
                                            contentColor = ObsidianBg
                                        )
                                    ) {
                                        Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(8.dp))
                                        Text(stringResource(R.string.action_disconnect_vpn))
                                    }
                                }
                                isStarting -> {
                                    Button(
                                        onClick = {},
                                        enabled = false,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("connecting_vpn_button")
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = SignalCyan
                                        )
                                        Spacer(Modifier.size(8.dp))
                                        Text(
                                            when (state.vpnStatus) {
                                                VpnStatus.STARTING_CLIENT -> "Starting MasterDnsVPN..."
                                                VpnStatus.VERIFYING_SOCKS5 -> "Verifying SOCKS5..."
                                                VpnStatus.AWAITING_VPN_PERMISSION -> "Awaiting Consent..."
                                                else -> "Starting HEV..."
                                            }
                                        )
                                    }
                                }
                                state.vpnStatus == VpnStatus.ERROR -> {
                                    Button(
                                        onClick = onConnectClick,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("reconnect_vpn_button")
                                    ) {
                                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(8.dp))
                                        Text(stringResource(R.string.action_reconnect_vpn))
                                    }
                                }
                                else -> {
                                    Button(
                                        onClick = onConnectClick,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("connect_vpn_button")
                                    ) {
                                        Icon(Icons.Filled.Shield, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(8.dp))
                                        Text(stringResource(R.string.action_connect_vpn))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Core Telemetry Strip
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricChip(
                    label = "SOCKS5",
                    value = ":${vpnConfig.localSocksPort}",
                    accent = SignalCyan,
                    modifier = Modifier.weight(1f)
                )
                val neg = state.duplicationNegotiation
                MetricChip(
                    label = if (neg.wasCapped) "DUP (CAP)" else "DUP",
                    value = if (neg.wasCapped) {
                        "${neg.effectiveNormal}/${neg.effectiveSetup}"
                    } else {
                        "${config.packetDuplicationCount}/${config.setupPacketDuplicationCount}"
                    },
                    accent = if (neg.wasCapped) AmberPacing else SignalCyan,
                    modifier = Modifier.weight(1f)
                )
                MetricChip(
                    label = "CIPHER",
                    value = when (config.encryptionMethod) {
                        MasterDnsEncryptionMethod.NONE -> "NONE"
                        MasterDnsEncryptionMethod.XOR -> "XOR"
                        MasterDnsEncryptionMethod.CHACHA20 -> "CHACHA"
                        MasterDnsEncryptionMethod.AES_128_GCM -> "AES128"
                        MasterDnsEncryptionMethod.AES_192_GCM -> "AES192"
                        MasterDnsEncryptionMethod.AES_256_GCM -> "AES256"
                    },
                    accent = if (config.encryptionMethod == MasterDnsEncryptionMethod.NONE) AmberPacing else EmeraldLink,
                    modifier = Modifier.weight(1f)
                )
                val vec = state.vectorSummary
                MetricChip(
                    label = "VECTORS",
                    value = if (vec != null) "${vec.passed}/${vec.total}" else "—",
                    accent = if (vec != null && vec.failed == 0) EmeraldLink else AmberPacing,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clickable { onOpenCodecTab() }
                )
            }
        }

        // Live Traffic & Uptime Monitoring
        if (state.vpnStatus == VpnStatus.CONNECTED || state.trafficTxBytes > 0L || state.trafficRxBytes > 0L) {
            item {
                val uptimeText = state.connectedSinceMs?.let { start ->
                    formatDuration(((nowMs - start).coerceAtLeast(0L)) / 1000L)
                } ?: "—"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricChip(
                        label = "TX SENT",
                        value = formatBytes(state.trafficTxBytes),
                        accent = SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "RX RECV",
                        value = formatBytes(state.trafficRxBytes),
                        accent = EmeraldLink,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "UPTIME",
                        value = uptimeText,
                        accent = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Three-Profile Selector & Summary
        item {
            TelemetryCard {
                Text("Profiles (3 Independent)", style = MaterialTheme.typography.titleMedium)
                VpnProfilePreset.entries.forEach { preset ->
                    val pCfg = state.profileCatalog.profileFor(preset)
                    val pSnap = state.telemetryByProfile[preset.id]
                        ?: ProfileTelemetrySnapshot(profileId = preset.id)
                    val selected = state.activePreset == preset
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable { onSelectPreset(preset) }
                            .testTag("tunnel_profile_${preset.id}"),
                        shape = MaterialTheme.shapes.small,
                        color = if (selected) SignalCyan.copy(alpha = 0.12f) else ObsidianBg,
                        border = BorderStroke(1.dp, if (selected) SignalCyan else BorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = preset.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (selected) SignalCyan else MaterialTheme.colorScheme.onSurface
                                )
                                StatusPill(
                                    label = pSnap.connectionStatus.take(12),
                                    accent = if (pSnap.connectionStatus == "CONNECTED") EmeraldLink else SignalCyan
                                )
                            }
                            Text(
                                text = "DUP ${pCfg.packetDuplicationCount}/${pCfg.setupPacketDuplicationCount} · " +
                                    "Resolver: ${pSnap.activeResolver ?: "Unavailable"} · " +
                                    "Lat: ${pSnap.avgLatencyMs?.let { "${it.toInt()}ms" } ?: "—"} · " +
                                    "Up/Dn: ${formatRate(pSnap.uploadBps)}/${formatRate(pSnap.downloadBps)} · " +
                                    "Up: ${formatDuration(pSnap.uptimeSeconds)}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Performance Dashboard (honest Unavailable when IPC counters are not present)
        item {
            val snap = state.activeTelemetry
            val activeUptime = state.connectedSinceMs?.let { ((nowMs - it).coerceAtLeast(0L)) / 1000L } ?: snap.uptimeSeconds
            TelemetryCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${config.profileName} Performance", style = MaterialTheme.typography.titleMedium)
                    StatusPill(
                        label = if (snap.structuredTelemetrySeen) "LIVE IPC" else "UNAVAILABLE",
                        accent = if (snap.structuredTelemetrySeen) EmeraldLink else AmberPacing
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricChip(
                        label = "UP SPEED",
                        value = formatRate(snap.uploadBps),
                        accent = SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "DOWN SPEED",
                        value = formatRate(snap.downloadBps),
                        accent = EmeraldLink,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "UPTIME",
                        value = formatDuration(activeUptime),
                        accent = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricChip(
                        label = "RESOLVER",
                        value = snap.resolverHealthLabel.uppercase(),
                        accent = if (snap.resolverHealthLabel == "Healthy") EmeraldLink else AmberPacing,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "LOSS",
                        value = snap.resolverPacketLossRatio?.let { String.format(Locale.US, "%.1f%%", it * 100.0) } ?: "—",
                        accent = if ((snap.resolverPacketLossRatio ?: 0.0) < 0.05) EmeraldLink else AmberPacing,
                        modifier = Modifier.weight(1f)
                    )
                    MetricChip(
                        label = "RETRANS",
                        value = snap.retransmissions?.toString() ?: "—",
                        accent = SignalCyan,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "Total Up: ${snap.totalUploadBytes?.let { formatBytes(it) } ?: "Unavailable"} · " +
                        "Total Down: ${snap.totalDownloadBytes?.let { formatBytes(it) } ?: "Unavailable"} · " +
                        "Reconnects: ${snap.reconnectionCount}\n" +
                        "Packets: orig ${snap.originalPackets ?: "—"}, copies ${snap.transmittedCopies ?: "—"}, " +
                        "overhead ${snap.estimatedDuplicationOverheadRatio?.let { String.format(Locale.US, "%.0f%%", it * 100.0) } ?: "Unavailable"}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!snap.structuredTelemetrySeen) {
                    Text(
                        text = "Live rates, packet loss, copies, and retransmissions appear once MasterDnsVPN emits structured NDJSON frames. Metrics are never fabricated.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Runtime Readiness Checklist
        item {
            val missingNative = readiness?.canStartEndToEnd == false
            TelemetryCard(
                borderColor = if (missingNative) AmberPacing.copy(alpha = 0.45f) else BorderSubtle
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (readiness?.canStartEndToEnd == true) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                            contentDescription = null,
                            tint = if (readiness?.canStartEndToEnd == true) EmeraldLink else AmberPacing,
                            modifier = Modifier.size(20.dp)
                        )
                        Text("Runtime Readiness", style = MaterialTheme.typography.titleMedium)
                    }
                    IconButton(
                        onClick = onRefreshReadiness,
                        modifier = Modifier.testTag("refresh_readiness_button")
                    ) {
                        if (state.checkingReadiness) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.action_refresh_checks),
                                modifier = Modifier.size(20.dp),
                                tint = SignalCyan
                            )
                        }
                    }
                }

                val binOk = readiness?.masterDnsBinaryPresent == true &&
                    readiness.masterDnsBinaryIsElf &&
                    readiness.masterDnsBinaryExecutable
                val binSubtitle = when {
                    readiness?.masterDnsProcessRunning == true -> "Running (ABI ${readiness.detectedAbi})"
                    binOk -> "ELF executable ready (${readiness?.detectedAbi})"
                    readiness?.masterDnsBinaryPresent == true -> "Present, verify ELF & useLegacyPackaging"
                    else -> "Missing libmasterdnsvpn-client.so (${readiness?.detectedAbi ?: "unknown"})"
                }
                ReadinessRow(
                    title = "MasterDnsVPN executable",
                    subtitle = binSubtitle,
                    ok = binOk || readiness?.masterDnsProcessRunning == true
                )

                ReadinessRow(
                    title = "HEV native library",
                    subtitle = if (readiness?.hevLibraryLoaded == true) {
                        "Loaded (hev.htproxy.TProxyService)"
                    } else {
                        "Missing libhev-socks5-tunnel.so"
                    },
                    ok = readiness?.hevLibraryLoaded == true
                )

                ReadinessRow(
                    title = "Local SOCKS5 handshake",
                    subtitle = when {
                        readiness?.socks5HandshakeOk == true -> "RFC 1928 OK on ${vpnConfig.localSocksHost}:${vpnConfig.localSocksPort}"
                        readiness?.socks5Reachable == true -> "TCP open, handshake failed on ${vpnConfig.localSocksHost}:${vpnConfig.localSocksPort}"
                        else -> "Starts automatically on Connect (${vpnConfig.localSocksHost}:${vpnConfig.localSocksPort})"
                    },
                    ok = readiness?.socks5HandshakeOk == true
                )

                ReadinessRow(
                    title = "Android VpnService consent",
                    subtitle = if (readiness?.vpnPermissionGranted == true) "Granted" else "Will prompt after SOCKS5 check",
                    ok = readiness?.vpnPermissionGranted == true
                )

                if (missingNative) {
                    HorizontalDivider(color = BorderSubtle)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .clickable { showNativeDetails = !showNativeDetails }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.native_missing_title),
                            style = MaterialTheme.typography.labelLarge,
                            color = AmberPacing
                        )
                        Icon(
                            imageVector = if (showNativeDetails) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            contentDescription = "Toggle native build notes",
                            tint = AmberPacing
                        )
                    }
                    AnimatedVisibility(visible = showNativeDetails) {
                        Text(
                            text = stringResource(R.string.native_missing_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Active MasterDnsVPN Summary
        item {
            TelemetryCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Filled.Dns, contentDescription = null, tint = SignalCyan, modifier = Modifier.size(19.dp))
                        Text("MasterDnsVPN Profile", style = MaterialTheme.typography.titleMedium)
                    }
                    Box(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(MaterialTheme.shapes.small)
                            .clickable { onOpenConfigTab() }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("edit_profile_link"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Edit",
                            style = MaterialTheme.typography.labelLarge,
                            color = SignalCyan
                        )
                    }
                }

                config.resolvers.forEachIndexed { idx, res ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "#$idx  ${res.formatAddress()}",
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        StatusPill(label = "UDP/53", accent = SignalCyan)
                    }
                }

                HorizontalDivider(color = BorderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Balance: ${config.resolverBalancingStrategy.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val hasKey = config.encryptionMethod == MasterDnsEncryptionMethod.NONE ||
                            config.encryptionKey.isNotBlank()
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (hasKey) EmeraldLink else SignalRose
                        )
                        Text(
                            text = if (config.encryptionKey.isNotBlank()) "Key configured" else "Key missing",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (hasKey) EmeraldLink else SignalRose
                        )
                    }
                }

                if (state.validationErrors.isNotEmpty()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = SignalRose.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, SignalRose.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = state.validationErrors.joinToString("\n• ", prefix = "• "),
                            style = MaterialTheme.typography.bodySmall,
                            color = SignalRose,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }
            }
        }

        // Local HEV TUN Preview
        item {
            TelemetryCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .clickable { showYamlPreview = !showYamlPreview }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Local HEV TUN Config", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "tun0 · MTU 1500 · ${vpnConfig.localSocksHost}:${vpnConfig.localSocksPort} · UID excluded",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = if (showYamlPreview) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = "Toggle YAML preview",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AnimatedVisibility(visible = showYamlPreview) {
                    CodeBlock(title = "hev-socks5-tunnel.yaml", text = hevYaml)
                }
            }
        }

        // Honest UDP relay requirement card
        item {
            val udpConfirmed = vpnConfig.hevUdpMode == "tcp" && vpnConfig.remoteSupportsHevUdpOverTcp
            val accent = if (udpConfirmed) SignalCyan else AmberPacing
            TelemetryCard(
                borderColor = accent.copy(alpha = 0.35f),
                containerColor = accent.copy(alpha = 0.08f)
            ) {
                Text(
                    text = if (udpConfirmed) {
                        "UDP-over-TCP Enabled (VPS Confirmed)"
                    } else {
                        stringResource(R.string.udp_warning_title)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = accent
                )
                Text(
                    text = if (udpConfirmed) {
                        "HEV is using udp: 'tcp' and you confirmed the remote VPS supports the required UDP-over-TCP relay protocol."
                    } else {
                        stringResource(R.string.udp_warning_body)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun ReadinessRow(title: String, subtitle: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (ok) EmeraldLink else AmberPacing)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            text = if (ok) "OK" else "PENDING",
            style = MaterialTheme.typography.labelSmall,
            color = if (ok) EmeraldLink else AmberPacing
        )
    }
}

@Composable
private fun SignalPulseOrb(accent: Color, active: Boolean) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (active) 1800 else 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseProgress"
    )

    Box(
        modifier = Modifier.size(64.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val maxR = size.minDimension / 2f
            drawCircle(
                color = accent.copy(alpha = (1f - progress) * (if (active) 0.55f else 0.25f)),
                radius = maxR * (0.45f + 0.55f * progress),
                style = Stroke(width = 2.dp.toPx())
            )
            drawCircle(
                color = accent.copy(alpha = 0.16f),
                radius = maxR * 0.62f
            )
            drawCircle(
                color = accent,
                radius = maxR * 0.62f,
                style = Stroke(width = 1.5.dp.toPx())
            )
        }
        Icon(
            imageVector = Icons.Filled.Shield,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(26.dp)
        )
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}

private fun formatRate(bps: Long?): String =
    bps?.let { "${formatBytes(it)}/s" } ?: "—"

private fun formatDuration(totalSeconds: Long): String {
    val h = totalSeconds / 3600L
    val m = (totalSeconds % 3600L) / 60L
    val s = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}
