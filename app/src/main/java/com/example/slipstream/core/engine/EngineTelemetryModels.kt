package com.example.slipstream.core.engine

import com.example.slipstream.core.config.ErrorSeverity
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.TunnelErrorCode
import com.example.slipstream.core.config.VpnProfilePreset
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
 * Independent persisted telemetry snapshot for one of the exact three profiles
 * (`Balanced`, `High Speed`, `High Reliability`).
 *
 * Nullable counters remain `null` until reported by structured engine JSON IPC events
 * (never scraped from console logs and never fabricated).
 */
@Serializable
data class ProfileTelemetrySnapshot(
    val profileId: String = VpnProfilePreset.DEFAULT.id,
    // Connection metrics
    val connectionStatus: String = "DISCONNECTED",
    val uptimeSeconds: Long = 0L,
    val connectionStartTimeMs: Long? = null,
    val lastSuccessfulConnectionMs: Long? = null,
    val totalConnectionDurationSeconds: Long = 0L,
    val reconnectionCount: Int = 0,
    // Resolver metrics
    val activeResolver: String? = null,
    val resolverHealthLabel: String = "Untested",
    val avgLatencyMs: Double? = null,
    val p50LatencyMs: Double? = null,
    val p95LatencyMs: Double? = null,
    val successfulResolverCount: Int = 0,
    val totalResolverCount: Int = 0,
    val resolverFailureCount: Int = 0,
    val resolverPacketLossRatio: Double? = null,
    val resolverRecoveryTimeMs: Long? = null,
    // Traffic metrics (nullable rates indicate unavailable / not yet measured)
    val uploadBps: Long? = null,
    val downloadBps: Long? = null,
    val avgUploadBps: Long? = null,
    val avgDownloadBps: Long? = null,
    val peakUploadBps: Long? = null,
    val peakDownloadBps: Long? = null,
    val speedSampleCount: Long = 0L,
    val cumulativeUploadBpsSum: Long = 0L,
    val cumulativeDownloadBpsSum: Long = 0L,
    val totalUploadBytes: Long? = null,
    val totalDownloadBytes: Long? = null,
    // Packet metrics
    val originalPackets: Long? = null,
    val transmittedCopies: Long? = null,
    val retransmissions: Long? = null,
    val requestedPacketDuplication: Int = MasterDnsConfigRules.DEFAULT_PACKET_DUPLICATION,
    val requestedSetupDuplication: Int = MasterDnsConfigRules.DEFAULT_SETUP_PACKET_DUPLICATION,
    val effectivePacketDuplication: Int = MasterDnsConfigRules.DEFAULT_PACKET_DUPLICATION,
    val effectiveSetupDuplication: Int = MasterDnsConfigRules.DEFAULT_SETUP_PACKET_DUPLICATION,
    val serverMaxPacketDuplication: Int? = null,
    val serverMaxSetupDuplication: Int? = null,
    // Recovery metrics
    val totalReconnectAttempts: Int = 0,
    val successfulReconnections: Int = 0,
    val failedReconnections: Int = 0,
    val totalRecoveryDurationMs: Long = 0L,
    val lastRecoveryDurationMs: Long? = null,
    val lastNetworkRecoveryMs: Long? = null,
    val lastNetworkRecoveryReason: String? = null,
    val structuredTelemetrySeen: Boolean = false
) {
    /** Overhead ratio computed from actual copies vs original packets (null if unmeasured). */
    val estimatedDuplicationOverheadRatio: Double?
        get() {
            val orig = originalPackets ?: return null
            val copies = transmittedCopies ?: return null
            if (orig <= 0L) return null
            return ((copies - orig).coerceAtLeast(0L)).toDouble() / orig.toDouble()
        }

    val avgRecoveryTimeMs: Long?
        get() = if (successfulReconnections > 0) totalRecoveryDurationMs / successfulReconnections else null

    val duplicationWasCapped: Boolean
        get() = effectivePacketDuplication < requestedPacketDuplication ||
            effectiveSetupDuplication < requestedSetupDuplication

    /** Records a new measured upload/download rate sample from structured IPC. */
    fun withSpeedSample(upBps: Long, downBps: Long): ProfileTelemetrySnapshot {
        val safeUp = upBps.coerceAtLeast(0L)
        val safeDown = downBps.coerceAtLeast(0L)
        val nextCount = speedSampleCount + 1L
        val nextUpSum = cumulativeUploadBpsSum + safeUp
        val nextDownSum = cumulativeDownloadBpsSum + safeDown
        return copy(
            uploadBps = safeUp,
            downloadBps = safeDown,
            speedSampleCount = nextCount,
            cumulativeUploadBpsSum = nextUpSum,
            cumulativeDownloadBpsSum = nextDownSum,
            avgUploadBps = nextUpSum / nextCount,
            avgDownloadBps = nextDownSum / nextCount,
            peakUploadBps = maxOf(peakUploadBps ?: 0L, safeUp),
            peakDownloadBps = maxOf(peakDownloadBps ?: 0L, safeDown)
        )
    }

    /** Records a completed recovery attempt with elapsed duration in milliseconds. */
    fun withRecoveryOutcome(
        succeeded: Boolean,
        durationMs: Long,
        reason: String,
        timestampMs: Long
    ): ProfileTelemetrySnapshot {
        val safeDuration = durationMs.coerceAtLeast(0L)
        return copy(
            reconnectionCount = reconnectionCount + 1,
            totalReconnectAttempts = totalReconnectAttempts + 1,
            successfulReconnections = if (succeeded) successfulReconnections + 1 else successfulReconnections,
            failedReconnections = if (!succeeded) failedReconnections + 1 else failedReconnections,
            totalRecoveryDurationMs = if (succeeded) totalRecoveryDurationMs + safeDuration else totalRecoveryDurationMs,
            lastRecoveryDurationMs = safeDuration,
            lastNetworkRecoveryMs = timestampMs,
            lastNetworkRecoveryReason = reason
        )
    }
}

