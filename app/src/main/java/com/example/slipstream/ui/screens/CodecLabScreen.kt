package com.example.slipstream.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.slipstream.core.dns.Base32Codec
import com.example.slipstream.core.dns.DecodeQueryResult
import com.example.slipstream.core.dns.DnsConstants
import com.example.slipstream.core.dns.DnsNameCodec
import com.example.slipstream.core.dns.DnsQuestion
import com.example.slipstream.core.dns.DnsWireCodec
import com.example.slipstream.core.dns.Dotifier
import com.example.slipstream.core.dns.QueryParams
import com.example.slipstream.core.dns.ResponseParams
import com.example.slipstream.core.dns.hexToByteArrayOrNull
import com.example.slipstream.core.dns.toHexUpper
import com.example.slipstream.ui.AppStateViewModel
import com.example.slipstream.ui.MainUiState
import com.example.slipstream.ui.components.CodeBlock
import com.example.slipstream.ui.components.MetricChip
import com.example.slipstream.ui.components.SectionHeader
import com.example.slipstream.ui.components.StatusPill
import com.example.slipstream.ui.components.TelemetryCard
import com.example.slipstream.ui.theme.AmberPacing
import com.example.slipstream.ui.theme.BorderSubtle
import com.example.slipstream.ui.theme.EmeraldLink
import com.example.slipstream.ui.theme.JetBrainsMonoFamily
import com.example.slipstream.ui.theme.SignalCyan
import com.example.slipstream.ui.theme.SignalRose

