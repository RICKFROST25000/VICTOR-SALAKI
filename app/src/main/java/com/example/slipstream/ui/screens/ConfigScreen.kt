package com.example.slipstream.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.SwapHoriz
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
import com.example.slipstream.core.config.CongestionControlOption
import com.example.slipstream.core.config.ResolverMode
import com.example.slipstream.core.config.Sip003Parser
import com.example.slipstream.core.config.SlipstreamConfigRules
import com.example.slipstream.ui.AppStateViewModel
import com.example.slipstream.ui.MainUiState
import com.example.slipstream.ui.components.CodeBlock
import com.example.slipstream.ui.components.CompactOutlineAction
import com.example.slipstream.ui.components.SectionHeader
import com.example.slipstream.ui.components.StatusPill
import com.example.slipstream.ui.components.TelemetryCard
import com.example.slipstream.ui.theme.AmberPacing
import com.example.slipstream.ui.theme.BorderSubtle
import com.example.slipstream.ui.theme.EmeraldLink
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
    val tabs = listOf("VPS Client", "Local VPN", "SIP003")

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
                    modifier = Modifier.testTag("config_tab_${index}")
                ) {
                    Text(title, maxLines = 1)
                }
            }
        }

        when (selectedTab) {
            0 -> VpsClientConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
            1 -> LocalVpnConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
            else -> Sip003ConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun VpsClientConfigTab(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val profile = state.clientProfile
    val vpnConfig = state.localVpnConfig
    var newResolverText by rememberSaveable { mutableStateOf("") }
    var newResolverMode by rememberSaveable { mutableStateOf(ResolverMode.RECURSIVE) }
    var resolverError by remember { mutableStateOf<String?>(null) }

    // Zero-permission SAF document picker for PEM certificate
    val certPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importCertFromUri(uri)
    }

    val cliPreview = remember(profile, vpnConfig) {
        SlipstreamConfigRules.buildClientCliCommand(profile, vpnConfig)
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            TelemetryCard {
                SectionHeader(
                    "Remote VPS Tunnel Profile",
                    "DNS-tunnel endpoint connecting to your remote Slipstream server"
                )
                OutlinedTextField(
                    value = profile.profileName,
                    onValueChange = { raw -> viewModel.updateClientProfile { it.copy(profileName = raw) } },
                    label = { Text("Profile Name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("profile_name_input")
                )
                OutlinedTextField(
                    value = profile.domain,
                    onValueChange = { raw -> viewModel.updateClientProfile { it.copy(domain = raw) } },
                    label = { Text("Tunnel Domain (--domain)") },
                    supportingText = {
                        val mtuText = state.computedClientMtu?.let { "Computed MTU: $it bytes" } ?: "Invalid domain"
                        Text(mtuText, style = MaterialTheme.typography.labelSmall)
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("domain_input")
                )
                OutlinedTextField(
                    value = profile.keepAliveIntervalMs.toString(),
                    onValueChange = { raw ->
                        val ms = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                        viewModel.updateClientProfile { it.copy(keepAliveIntervalMs = ms.coerceAtMost(65535)) }
                    },
                    label = { Text("Keep-alive interval ms (--keep-alive-interval)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Resolvers CRUD (with IPv4/IPv6 + @MTU override + duplicate rejection)
        item {
            TelemetryCard {
                SectionHeader(
                    "Resolvers",
                    "Supports IPv4, [IPv6]:port, and optional @mtu override. Path 0 is primary."
                )

                profile.resolvers.forEachIndexed { idx, res ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.background.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, BorderSubtle)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "#$idx  ${res.formatCliArg()}",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily)
                                )
                                Text(
                                    text = if (res.mode == ResolverMode.AUTHORITATIVE) {
                                        "Authoritative (pacing · default bbr)"
                                    } else {
                                        "Recursive (default dcubic)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (res.mode == ResolverMode.AUTHORITATIVE) EmeraldLink else SignalCyan
                                )
                            }
                            if (idx > 0) {
                                IconButton(onClick = { viewModel.moveResolverUp(res.id) }) {
                                    Icon(Icons.Filled.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(18.dp))
                                }
                            }
                            IconButton(onClick = { viewModel.toggleResolverMode(res.id) }) {
                                Icon(Icons.Filled.SwapHoriz, contentDescription = "Toggle mode", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { viewModel.removeResolver(res.id) }) {
                                Icon(Icons.Filled.Delete, contentDescription = "Remove resolver", modifier = Modifier.size(18.dp), tint = SignalRose)
                            }
                        }
                    }
                }

                HorizontalDivider(color = BorderSubtle)

                OutlinedTextField(
                    value = newResolverText,
                    onValueChange = {
                        newResolverText = it
                        resolverError = null
                    },
                    label = { Text("IP:PORT or [IPv6]:PORT@MTU") },
                    placeholder = { Text("9.9.9.9:53@1200") },
                    isError = resolverError != null,
                    supportingText = resolverError?.let { err -> { Text(err) } },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_resolver_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = newResolverMode == ResolverMode.RECURSIVE,
                        onClick = { newResolverMode = ResolverMode.RECURSIVE },
                        label = { Text("Recursive") }
                    )
                    FilterChip(
                        selected = newResolverMode == ResolverMode.AUTHORITATIVE,
                        onClick = { newResolverMode = ResolverMode.AUTHORITATIVE },
                        label = { Text("Authoritative") }
                    )
                    Spacer(modifier = Modifier.weight(1f))
                    Button(
                        onClick = {
                            val err = viewModel.addResolver(newResolverText, newResolverMode)
                            resolverError = err
                            if (err == null) newResolverText = ""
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

        // Congestion Control & Debug Flags
        item {
            TelemetryCard {
                SectionHeader("Congestion & Flags")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CongestionControlOption.entries.forEach { option ->
                        FilterChip(
                            selected = profile.congestionControl == option,
                            onClick = { viewModel.updateCongestionControl(option) },
                            label = { Text(option.label) }
                        )
                    }
                }
                ToggleRow(
                    title = "Enable GSO (--gso)",
                    checked = profile.gsoEnabled,
                    onCheckedChange = { checked -> viewModel.updateClientProfile { it.copy(gsoEnabled = checked) } }
                )
                ToggleRow(
                    title = "Authoritative pacing metrics (--debug-poll)",
                    checked = profile.debugPoll,
                    onCheckedChange = { checked -> viewModel.updateClientProfile { it.copy(debugPoll = checked) } }
                )
                ToggleRow(
                    title = "Stream lifecycle logs (--debug-streams)",
                    checked = profile.debugStreams,
                    onCheckedChange = { checked -> viewModel.updateClientProfile { it.copy(debugStreams = checked) } }
                )
            }
        }

        // Strict Leaf Cert Pinning
        item {
            TelemetryCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        "TLS Leaf Pinning (--cert)",
                        "Single X.509 PEM only; CA bundles rejected",
                        modifier = Modifier.weight(1f)
                    )
                    CompactOutlineAction(
                        text = "Import",
                        onClick = { certPicker.launch(arrayOf("application/x-pem-file", "text/plain", "*/*")) },
                        modifier = Modifier.testTag("import_cert_button")
                    )
                }

                OutlinedTextField(
                    value = profile.certPemContent,
                    onValueChange = { viewModel.inspectCertPem(it) },
                    label = { Text("Paste remote VPS leaf PEM certificate") },
                    minLines = 3,
                    maxLines = 6,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    isError = state.certError != null,
                    modifier = Modifier.fillMaxWidth()
                )

                state.certError?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = SignalRose)
                }

                state.pinnedCertInfo?.let { info ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = EmeraldLink.copy(alpha = 0.08f),
                        border = BorderStroke(1.dp, EmeraldLink.copy(alpha = 0.35f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Filled.FileOpen, contentDescription = null, tint = EmeraldLink, modifier = Modifier.size(16.dp))
                                Text(
                                    "Valid Leaf Certificate (${info.algorithm}, ${info.derSizeBytes}B DER)",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = EmeraldLink
                                )
                            }
                            Text("Subject: ${info.subject}", style = MaterialTheme.typography.bodySmall)
                            Text("Valid: ${info.notBefore} → ${info.notAfter}", style = MaterialTheme.typography.bodySmall)
                            Text(
                                "SHA-256: ${info.sha256Fingerprint}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = SignalCyan
                            )
                        }
                    }
                }
            }
        }

        item {
            CodeBlock(title = "slipstream-client CLI", text = cliPreview)
        }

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
                    localSocksPort = vpnConfig.localTcpPort,
                    username = vpnConfig.socksUsername,
                    password = vpnConfig.socksPassword,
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
                    "Local Loopback Bridge",
                    "HEV connects locally to slipstream-client's raw TCP forwarder"
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = vpnConfig.localTcpHost,
                        onValueChange = { raw -> viewModel.updateLocalVpnConfig { it.copy(localTcpHost = raw) } },
                        label = { Text("Loopback Host") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1.3f)
                            .testTag("local_host_input")
                    )
                    OutlinedTextField(
                        value = vpnConfig.localTcpPort.toString(),
                        onValueChange = { raw ->
                            val port = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                            viewModel.updateLocalVpnConfig { it.copy(localTcpPort = port.coerceAtMost(65535)) }
                        },
                        label = { Text("Port") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .weight(0.7f)
                            .testTag("local_port_input")
                    )
                }
                Text(
                    text = "Slipstream listens strictly on loopback (127.0.0.1) and forwards raw TCP bytes to your remote VPS SOCKS5 service.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            TelemetryCard {
                SectionHeader(
                    "HEV SOCKS5 Tunnel Settings",
                    "Written to hev-socks5-tunnel.yaml (0600) when Android VpnService starts"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = vpnConfig.hevUdpMode == "tcp",
                        onClick = { viewModel.updateLocalVpnConfig { it.copy(hevUdpMode = "tcp") } },
                        label = { Text("UDP over TCP") },
                        modifier = Modifier.testTag("udp_mode_tcp_chip")
                    )
                    FilterChip(
                        selected = vpnConfig.hevUdpMode == "udp",
                        onClick = { viewModel.updateLocalVpnConfig { it.copy(hevUdpMode = "udp") } },
                        label = { Text("UDP native") },
                        modifier = Modifier.testTag("udp_mode_udp_chip")
                    )
                }

                ToggleRow(
                    title = "Remote SOCKS5 supports HEV UDP-over-TCP",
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
                            text = if (vpnConfig.hevUdpMode == "udp") {
                                "Native UDP relay is not carried by Slipstream's TCP-only tunnel. Use udp: 'tcp' with a HEV-compatible SOCKS5 server on your VPS for UDP."
                            } else {
                                "Leave unchecked if your remote VPS SOCKS5 service only handles TCP or standard UDP ASSOCIATE. Only TCP traffic is guaranteed."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = AmberPacing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = vpnConfig.socksUsername,
                    onValueChange = { raw -> viewModel.updateLocalVpnConfig { it.copy(socksUsername = raw) } },
                    label = { Text("Remote SOCKS5 Username (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = vpnConfig.socksPassword,
                    onValueChange = { raw -> viewModel.updateLocalVpnConfig { it.copy(socksPassword = raw) } },
                    label = { Text("Remote SOCKS5 Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            TelemetryCard(borderColor = SignalCyan.copy(alpha = 0.30f)) {
                SectionHeader(
                    "Remote VPS Prerequisite",
                    "Not bundled inside this Android client app"
                )
                Text(
                    text = "Run slipstream-server and your SOCKS5 service on your remote VPS. Point slipstream-server's --target-address at your VPS SOCKS5 listener so this Android client can tunnel device traffic end-to-end.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item {
            CodeBlock(title = "hev-socks5-tunnel.yaml", text = hevYaml)
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun Sip003ConfigTab(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val clientEnv = remember(state.clientProfile, state.localVpnConfig) {
        Sip003Parser.fromClientProfile(state.clientProfile, state.localVpnConfig).toEnvText()
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            TelemetryCard {
                SectionHeader(
                    "Client SS_PLUGIN_OPTIONS Parser",
                    "Supports key=value;key=value with \\;, \\=, \\\\ escapes and bare authoritative"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactOutlineAction("Load Client", onClick = { viewModel.syncSip003FromClient() })
                }
                OutlinedTextField(
                    value = state.sip003Input,
                    onValueChange = { viewModel.parseSip003(it) },
                    label = { Text("SS_PLUGIN_OPTIONS") },
                    minLines = 2,
                    maxLines = 4,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                    isError = state.sip003Error != null,
                    supportingText = state.sip003Error?.let { err -> { Text(err) } },
                    modifier = Modifier.fillMaxWidth()
                )
                if (state.sip003Parsed.isNotEmpty()) {
                    HorizontalDivider(color = BorderSubtle)
                    state.sip003Parsed.forEach { opt ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(label = opt.key, accent = SignalCyan)
                            Text(
                                text = opt.value.ifEmpty { "(flag / empty)" },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFamily),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        item { CodeBlock(title = "Client SIP003 Env", text = clientEnv) }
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
