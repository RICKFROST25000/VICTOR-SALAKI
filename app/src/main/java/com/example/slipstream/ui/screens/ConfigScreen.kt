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
import androidx.compose.material.icons.filled.Key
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
import com.example.slipstream.ui.theme.BorderSubtle
import com.example.slipstream.ui.theme.EmeraldLink
import com.example.slipstream.ui.theme.JetBrainsMonoFamily
import com.example.slipstream.ui.theme.SignalCyan
import com.example.slipstream.ui.theme.SignalRose

@Composable
fun ConfigScreen(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Client", "Server", "SIP003")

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
                    modifier = Modifier.testTag("config_tab_${title.lowercase()}")
                ) {
                    Text(title)
                }
            }
        }

        when (selectedTab) {
            0 -> ClientConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
            1 -> ServerConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
            else -> Sip003ConfigTab(state = state, viewModel = viewModel, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun ClientConfigTab(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val profile = state.clientProfile
    var newResolverText by rememberSaveable { mutableStateOf("") }
    var newResolverMode by rememberSaveable { mutableStateOf(ResolverMode.RECURSIVE) }
    var resolverError by remember { mutableStateOf<String?>(null) }

    // Zero-permission SAF document picker for PEM certificate
    val certPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importCertFromUri(uri)
    }

    val cliPreview = remember(profile) { SlipstreamConfigRules.buildClientCliCommand(profile) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            TelemetryCard {
                SectionHeader("Tunnel Endpoint", "Client MTU updates live from domain length")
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = profile.tcpListenHost,
                        onValueChange = { raw -> viewModel.updateClientProfile { it.copy(tcpListenHost = raw) } },
                        label = { Text("Listen Host") },
                        singleLine = true,
                        modifier = Modifier.weight(1.3f)
                    )
                    OutlinedTextField(
                        value = profile.tcpListenPort.toString(),
                        onValueChange = { raw ->
                            val port = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                            viewModel.updateClientProfile { it.copy(tcpListenPort = port.coerceAtMost(65535)) }
                        },
                        label = { Text("Port") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(0.7f)
                    )
                }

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
                                    text = if (res.mode == ResolverMode.AUTHORITATIVE) "Authoritative (pacing · default bbr)" else "Recursive (default dcubic)",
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
                    label = { Text("Paste PEM certificate") },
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
                                Text("Valid Leaf Certificate (${info.algorithm}, ${info.derSizeBytes}B DER)", style = MaterialTheme.typography.labelLarge, color = EmeraldLink)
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

        // HEV SOCKS5 Options
        item {
            TelemetryCard {
                SectionHeader("HEV SOCKS5 Tunnel", "Passed to libhev-socks5-tunnel on VPN start")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = profile.hevUdpMode == "tcp",
                        onClick = { viewModel.updateClientProfile { it.copy(hevUdpMode = "tcp") } },
                        label = { Text("UDP over TCP") }
                    )
                    FilterChip(
                        selected = profile.hevUdpMode == "udp",
                        onClick = { viewModel.updateClientProfile { it.copy(hevUdpMode = "udp") } },
                        label = { Text("UDP native") }
                    )
                }
                OutlinedTextField(
                    value = profile.socksUsername,
                    onValueChange = { raw -> viewModel.updateClientProfile { it.copy(socksUsername = raw) } },
                    label = { Text("SOCKS5 Username (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = profile.socksPassword,
                    onValueChange = { raw -> viewModel.updateClientProfile { it.copy(socksPassword = raw) } },
                    label = { Text("SOCKS5 Password") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            CodeBlock(title = "slipstream-client CLI", text = cliPreview)
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

@Composable
private fun ServerConfigTab(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val profile = state.serverProfile
    var newDomain by rememberSaveable { mutableStateOf("") }
    var domainError by remember { mutableStateOf<String?>(null) }
    val cliPreview = remember(profile) { SlipstreamConfigRules.buildServerCliCommand(profile) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            TelemetryCard {
                SectionHeader("Authoritative Domains", "Longest matching suffix wins on multi-domain servers")
                profile.domains.forEach { d ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = d,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = JetBrainsMonoFamily)
                        )
                        IconButton(onClick = { viewModel.removeServerDomain(d) }) {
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
                        label = { Text("Add domain") },
                        isError = domainError != null,
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        val err = viewModel.addServerDomain(newDomain)
                        domainError = err
                        if (err == null) newDomain = ""
                    }) {
                        Text("Add")
                    }
                }
            }
        }

        item {
            TelemetryCard {
                SectionHeader("Listeners & Limits", "Server QUIC MTU fixed at 900B")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = profile.dnsListenHost,
                        onValueChange = { raw -> viewModel.updateServerProfile { it.copy(dnsListenHost = raw) } },
                        label = { Text("DNS Host") },
                        singleLine = true,
                        modifier = Modifier.weight(1.3f)
                    )
                    OutlinedTextField(
                        value = profile.dnsListenPort.toString(),
                        onValueChange = { raw ->
                            val port = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                            viewModel.updateServerProfile { it.copy(dnsListenPort = port.coerceAtMost(65535)) }
                        },
                        label = { Text("Port") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(0.7f)
                    )
                }
                OutlinedTextField(
                    value = profile.targetAddress,
                    onValueChange = { raw -> viewModel.updateServerProfile { it.copy(targetAddress = raw) } },
                    label = { Text("Target Address (--target-address)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = profile.fallbackAddress,
                    onValueChange = { raw -> viewModel.updateServerProfile { it.copy(fallbackAddress = raw) } },
                    label = { Text("UDP Fallback (optional --fallback)") },
                    placeholder = { Text("127.0.0.1:443") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = profile.maxConnections.toString(),
                        onValueChange = { raw ->
                            val count = raw.filter { it.isDigit() }.toIntOrNull() ?: 1
                            viewModel.updateServerProfile { it.copy(maxConnections = count.coerceAtLeast(1)) }
                        },
                        label = { Text("Max Conns") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = profile.idleTimeoutSeconds.toString(),
                        onValueChange = { raw ->
                            val sec = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                            viewModel.updateServerProfile { it.copy(idleTimeoutSeconds = sec) }
                        },
                        label = { Text("Idle Timeout (s)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        item {
            TelemetryCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        "Stateless Reset Seed",
                        "32 hex chars (16 bytes) via SecureRandom",
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { viewModel.generateResetSeedHex() },
                        modifier = Modifier.testTag("generate_reset_seed_button")
                    ) {
                        Icon(Icons.Filled.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Generate")
                    }
                }
                if (profile.resetSeedHex.isNotBlank()) {
                    CodeBlock(title = "reset-seed", text = profile.resetSeedHex)
                }
            }
        }

        item {
            CodeBlock(title = "slipstream-server CLI", text = cliPreview)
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
    val clientEnv = remember(state.clientProfile) { Sip003Parser.fromClientProfile(state.clientProfile).toEnvText() }
    val serverEnv = remember(state.serverProfile) { Sip003Parser.fromServerProfile(state.serverProfile).toEnvText() }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            TelemetryCard {
                SectionHeader(
                    "SS_PLUGIN_OPTIONS Parser",
                    "Supports key=value;key=value with \\;, \\=, \\\\ escapes and bare authoritative"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactOutlineAction("Load Client", onClick = { viewModel.syncSip003FromClient() })
                    CompactOutlineAction("Load Server", onClick = { viewModel.syncSip003FromServer() })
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
        item { CodeBlock(title = "Server SIP003 Env", text = serverEnv) }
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
