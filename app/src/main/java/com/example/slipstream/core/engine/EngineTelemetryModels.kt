package com.example.slipstream.core.engine

import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.TunnelErrorCode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Persisted telemetry snapshot for the single **High Speed** profile.
 * Values are populated only from structured engine JSON IPC events (never scraped from text logs).
 */
@Serializable
data class ProfileTelemetrySnapshot(
    val profileId: String = "high_speed",
    val connectionStatus: String = "DISCONNECTED",
    val uptimeSeconds: Long = 0L,
    val avgLatencyMs: Double? = null,
    val p50LatencyMs: Double? = null,
    val p95LatencyMs: Double? = null,
    val successfulResolverCount: Int = 0,
    val totalResolverCount: Int = 0,
    val resolverPacketLossRatio: Double? = null,
    val uploadBps: Long = 0L,
    val downloadBps: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val totalDownloadBytes: Long = 0L,
    val originalPackets: Long = 0L,
    val transmittedCopies: Long = 0L,
    val retransmissions: Long = 0L,
    val reconnectionCount: Int = 0,
    val lastSuccessfulConnectionMs: Long? = null,
    val lastNetworkRecoveryMs: Long? = null,
    val lastNetworkRecoveryReason: String? = null,
    val requestedPacketDuplication: Int = 1,
    val requestedSetupDuplication: Int = 2,
    val effectivePacketDuplication: Int = 1,
    val effectiveSetupDuplication: Int = 2,
    val serverMaxPacketDuplication: Int? = null,
    val serverMaxSetupDuplication: Int? = null,
    val structuredTelemetrySeen: Boolean = false
) {
    /** Overhead ratio computed from actual copies vs original packets (0.0 when no packets reported). */
    val estimatedDuplicationOverheadRatio: Double
        get() = if (originalPackets <= 0L) {
            0.0
        } else {
            ((transmittedCopies - originalPackets).coerceAtLeast(0L)).toDouble() / originalPackets.toDouble()
        }

    val duplicationWasCapped: Boolean
        get() = effectivePacketDuplication < requestedPacketDuplication ||
            effectiveSetupDuplication < requestedSetupDuplication
}

/**
 * Audit record emitted whenever adaptive duplication adjusts packet/setup counts.
 */
@Serializable
data class DuplicationAdjustmentEvent(
    val timestampMs: Long,
    val reason: String,
    val previousNormal: Int,
    val newNormal: Int,
    val previousSetup: Int,
    val newSetup: Int,
    val lossRatio: Double,
    val retransmissionRatio: Double,
    val rttMs: Double,
    val appliedViaRestart: Boolean
)

/**
 * Structured NDJSON IPC events emitted by the MasterDnsVPN Go client.
 */
sealed class EngineEvent {
    data class ErrorEvent(
        val code: TunnelErrorCode,
        val message: String,
        val detail: String? = null,
        val timestampMs: Long = 0L
    ) : EngineEvent()

    data class NegotiationEvent(
        val serverMaxPacketDuplication: Int,
        val serverMaxSetupDuplication: Int,
        val uploadMtu: Int? = null,
        val downloadMtu: Int? = null,
        val supportsLiveDuplicationUpdate: Boolean = false,
        val timestampMs: Long = 0L
    ) : EngineEvent()

    data class StatsEvent(
        val uploadBps: Long,
        val downloadBps: Long,
        val totalUploadBytes: Long,
        val totalDownloadBytes: Long,
        val originalPackets: Long,
        val transmittedCopies: Long,
        val retransmissions: Long,
        val avgLatencyMs: Double?,
        val p50LatencyMs: Double?,
        val p95LatencyMs: Double?,
        val packetLossRatio: Double?,
        val healthyResolvers: Int,
        val totalResolvers: Int,
        val timestampMs: Long = 0L
    ) : EngineEvent()

    data class ResolverHealthEvent(
        val resolverAddress: String,
        val dnsAvailable: Boolean,
        val dnsSuccessRate: Double?,
        val tunnelSessionOk: Boolean,
        val avgRttMs: Double?,
        val packetLossRatio: Double?,
        val retransmissions: Long = 0L,
        val uploadBps: Long? = null,
        val downloadBps: Long? = null,
        val uploadMtu: Int? = null,
        val downloadMtu: Int? = null,
        val timestampMs: Long = 0L
    ) : EngineEvent()

    data class SessionStateEvent(
        val state: String,
        val message: String,
        val timestampMs: Long = 0L
    ) : EngineEvent()
}

/**
 * Parses NDJSON telemetry frames from the Go engine while redacting all secrets
 * (`ENCRYPTION_KEY`, `SOCKS5_PASS`, and key=value patterns) from every diagnostic string.
 */
