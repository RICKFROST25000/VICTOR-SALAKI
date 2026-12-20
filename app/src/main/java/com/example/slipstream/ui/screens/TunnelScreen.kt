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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import com.example.slipstream.core.config.ResolverMode
import com.example.slipstream.core.config.SlipstreamConfigRules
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

@Composable
fun TunnelScreen(
    state: MainUiState,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onRefreshReadiness: () -> Unit,
    onOpenConfigTab: () -> Unit,
    onOpenCodecTab: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showYamlPreview by rememberSaveable { mutableStateOf(false) }
    var showNativeDetails by rememberSaveable { mutableStateOf(false) }

    val profile = state.clientProfile
    val statusAccent = when (state.vpnStatus) {
        VpnStatus.CONNECTED -> EmeraldLink
        VpnStatus.CONNECTING -> SignalCyan
        VpnStatus.ERROR -> SignalRose
        VpnStatus.DISCONNECTED -> if (state.readiness?.allReady == true) SignalCyan else AmberPacing
    }
    val statusLabel = when (state.vpnStatus) {
        VpnStatus.CONNECTED -> "TUNNEL ACTIVE"
        VpnStatus.CONNECTING -> "STARTING"
        VpnStatus.ERROR -> "ATTENTION"
        VpnStatus.DISCONNECTED -> if (state.readiness?.allReady == true) "READY" else "SETUP NEEDED"
    }

    val hevYaml = runCatching {
        HevConfigWriter.buildYaml(
            HevVpnConfig(
                localSocksPort = profile.tcpListenPort,
                username = profile.socksUsername,
                password = profile.socksPassword,
                udpMode = profile.hevUdpMode
            )
        )
    }.getOrElse { "# Config validation error: ${it.message}" }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // Hero Banner with generated artwork and animated signal pulse ring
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
                                        ObsidianBg.copy(alpha = 0.90f)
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
                                text = "ALPN ${SlipstreamConfigRules.CLIENT_ALPN}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            SignalPulseOrb(
                                accent = statusAccent,
                                active = state.vpnStatus == VpnStatus.CONNECTED ||
                                    state.vpnStatus == VpnStatus.CONNECTING
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "HEV + Slipstream",
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = profile.domain.ifBlank { "No domain configured" },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                                    color = SignalCyan
                                )
                                Text(
                                    text = state.vpnMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (state.vpnStatus == VpnStatus.CONNECTED) {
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
                            } else {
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

        // Core Telemetry Strip
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricChip(
                    label = "CLIENT MTU",
                    value = state.computedClientMtu?.let { "${it} B" } ?: "—",
                    accent = SignalCyan,
                    modifier = Modifier.weight(1f)
                )
                MetricChip(
                    label = "LOCAL SOCKS",
                    value = ":${profile.tcpListenPort}",
                    accent = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                val vec = state.vectorSummary
                MetricChip(
                    label = "VECTORS",
                    value = if (vec != null) "${vec.passed}/${vec.total}" else "—",
                    accent = if (vec != null && vec.failed == 0) EmeraldLink else AmberPacing,
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onOpenCodecTab() }
                )
            }
        }

        // Runtime Readiness Checklist (Honest hardware/JNI checks)
        item {
            val readiness = state.readiness
            TelemetryCard(
                borderColor = if (readiness?.hevLibraryLoaded == false) AmberPacing.copy(alpha = 0.45f) else BorderSubtle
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
                            imageVector = if (readiness?.allReady == true) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                            contentDescription = null,
                            tint = if (readiness?.allReady == true) EmeraldLink else AmberPacing,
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

                ReadinessRow(
                    title = "HEV native library",
                    subtitle = if (readiness?.hevLibraryLoaded == true) "Loaded (hev.htproxy.TProxyService)" else "Missing libhev-socks5-tunnel.so",
                    ok = readiness?.hevLibraryLoaded == true
                )
                ReadinessRow(
                    title = "Local Slipstream listener",
                    subtitle = if (readiness?.localListenerReachable == true) {
                        "Listening on 127.0.0.1:${profile.tcpListenPort}"
                    } else {
                        "No process on 127.0.0.1:${profile.tcpListenPort}"
                    },
                    ok = readiness?.localListenerReachable == true
                )
                ReadinessRow(
                    title = "Android VpnService consent",
                    subtitle = if (readiness?.vpnPermissionGranted == true) "Granted" else "Will prompt on Connect",
                    ok = readiness?.vpnPermissionGranted == true
                )

                if (readiness?.hevLibraryLoaded == false) {
                    HorizontalDivider(color = BorderSubtle)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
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

        // Active Profile & Resolvers Summary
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
                        Text("Routing Profile", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "Edit",
                        style = MaterialTheme.typography.labelLarge,
                        color = SignalCyan,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.small)
                            .clickable { onOpenConfigTab() }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("edit_profile_link")
                    )
                }

                profile.resolvers.forEachIndexed { idx, res ->
                    val effectiveCc = profile.congestionControl.cliValue ?: res.mode.defaultCongestionControl
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Path $idx  ·  ${res.formatCliArg()}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${res.mode.name.lowercase()} · cc=$effectiveCc",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(
                            label = if (res.mode == ResolverMode.AUTHORITATIVE) "AUTH" else "REC",
                            accent = if (res.mode == ResolverMode.AUTHORITATIVE) EmeraldLink else SignalCyan
                        )
                    }
                }

                HorizontalDivider(color = BorderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Keep-alive: ${profile.keepAliveIntervalMs} ms",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (state.pinnedCertInfo != null) EmeraldLink else AmberPacing
                        )
                        Text(
                            text = if (state.pinnedCertInfo != null) "Leaf pinned" else "No cert pin",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.pinnedCertInfo != null) EmeraldLink else AmberPacing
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

        // HEV YAML Config Preview
        item {
            TelemetryCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable { showYamlPreview = !showYamlPreview }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("HEV TUN Configuration", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "tun0 · MTU 1500 · udp='${profile.hevUdpMode}' · excludes self UID",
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

        // UDP-over-TCP requirement note from README-HEV-INTEGRATION.md
        item {
            TelemetryCard(
                borderColor = AmberPacing.copy(alpha = 0.30f),
                containerColor = Color(0xFF1A160D)
            ) {
                Text(
                    text = stringResource(R.string.udp_warning_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = AmberPacing
                )
                Text(
                    text = stringResource(R.string.udp_warning_body),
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
