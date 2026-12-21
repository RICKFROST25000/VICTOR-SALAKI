package com.example.slipstream.core.engine

import kotlinx.serialization.Serializable
import kotlin.math.ceil

/**
 * Strictly separates ordinary DNS reply availability from verified MasterDnsVPN tunnel compatibility.
 */
@Serializable
enum class ResolverCompatibility(val label: String) {
    UNTESTED("Untested"),
    DNS_ONLY("DNS Only"),
    TUNNEL_VERIFIED("Tunnel OK"),
    DEGRADED("Degraded"),
    UNAVAILABLE("Unavailable")
}

/**
 * Human-facing health classification based on repeated measurements (never single slow spikes).
 */
@Serializable
enum class ResolverHealthState(val label: String) {
    TESTING("Testing"),
    HEALTHY("Healthy"),
    DEGRADED("Degraded"),
    UNAVAILABLE("Unavailable")
}

@Serializable
data class ResolverHealthSample(
    val timestampMs: Long,
    val rttMs: Double,
    val dnsOk: Boolean,
    val tunnelOk: Boolean,
    val trafficOk: Boolean = false,
    val lossRatio: Double? = null
)

@Serializable
data class ResolverHealthRecord(
    val resolverAddress: String,
    val compatibility: ResolverCompatibility = ResolverCompatibility.UNTESTED,
    val healthState: ResolverHealthState = ResolverHealthState.TESTING,
    val dnsAvailable: Boolean = false,
    val dnsSuccessRate: Double? = null,
    val tunnelInitSuccessRate: Double? = null,
    val tunnelSessionOk: Boolean = false,
    val trafficForwardingOk: Boolean = false,
    val avgRttMs: Double? = null,
    val p50RttMs: Double? = null,
    val p95RttMs: Double? = null,
    val packetLossRatio: Double? = null,
    val retransmissions: Long = 0L,
    val failureCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val lastUnavailableMs: Long? = null,
    val recoveryTimeMs: Long? = null,
    val uploadBps: Long? = null,
    val downloadBps: Long? = null,
    val uploadMtu: Int? = null,
    val downloadMtu: Int? = null,
    val lastUpdatedMs: Long = 0L,
    val samples: List<ResolverHealthSample> = emptyList()
)

object ResolverDiagnostics {
    private const val MAX_HISTORY_SAMPLES = 50
    private const val UNAVAILABLE_CONSECUTIVE_FAILURES = 3
    private const val DEGRADED_LOSS_THRESHOLD = 0.10

    fun classifyCompatibility(
        dnsAvailable: Boolean,
        tunnelSessionOk: Boolean,
        packetLossRatio: Double?
    ): ResolverCompatibility = when {
        tunnelSessionOk && (packetLossRatio ?: 0.0) < 0.15 -> ResolverCompatibility.TUNNEL_VERIFIED
        tunnelSessionOk -> ResolverCompatibility.DEGRADED
        dnsAvailable -> ResolverCompatibility.DNS_ONLY
        else -> ResolverCompatibility.UNAVAILABLE
    }

    /**
     * Classifies resolver health using repeated measurement thresholds rather than single slow replies.
     */
    fun classifyHealthState(
        sampleCount: Int,
        dnsAvailable: Boolean,
        tunnelSessionOk: Boolean,
        trafficForwardingOk: Boolean,
        packetLossRatio: Double?,
        consecutiveFailures: Int
    ): ResolverHealthState = when {
        sampleCount < 2 && consecutiveFailures == 0 -> ResolverHealthState.TESTING
        consecutiveFailures >= UNAVAILABLE_CONSECUTIVE_FAILURES -> ResolverHealthState.UNAVAILABLE
        tunnelSessionOk && trafficForwardingOk && (packetLossRatio ?: 0.0) < DEGRADED_LOSS_THRESHOLD && consecutiveFailures == 0 ->
            ResolverHealthState.HEALTHY
        tunnelSessionOk || (dnsAvailable && consecutiveFailures < UNAVAILABLE_CONSECUTIVE_FAILURES) ->
            ResolverHealthState.DEGRADED
        else -> ResolverHealthState.UNAVAILABLE
    }