/**
 * Audit record emitted whenever adaptive duplication evaluates or adjusts packet/setup counts.
 */
@Serializable
data class DuplicationAdjustmentEvent(
    val timestampMs: Long,
    val profileId: String = VpnProfilePreset.DEFAULT.id,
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
        val severity: ErrorSeverity = code.severity,
        val recommendedAction: String = code.recommendedAction,
        val profileId: String? = null,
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
        val failedResolvers: Int = 0,
        val activeResolver: String? = null,
        val timestampMs: Long = 0L
    ) : EngineEvent()

    data class ResolverHealthEvent(
        val resolverAddress: String,
        val dnsAvailable: Boolean,
        val dnsSuccessRate: Double?,
        val tunnelInitSuccessRate: Double? = null,
        val tunnelSessionOk: Boolean,
        val trafficForwardingOk: Boolean = false,
        val avgRttMs: Double?,
        val packetLossRatio: Double?,
        val retransmissions: Long = 0L,
        val uploadBps: Long? = null,
        val downloadBps: Long? = null,
        val uploadMtu: Int? = null,
        val downloadMtu: Int? = null,
        val recoveryTimeMs: Long? = null,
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
                val msg = sanitize(obj.stringOrNull("message").orEmpty().ifBlank { code.explanation }, encryptionKey, socksPassword)
                val detail = obj.stringOrNull("detail")?.let { sanitize(it, encryptionKey, socksPassword) }
                val severity = obj.stringOrNull("severity")?.uppercase()?.let { sev ->
                    ErrorSeverity.entries.firstOrNull { it.name == sev }
                } ?: code.severity
                val action = obj.stringOrNull("recommended_action")?.let {
                    sanitize(it, encryptionKey, socksPassword)
                } ?: code.recommendedAction
                val profileId = obj.stringOrNull("profile_id")?.let { sanitize(it, encryptionKey, socksPassword) }
                EngineEvent.ErrorEvent(
                    code = code,
                    message = msg,
                    detail = detail,
                    severity = severity,
                    recommendedAction = action,
                    profileId = profileId,
                    timestampMs = ts
                )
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
                    failedResolvers = (obj.intOrNull("failed_resolvers") ?: 0).coerceAtLeast(0),
                    activeResolver = obj.stringOrNull("active_resolver")?.let { sanitize(it, encryptionKey, socksPassword) },
                    timestampMs = ts
                )
            }
            "resolver_health" -> {
                val addr = obj.stringOrNull("resolver")?.takeIf { it.isNotBlank() } ?: return null
                val sessionOk = obj.booleanOrNull("tunnel_session_ok") ?: false
                EngineEvent.ResolverHealthEvent(
                    resolverAddress = sanitize(addr, encryptionKey, socksPassword),
                    dnsAvailable = obj.booleanOrNull("dns_available") ?: false,
                    dnsSuccessRate = obj.doubleOrNull("dns_success_rate")?.coerceIn(0.0, 1.0),
                    tunnelInitSuccessRate = obj.doubleOrNull("tunnel_init_success_rate")?.coerceIn(0.0, 1.0),
                    tunnelSessionOk = sessionOk,
                    trafficForwardingOk = obj.booleanOrNull("traffic_forwarding_ok") ?: sessionOk,
                    avgRttMs = obj.doubleOrNull("avg_rtt_ms"),
                    packetLossRatio = obj.doubleOrNull("packet_loss_ratio")?.coerceIn(0.0, 1.0),
                    retransmissions = (obj.longOrNull("retransmissions") ?: 0L).coerceAtLeast(0L),
                    uploadBps = obj.longOrNull("upload_bps"),
                    downloadBps = obj.longOrNull("download_bps"),
                    uploadMtu = obj.intOrNull("upload_mtu"),
                    downloadMtu = obj.intOrNull("download_mtu"),
                    recoveryTimeMs = obj.longOrNull("recovery_time_ms"),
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