@Composable
fun CodecLabScreen(
    state: MainUiState,
    viewModel: AppStateViewModel,
    modifier: Modifier = Modifier
) {
    val domain = state.masterDnsConfig.domains.firstOrNull().orEmpty().trim().trimEnd('.').ifEmpty { "v.example.com" }
    val queryId = state.codecQueryId.toIntOrNull()?.coerceIn(0, 65535) ?: 0x1234
    val payloadBytes = remember(state.codecInput, state.codecIsHex) {
        if (state.codecIsHex) {
            state.codecInput.hexToByteArrayOrNull()
        } else {
            state.codecInput.toByteArray(Charsets.UTF_8)
        }
    }

    val encoded = remember(payloadBytes, domain, queryId) {
        if (payloadBytes == null) null else runCatching {
            val base32 = Base32Codec.encode(payloadBytes)
            val dotted = Dotifier.dotify(base32)
            val qname = DnsNameCodec.buildTunnelQname(payloadBytes, domain)
            val queryPacket = DnsWireCodec.encodeQuery(QueryParams(id = queryId, qname = qname))
            val decoded = DnsWireCodec.decodeQuery(queryPacket, domain)
            val q = DnsQuestion(qname, DnsConstants.RR_TXT, DnsConstants.CLASS_IN)
            val respOk = DnsWireCodec.encodeResponse(
                ResponseParams(id = queryId, rd = true, cd = false, question = q, payload = payloadBytes)
            )
            EncodedBundle(
                base32 = base32,
                dotted = dotted,
                qname = qname,
                queryPacket = queryPacket,
                respOk = respOk,
                roundTripOk = decoded is DecodeQueryResult.Success &&
                    decoded.query.payload.contentEquals(payloadBytes)
            )
        }.getOrNull()
    }

    var selectedResolverIndex by rememberSaveable { mutableStateOf(0) }
    val resolvers = state.masterDnsConfig.resolvers
    val safeResolver = resolvers.getOrNull(selectedResolverIndex.coerceIn(0, (resolvers.size - 1).coerceAtLeast(0)))

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        // Interactive DNS Tunnel Codec Lab
        item {
            TelemetryCard {
                SectionHeader(
                    "DNS Wire Codec Lab",
                    "RFC 4648 Base32 · 57-char dotifier · EDNS0 OPT (1232B)"
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !state.codecIsHex,
                        onClick = { viewModel.updateCodecInput(state.codecInput, false, state.codecQueryId) },
                        label = { Text("UTF-8 Text") }
                    )
                    FilterChip(
                        selected = state.codecIsHex,
                        onClick = { viewModel.updateCodecInput(state.codecInput, true, state.codecQueryId) },
                        label = { Text("Hex Bytes") }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = state.codecInput,
                        onValueChange = { viewModel.updateCodecInput(it, state.codecIsHex, state.codecQueryId) },
                        label = { Text(if (state.codecIsHex) "Payload Hex" else "Payload Text") },
                        isError = payloadBytes == null,
                        singleLine = true,
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("codec_payload_input")
                    )
                    OutlinedTextField(
                        value = state.codecQueryId,
                        onValueChange = { raw ->
                            viewModel.updateCodecInput(state.codecInput, state.codecIsHex, raw.filter { it.isDigit() }.take(5))
                        },
                        label = { Text("ID") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(0.6f)
                    )
                }

                if (encoded != null && payloadBytes != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricChip(
                            label = "PAYLOAD",
                            value = "${payloadBytes.size}B",
                            accent = SignalCyan,
                            modifier = Modifier.weight(1f)
                        )
                        MetricChip(
                            label = "QUERY",
                            value = "${encoded.queryPacket.size}B",
                            accent = if (encoded.queryPacket.size <= DnsConstants.MAX_DNS_QUERY_SIZE) EmeraldLink else SignalRose,
                            modifier = Modifier.weight(1f)
                        )
                        MetricChip(
                            label = "RESP TXT",
                            value = "${encoded.respOk.size}B",
                            accent = EmeraldLink,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatusPill(
                            label = if (encoded.roundTripOk) "ROUND-TRIP OK" else "DECODE ERR",
                            accent = if (encoded.roundTripOk) EmeraldLink else SignalRose
                        )
                        Text(
                            text = "Suffix: .$domain.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    CodeBlock(title = "QNAME", text = encoded.qname)
                    CodeBlock(
                        title = "Query Wire Hex (${encoded.queryPacket.size}B)",
                        text = encoded.queryPacket.toHexUpper().chunked(2).joinToString(" ")
                    )
                } else {
                    Text(
                        text = "Invalid hex or QNAME exceeds DNS 253-character / 63-byte label limits.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SignalRose
                    )
                }
            }
        }

        // Real Live UDP DNS Probe
        item {
            TelemetryCard {
                SectionHeader(
                    "Live UDP DNS Probe",
                    "Sends a real DNS TXT query via DatagramSocket"
                )
                if (resolvers.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        resolvers.take(3).forEachIndexed { idx, res ->
                            FilterChip(
                                selected = idx == selectedResolverIndex,
                                onClick = { selectedResolverIndex = idx },
                                label = { Text(res.formatAddress()) }
                            )
                        }
                    }
                }
                Button(
                    onClick = {
                        if (safeResolver != null && payloadBytes != null) {
                            viewModel.sendLiveProbe(safeResolver, payloadBytes)
                        }
                    },
                    enabled = !state.probeRunning && safeResolver != null && payloadBytes != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("send_udp_probe_button")
                ) {
                    if (state.probeRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("Send TXT Probe to ${safeResolver?.formatAddress() ?: "No Resolver"}")
                    }
                }

                state.lastProbeResult?.let { probe ->
                    HorizontalDivider(color = BorderSubtle)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            label = probe.rcodeLabel,
                            accent = when {
                                probe.error != null -> SignalRose
                                probe.rcodeLabel == "OK" -> EmeraldLink
                                else -> AmberPacing
                            }
                        )
                        Text(
                            text = "%.1f ms · %dB tx".format(probe.rttMs, probe.queryBytes) +
                                (probe.responseBytes?.let { " / ${it}B rx" } ?: ""),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    probe.error?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = SignalRose)
                    }
                    probe.decodedPayloadHex?.let { hex ->
                        CodeBlock(
                            title = "Decoded TXT Payload",
                            text = probe.decodedPayloadText?.let { "$it\n(hex: $hex)" } ?: hex
                        )
                    }
                    probe.responseHex?.let { rHex ->
                        CodeBlock(
                            title = "Response Wire Hex",
                            text = rHex.chunked(2).joinToString(" ")
                        )
                    }
                }
            }
        }

        // Golden Vector Verification Suite (fixtures/vectors/dns-vectors.json)
        item {
            val summary = state.vectorSummary
            TelemetryCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SectionHeader(
                        title = "Golden Vector Suite",
                        subtitle = if (summary != null) {
                            "schema v${summary.schemaVersion} · ${summary.passed}/${summary.total} exact matches"
                        } else {
                            "fixtures/vectors/dns-vectors.json"
                        },
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { viewModel.runGoldenVectors() },
                        enabled = !state.runningVectors,
                        modifier = Modifier.testTag("verify_vectors_button")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Run")
                    }
                }
            }
        }

        state.vectorSummary?.let { summary ->
            items(summary.results, key = { it.name }) { vec ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, if (vec.passed) BorderSubtle else SignalRose.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (vec.passed) Icons.Filled.CheckCircle else Icons.Filled.Error,
                            contentDescription = if (vec.passed) "Passed" else "Failed",
                            tint = if (vec.passed) EmeraldLink else SignalRose,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = vec.name,
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFamily)
                            )
                            Text(
                                text = vec.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(label = vec.mode.uppercase(), accent = if (vec.passed) SignalCyan else SignalRose)
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(12.dp)) }
    }
}

private data class EncodedBundle(
    val base32: String,
    val dotted: String,
    val qname: String,
    val queryPacket: ByteArray,
    val respOk: ByteArray,
    val roundTripOk: Boolean
)