    /**
     * Records a plain UDP DNS probe result.
     * IMPORTANT: A successful plain DNS query sets [ResolverCompatibility.DNS_ONLY] at most—
     * it never promotes a resolver to [ResolverCompatibility.TUNNEL_VERIFIED] or [ResolverHealthState.HEALTHY].
     */
    fun recordDnsProbe(
        existing: ResolverHealthRecord?,
        resolverAddress: String,
        dnsOk: Boolean,
        rttMs: Double,
        nowMs: Long
    ): ResolverHealthRecord {
        val base = existing ?: ResolverHealthRecord(resolverAddress = resolverAddress)
        val nextSamples = (base.samples + ResolverHealthSample(
            timestampMs = nowMs,
            rttMs = rttMs,
            dnsOk = dnsOk,
            tunnelOk = false,
            trafficOk = false
        )).takeLast(MAX_HISTORY_SAMPLES)
        val dnsSuccessCount = nextSamples.count { it.dnsOk }
        val dnsRate = if (nextSamples.isNotEmpty()) dnsSuccessCount.toDouble() / nextSamples.size.toDouble() else null
        val rtts = nextSamples.filter { it.dnsOk }.map { it.rttMs }
        val nextConsecFail = if (dnsOk) 0 else base.consecutiveFailures + 1
        val nextFailCount = if (dnsOk) base.failureCount else base.failureCount + 1
        val recoveryTime = if (dnsOk && base.lastUnavailableMs != null && base.consecutiveFailures >= UNAVAILABLE_CONSECUTIVE_FAILURES) {
            (nowMs - base.lastUnavailableMs).coerceAtLeast(0L)
        } else {
            base.recoveryTimeMs
        }
        val nextLastUnavailable = if (nextConsecFail >= UNAVAILABLE_CONSECUTIVE_FAILURES) {
            base.lastUnavailableMs ?: nowMs
        } else if (dnsOk) {
            null
        } else {
            base.lastUnavailableMs
        }

        val compat = classifyCompatibility(
            dnsAvailable = dnsOk || base.dnsAvailable,
            tunnelSessionOk = base.tunnelSessionOk,
            packetLossRatio = base.packetLossRatio
        )
        val health = classifyHealthState(
            sampleCount = nextSamples.size,
            dnsAvailable = dnsOk,
            tunnelSessionOk = base.tunnelSessionOk,
            trafficForwardingOk = base.trafficForwardingOk,
            packetLossRatio = base.packetLossRatio,
            consecutiveFailures = nextConsecFail
        )
        return base.copy(
            compatibility = compat,
            healthState = health,
            dnsAvailable = dnsOk,
            dnsSuccessRate = dnsRate,
            avgRttMs = rtts.takeIf { it.isNotEmpty() }?.average(),
            p50RttMs = percentile(rtts, 0.50),
            p95RttMs = percentile(rtts, 0.95),
            failureCount = nextFailCount,
            consecutiveFailures = nextConsecFail,
            lastUnavailableMs = nextLastUnavailable,
            recoveryTimeMs = recoveryTime,
            lastUpdatedMs = nowMs,
            samples = nextSamples
        )
    }

    /**
     * Records verified tunnel-level health telemetry received from the MasterDnsVPN Go engine IPC.
     */
    fun recordEngineHealth(
        existing: ResolverHealthRecord?,
        event: EngineEvent.ResolverHealthEvent,
        fallbackNowMs: Long
    ): ResolverHealthRecord {
        val now = if (event.timestampMs > 0L) event.timestampMs else fallbackNowMs
        val base = existing ?: ResolverHealthRecord(resolverAddress = event.resolverAddress)
        val rtt = event.avgRttMs ?: base.avgRttMs ?: 0.0
        val ok = event.tunnelSessionOk && event.trafficForwardingOk
        val nextSamples = (base.samples + ResolverHealthSample(
            timestampMs = now,
            rttMs = rtt,
            dnsOk = event.dnsAvailable,
            tunnelOk = event.tunnelSessionOk,
            trafficOk = event.trafficForwardingOk,
            lossRatio = event.packetLossRatio
        )).takeLast(MAX_HISTORY_SAMPLES)
        val rtts = nextSamples.filter { it.rttMs > 0.0 }.map { it.rttMs }
        val initRate = event.tunnelInitSuccessRate ?: run {
            val tunnelSamples = nextSamples.count { it.tunnelOk }
            tunnelSamples.toDouble() / nextSamples.size.toDouble()
        }
        val nextConsecFail = if (ok) 0 else base.consecutiveFailures + 1
        val nextFailCount = if (ok) base.failureCount else base.failureCount + 1
        val recoveryTime = event.recoveryTimeMs ?: if (ok && base.lastUnavailableMs != null) {
            (now - base.lastUnavailableMs).coerceAtLeast(0L)
        } else {
            base.recoveryTimeMs
        }
        val nextLastUnavailable = if (!ok && nextConsecFail >= UNAVAILABLE_CONSECUTIVE_FAILURES) {
            base.lastUnavailableMs ?: now
        } else if (ok) {
            null
        } else {
            base.lastUnavailableMs
        }

        val compat = classifyCompatibility(
            dnsAvailable = event.dnsAvailable,
            tunnelSessionOk = event.tunnelSessionOk,
            packetLossRatio = event.packetLossRatio
        )
        val health = classifyHealthState(
            sampleCount = nextSamples.size,
            dnsAvailable = event.dnsAvailable,
            tunnelSessionOk = event.tunnelSessionOk,
            trafficForwardingOk = event.trafficForwardingOk,
            packetLossRatio = event.packetLossRatio,
            consecutiveFailures = nextConsecFail
        )
        return base.copy(
            compatibility = compat,
            healthState = health,
            dnsAvailable = event.dnsAvailable,
            dnsSuccessRate = event.dnsSuccessRate ?: base.dnsSuccessRate,
            tunnelInitSuccessRate = initRate,
            tunnelSessionOk = event.tunnelSessionOk,
            trafficForwardingOk = event.trafficForwardingOk,
            avgRttMs = event.avgRttMs ?: rtts.takeIf { it.isNotEmpty() }?.average(),
            p50RttMs = percentile(rtts, 0.50) ?: base.p50RttMs,
            p95RttMs = percentile(rtts, 0.95) ?: base.p95RttMs,
            packetLossRatio = event.packetLossRatio ?: base.packetLossRatio,
            retransmissions = event.retransmissions,
            failureCount = nextFailCount,
            consecutiveFailures = nextConsecFail,
            lastUnavailableMs = nextLastUnavailable,
            recoveryTimeMs = recoveryTime,
            uploadBps = event.uploadBps ?: base.uploadBps,
            downloadBps = event.downloadBps ?: base.downloadBps,
            uploadMtu = event.uploadMtu ?: base.uploadMtu,
            downloadMtu = event.downloadMtu ?: base.downloadMtu,
            lastUpdatedMs = now,
            samples = nextSamples
        )
    }

    fun percentile(values: List<Double>, p: Double): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val idx = (ceil(p.coerceIn(0.0, 1.0) * sorted.size) - 1.0).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