object EngineEventParser {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    fun parseLine(
        rawLine: String,
        encryptionKey: String = "",
        socksPassword: String = ""
    ): EngineEvent? {
        val trimmed = rawLine.trim()
        if (!trimmed.startsWith('{') || !trimmed.endsWith('}')) return null
        val obj = runCatching { json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return null
        val type = obj.stringOrNull("type")?.lowercase() ?: return null
        val ts = obj.longOrNull("timestamp_ms") ?: obj.longOrNull("ts") ?: 0L

        return when (type) {
            "error" -> {
                val rawCode = obj.stringOrNull("code") ?: return null
                val code = TunnelErrorCode.fromWireCode(rawCode) ?: TunnelErrorCode.TUNNEL_PROCESS_FAILURE
                val msg = sanitize(obj.stringOrNull("message").orEmpty().ifBlank { code.label }, encryptionKey, socksPassword)
                val detail = obj.stringOrNull("detail")?.let { sanitize(it, encryptionKey, socksPassword) }
                EngineEvent.ErrorEvent(code = code, message = msg, detail = detail, timestampMs = ts)
            }
            "negotiation", "session_limits" -> {
                val maxNormal = obj.intOrNull("server_max_packet_duplication")
                    ?: obj.intOrNull("max_packet_duplication")
                    ?: return null
                val maxSetup = obj.intOrNull("server_max_setup_duplication")
                    ?: obj.intOrNull("max_setup_duplication")
                    ?: maxNormal
                EngineEvent.NegotiationEvent(
                    serverMaxPacketDuplication = maxNormal.coerceIn(1, 10),
                    serverMaxSetupDuplication = maxSetup.coerceIn(1, 12),
                    uploadMtu = obj.intOrNull("upload_mtu"),
                    downloadMtu = obj.intOrNull("download_mtu"),
                    supportsLiveDuplicationUpdate = obj.booleanOrNull("supports_live_duplication_update") ?: false,
                    timestampMs = ts
                )
            }
            "stats", "telemetry" -> {
                EngineEvent.StatsEvent(
                    uploadBps = (obj.longOrNull("upload_bps") ?: 0L).coerceAtLeast(0L),
                    downloadBps = (obj.longOrNull("download_bps") ?: 0L).coerceAtLeast(0L),
                    totalUploadBytes = (obj.longOrNull("total_upload_bytes") ?: 0L).coerceAtLeast(0L),
                    totalDownloadBytes = (obj.longOrNull("total_download_bytes") ?: 0L).coerceAtLeast(0L),
                    originalPackets = (obj.longOrNull("original_packets") ?: 0L).coerceAtLeast(0L),
                    transmittedCopies = (obj.longOrNull("transmitted_copies") ?: 0L).coerceAtLeast(0L),
                    retransmissions = (obj.longOrNull("retransmissions") ?: 0L).coerceAtLeast(0L),
                    avgLatencyMs = obj.doubleOrNull("avg_latency_ms"),
                    p50LatencyMs = obj.doubleOrNull("p50_latency_ms"),
                    p95LatencyMs = obj.doubleOrNull("p95_latency_ms"),
                    packetLossRatio = obj.doubleOrNull("packet_loss_ratio")?.coerceIn(0.0, 1.0),
                    healthyResolvers = (obj.intOrNull("healthy_resolvers") ?: 0).coerceAtLeast(0),
                    totalResolvers = (obj.intOrNull("total_resolvers") ?: 0).coerceAtLeast(0),
                    timestampMs = ts
                )
            }
            "resolver_health" -> {
                val addr = obj.stringOrNull("resolver")?.takeIf { it.isNotBlank() } ?: return null
                EngineEvent.ResolverHealthEvent(
                    resolverAddress = sanitize(addr, encryptionKey, socksPassword),
                    dnsAvailable = obj.booleanOrNull("dns_available") ?: false,
                    dnsSuccessRate = obj.doubleOrNull("dns_success_rate")?.coerceIn(0.0, 1.0),
                    tunnelSessionOk = obj.booleanOrNull("tunnel_session_ok") ?: false,
                    avgRttMs = obj.doubleOrNull("avg_rtt_ms"),
                    packetLossRatio = obj.doubleOrNull("packet_loss_ratio")?.coerceIn(0.0, 1.0),
                    retransmissions = (obj.longOrNull("retransmissions") ?: 0L).coerceAtLeast(0L),
                    uploadBps = obj.longOrNull("upload_bps"),
                    downloadBps = obj.longOrNull("download_bps"),
                    uploadMtu = obj.intOrNull("upload_mtu"),
                    downloadMtu = obj.intOrNull("download_mtu"),
                    timestampMs = ts
                )
            }
            "state", "session_state" -> {
                val st = obj.stringOrNull("state").orEmpty()
                if (st.isBlank()) return null
                val msg = sanitize(obj.stringOrNull("message").orEmpty(), encryptionKey, socksPassword)
                EngineEvent.SessionStateEvent(state = st, message = msg, timestampMs = ts)
            }
            else -> null
        }
    }

    private fun sanitize(text: String, key: String, pass: String): String =
        MasterDnsConfigRules.redactSecrets(text, key, pass)

    private fun JsonObject.stringOrNull(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.takeIf { !it.isString || it.content.isNotEmpty() }?.content }.getOrNull()

    private fun JsonObject.intOrNull(key: String): Int? =
        runCatching { this[key]?.jsonPrimitive?.intOrNull }.getOrNull()

    private fun JsonObject.longOrNull(key: String): Long? =
        runCatching { this[key]?.jsonPrimitive?.longOrNull }.getOrNull()

    private fun JsonObject.doubleOrNull(key: String): Double? =
        runCatching { this[key]?.jsonPrimitive?.doubleOrNull }.getOrNull()

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        runCatching { this[key]?.jsonPrimitive?.booleanOrNull }.getOrNull()
}
