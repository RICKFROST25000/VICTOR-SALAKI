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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.slipstream.core.config.MasterDnsCompression
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.MasterDnsEncryptionMethod
import com.example.slipstream.core.config.MasterDnsLogLevel
import com.example.slipstream.core.config.ResolverBalancingStrategy
import com.example.slipstream.core.config.VpnProfilePreset
import com.example.slipstream.ui.AppStateViewModel
import com.example.slipstream.ui.MainUiState
import com.example.slipstream.ui.components.CodeBlock
import com.example.slipstream.ui.components.SectionHeader
import com.example.slipstream.ui.components.StatusPill
import com.example.slipstream.ui.components.TelemetryCard
import com.example.slipstream.ui.theme.AmberPacing
import com.example.slipstream.ui.theme.BorderSubtle
import com.example.slipstream.ui.theme.JetBrainsMonoFamily
import com.example.slipstream.ui.theme.SignalCyan
import com.example.slipstream.ui.theme.SignalRose
import com.example.slipstream.vpn.HevConfigWriter
import com.example.slipstream.vpn.HevVpnConfig

@Composable
fun ConfigScreen(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("MasterDnsVPN", "Local VPN")

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(modifier = Modifier.height(4.dp))
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { index, title ->
                SegmentedButton(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = tabs.size),
                    modifier = Modifier.testTag("config_tab_$index")
                ) {
                    Text(title, maxLines = 1)
                }
            }
        }

        when (selectedTab) {
            0 -> MasterDnsConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
            else -> LocalVpnConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun MasterDnsConfigTab(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val config = state.masterDnsConfig
    val vpnConfig = state.localVpnConfig

    var newDomain by rememberSaveable { mutableStateOf("") }
    var domainError by remember { mutableStateOf<String?>(null) }

    var newResolver by rememberSaveable { mutableStateOf("") }
    var resolverError by remember { mutableStateOf<String?>(null) }

    val tomlPreview = remember(config, vpnConfig) {
        MasterDnsConfigRules.buildClientToml(config, vpnConfig, redactSecrets = true)
    }
    val resolversPreview = remember(config) {
        MasterDnsConfigRules.buildResolversTxt(config)
    }
    val cliPreview = remember {
        MasterDnsConfigRules.buildCliPreview(
            configPath = "client_config.toml",
            resolversPath = "client_resolvers.txt"
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            TelemetryCard {
                SectionHeader(
                    "VPN Profile (3 Independent Profiles)",
                    "Switching preserves each profile's saved settings and telemetry"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VpnProfilePreset.entries.forEach { preset ->
                        FilterChip(
                            selected = state.activePreset == preset,
                            onClick = { viewModel.selectPreset(preset) },
                            label = { Text(preset.displayName, maxLines = 1) },
                            modifier = Modifier.testTag("profile_chip_${preset.id}")
                        )
                    }
                }
                Text(
                    text = "Active: ${config.profileName} · Default selection on first launch: High Speed · Initial duplication for all 3 profiles: 4 / 4",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            val neg = state.duplicationNegotiation
            TelemetryCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        "Packet Duplication",
                        "${config.profileName} (client-side only)",
                        modifier = Modifier.weight(1f)
                    )
                    StatusPill(
                        label = if (neg.wasCapped) {
                            "REQ ${neg.requestedNormal}/${neg.requestedSetup} → EFF ${neg.effectiveNormal}/${neg.effectiveSetup}"
                        } else {
                            "${config.packetDuplicationCount}/${config.setupPacketDuplicationCount}"
                        },
                        accent = if (neg.wasCapped) AmberPacing else SignalCyan
                    )
                }

                Text(
                    text = "Requested: ${neg.requestedNormal}/${neg.requestedSetup} · Effective: ${neg.effectiveNormal}/${neg.effectiveSetup} · VPS Max: ${neg.serverMaxNormal ?: "—"}/${neg.serverMaxSetup ?: "—"}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = if (neg.wasCapped) AmberPacing else SignalCyan
                )

                Text(
                    text = "PACKET_DUPLICATION_COUNT: ${config.packetDuplicationCount} (1–10, default 4)",
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = config.packetDuplicationCount.toFloat(),
                    onValueChange = { raw ->
                        val nextNormal = raw.toInt().coerceIn(1, 10)
                        val nextSetup = maxOf(config.setupPacketDuplicationCount, nextNormal).coerceIn(nextNormal, 12)
                        viewModel.updatePacketDuplication(nextNormal, nextSetup)
                    },
                    valueRange = 1f..10f,
                    steps = 8,
                    modifier = Modifier.testTag("packet_dup_slider")
                )

                Text(
                    text = "SETUP_PACKET_DUPLICATION_COUNT: ${config.setupPacketDuplicationCount} (${config.packetDuplicationCount}–12, default 4)",
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = config.setupPacketDuplicationCount.toFloat(),
                    onValueChange = { raw ->
                        val nextSetup = raw.toInt().coerceIn(config.packetDuplicationCount, 12)
                        viewModel.updatePacketDuplication(config.packetDuplicationCount, nextSetup)
                    },
                    valueRange = config.packetDuplicationCount.toFloat()..12f,
                    steps = (12 - config.packetDuplicationCount - 1).coerceAtLeast(0),
                    modifier = Modifier.testTag("setup_dup_slider")
                )

                if (neg.wasCapped) {
                    Text(
                        text = "VPS limit enforced: requested ${neg.requestedNormal}/${neg.requestedSetup}, effective ${neg.effectiveNormal}/${neg.effectiveSetup}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberPacing
                    )
                }

                ToggleRow(
                    title = "Experimental adaptive duplication (monitoring opt-in)",
                    checked = config.adaptiveDuplicationEnabled,
                    onCheckedChange = { viewModel.updateAdaptiveDuplication(it) }
                )

                Text(
                    text = "Distinct from server-side PACKET_BLOCK_CONTROL_DUPLICATION. Adaptive mode never alters persisted profile defaults and only reacts to sustained loss (never latency alone).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            TelemetryCard {
                SectionHeader(
                    "Tunnel Domains",
                    "Matches DOMAINS in upstream client_config.toml"
                )
                config.domains.forEach { domain ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = domain,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily)
                        )
                        IconButton(onClick = { viewModel.removeDomain(domain) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove domain", modifier = Modifier.size(18.dp), tint = SignalRose)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newDomain,
                        onValueChange = {
                            newDomain = it
                            domainError = null
                        },
                        label = { Text("Add tunnel domain") },
                        placeholder = { Text("v.domain.com") },
                        isError = domainError != null,
                        supportingText = domainError?.let { err -> { Text(err) } },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("domain_input")
                    )
                    Button(
                        onClick = {
                            val err = viewModel.addDomain(newDomain)
                            domainError = err
                            if (err == null) newDomain = ""
                        },
                        modifier = Modifier.testTag("add_domain_button")
                    ) {
                        Text("Add")
                    }
                }
            }
        }

        // Encryption (keys masked & never logged)
        item {
            TelemetryCard {
                SectionHeader(
                    "Payload Encryption",
                    "DATA_ENCRYPTION_METHOD & ENCRYPTION_KEY (stored privately, redacted in logs)"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MasterDnsEncryptionMethod.entries.forEach { method ->
                        FilterChip(
                            selected = config.encryptionMethod == method,
                            onClick = { viewModel.updateEncryptionMethod(method) },
                            label = { Text(method.label) }
                        )
                    }
                }
                if (config.encryptionMethod != MasterDnsEncryptionMethod.NONE) {
                    OutlinedTextField(
                        value = config.encryptionKey,
                        onValueChange = { raw -> viewModel.updateMasterDnsConfig { it.copy(encryptionKey = raw) } },
                        label = { Text("ENCRYPTION_KEY") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("encryption_key_input")
                    )
                }
            }
        }

        // DNS Resolvers Pool (`client_resolvers.txt`)
        item {
            TelemetryCard {
                SectionHeader(
                    "DNS Resolvers (client_resolvers.txt)",
                    "One resolver per line (IP or IP:PORT, default port 53)"
                )
                config.resolvers.forEachIndexed { idx, res ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "#$idx  ${res.formatAddress()}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily)
                            )
                            IconButton(onClick = { viewModel.removeResolver(res.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Remove resolver", modifier = Modifier.size(18.dp), tint = SignalRose)
                            }
                        }
                    }
                }

                HorizontalDivider(color = BorderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = newResolver,
                        onValueChange = {
                            newResolver = it
                            resolverError = null
                        },
                        label = { Text("Resolver IP or IP:PORT") },
                        placeholder = { Text("9.9.9.9:53") },
                        isError = resolverError != null,
                        supportingText = resolverError?.let { err -> { Text(err) } },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_resolver_input")
                    )
                    Button(
                        onClick = {
                            val err = viewModel.addResolver(newResolver)
                            resolverError = err
                            if (err == null) newResolver = ""
                        },
                        modifier = Modifier.testTag("add_resolver_button")
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Add")
                    }
                }
            }
        }

        // Compression, Balancing & Log Level
        item {
            TelemetryCard {
                SectionHeader("Compression & Balancing", "Upstream client_config.toml parameters")
                Text("Upload Compression", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MasterDnsCompression.entries.forEach { comp ->
                        FilterChip(
                            selected = config.uploadCompression == comp,
                            onClick = { viewModel.updateUploadCompression(comp) },
                            label = { Text(comp.label) }
                        )
                    }
                }
                Text("Download Compression", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MasterDnsCompression.entries.forEach { comp ->
                        FilterChip(
                            selected = config.downloadCompression == comp,
                            onClick = { viewModel.updateDownloadCompression(comp) },
                            label = { Text(comp.label) }
                        )
                    }
                }
                Text("Resolver Balancing Strategy", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ResolverBalancingStrategy.entries.forEach { strat ->
                        FilterChip(
                            selected = config.resolverBalancingStrategy == strat,
                            onClick = { viewModel.updateBalancingStrategy(strat) },
                            label = { Text(strat.label) }
                        )
                    }
                }
                Text("Log Level", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MasterDnsLogLevel.entries.forEach { lvl ->
                        FilterChip(
                            selected = config.logLevel == lvl,
                            onClick = { viewModel.updateLogLevel(lvl) },
                            label = { Text(lvl.tomlValue) }
                        )
                    }
                }
                ToggleRow(
                    title = "Auto-reconnect on Wi-Fi ↔ Mobile change",
                    checked = config.autoReconnectOnNetworkChange,
                    onCheckedChange = { checked ->
                        viewModel.updateMasterDnsConfig { it.copy(autoReconnectOnNetworkChange = checked) }
                    }
                )
            }
        }

        item { CodeBlock(title = "client_config.toml (secrets redacted)", text = tomlPreview) }
        item { CodeBlock(title = "client_resolvers.txt", text = resolversPreview.ifBlank { "(empty)" }) }
        item { CodeBlock(title = "CLI Invocation", text = cliPreview) }
        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun LocalVpnConfigTab(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val vpnConfig = state.localVpnConfig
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
        }.getOrElse { "# Validation error: ${it.message}" }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            TelemetryCard {
                SectionHeader(
                    "Local SOCKS5 Bridge",
                    "Matches MasterDnsVPN LISTEN_IP / LISTEN_PORT and HEV socks5 target"
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = vpnConfig.localSocksHost,
                        onValueChange = { raw -> viewModel.updateLocalVpnConfig { it.copy(localSocksHost = raw) } },
                        label = { Text("LISTEN_IP") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1.3f)
                            .testTag("local_host_input")
                    )
                    OutlinedTextField(
                        value = vpnConfig.localSocksPort.toString(),
                        onValueChange = { raw ->
                            val port = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                            viewModel.updateLocalVpnConfig { it.copy(localSocksPort = port.coerceAtMost(65535)) }
                        },
                        label = { Text("LISTEN_PORT") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .weight(0.7f)
                            .testTag("local_port_input")
                    )
                }
                Text(
                    text = "Default endpoint is 127.0.0.1:18000. Upstream DNS sockets opened by MasterDnsVPN are excluded from tun0 via addDisallowedApplication(packageName).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            TelemetryCard {
                SectionHeader(
                    "HEV SOCKS5 Tunnel Settings",
                    "Written privately (0600) when Android VpnService starts"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = vpnConfig.hevUdpMode == "tcp",
                        onClick = { viewModel.updateLocalVpnConfig { it.copy(hevUdpMode = "tcp") } },
                        label = { Text("udp: 'tcp'") },
                        modifier = Modifier.testTag("udp_mode_tcp_chip")
                    )
                    FilterChip(
                        selected = vpnConfig.hevUdpMode == "udp",
                        onClick = { viewModel.updateLocalVpnConfig { it.copy(hevUdpMode = "udp") } },
                        label = { Text("udp: 'udp'") },
                        modifier = Modifier.testTag("udp_mode_udp_chip")
                    )
                }

                ToggleRow(
                    title = "VPS supports HEV UDP-over-TCP relay",
                    checked = vpnConfig.remoteSupportsHevUdpOverTcp,
                    onCheckedChange = { checked ->
                        viewModel.updateLocalVpnConfig { it.copy(remoteSupportsHevUdpOverTcp = checked) }
                    }
                )

                if (!vpnConfig.remoteSupportsHevUdpOverTcp || vpnConfig.hevUdpMode == "udp") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = AmberPacing.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, AmberPacing.copy(alpha = 0.35f))
                    ) {
                        Text(
                            text = "Test UDP separately. Do not assume UDP-over-TCP compatibility without verifying the relay protocol on your remote VPS.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberPacing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }

                HorizontalDivider(color = BorderSubtle)

                ToggleRow(
                    title = "Enable SOCKS5 Auth (SOCKS5_AUTH)",
                    checked = vpnConfig.socksAuthEnabled,
                    onCheckedChange = { checked ->
                        viewModel.updateLocalVpnConfig { it.copy(socksAuthEnabled = checked) }
                    }
                )
                if (vpnConfig.socksAuthEnabled) {
                    OutlinedTextField(
                        value = vpnConfig.socksUsername,
                        onValueChange = { raw -> viewModel.updateLocalVpnConfig { it.copy(socksUsername = raw) } },
                        label = { Text("SOCKS5_USER") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = vpnConfig.socksPassword,
                        onValueChange = { raw -> viewModel.updateLocalVpnConfig { it.copy(socksPassword = raw) } },
                        label = { Text("SOCKS5_PASS") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item {
            TelemetryCard(borderColor = SignalCyan.copy(alpha = 0.30f)) {
                SectionHeader("Remote VPS Requirement", "Not bundled in this Android client")
                Text(
                    text = "Run the matching MasterDnsVPN server on your remote VPS with the same DOMAINS, DATA_ENCRYPTION_METHOD, and ENCRYPTION_KEY.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item { CodeBlock(title = "hev-socks5-tunnel.yaml", text = hevYaml) }
        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
