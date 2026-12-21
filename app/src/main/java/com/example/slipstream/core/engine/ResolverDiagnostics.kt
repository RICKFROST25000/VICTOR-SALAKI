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

@Serializable
data class ResolverHealthSample(
    val timestampMs: Long,
    val rttMs: Double,
    val dnsOk: Boolean,
    val tunnelOk: Boolean,
    val lossRatio: Double? = null
)

@Serializable
data class ResolverHealthRecord(
    val resolverAddress: String,
    val compatibility: ResolverCompatibility = ResolverCompatibility.UNTESTED,
    val dnsAvailable: Boolean = false,
    val dnsSuccessRate: Double? = null,
    val tunnelSessionOk: Boolean = false,
    val avgRttMs: Double? = null,
    val p50RttMs: Double? = null,
    val p95RttMs: Double? = null,
    val packetLossRatio: Double? = null,
    val retransmissions: Long = 0L,
    val uploadBps: Long? = null,
    val downloadBps: Long? = null,
    val uploadMtu: Int? = null,
    val downloadMtu: Int? = null,
    val lastUpdatedMs: Long = 0L,
    val samples: List<ResolverHealthSample> = emptyList()
)

object ResolverDiagnostics {
    private const val MAX_HISTORY_SAMPLES = 50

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
     * Records a plain UDP DNS probe result.
     * IMPORTANT: A successful plain DNS query sets [ResolverCompatibility.DNS_ONLY] at most—
     * it never promotes a resolver to [ResolverCompatibility.TUNNEL_VERIFIED].
     */
    fun recordDnsProbe(
        existing: ResolverHealthRecord?,
        resolverAddress: String,
        dnsOk: Boolean,
        rttMs: Double,
        nowMs: Long
    ): ResolverHealthRecord {
        val base = existing ?: ResolverHealthRecord(resolverAddress = resolverAddress)
        val nextSamples = (base.samples + ResolverHealthSample(nowMs, rttMs, dnsOk, tunnelOk = false))
            .takeLast(MAX_HISTORY_SAMPLES)
        val dnsSuccessCount = nextSamples.count { it.dnsOk }
        val dnsRate = if (nextSamples.isNotEmpty()) dnsSuccessCount.toDouble() / nextSamples.size.toDouble() else null
        val rtts = nextSamples.filter { it.dnsOk }.map { it.rttMs }
        val compat = classifyCompatibility(
            dnsAvailable = dnsOk || base.dnsAvailable,
            tunnelSessionOk = base.tunnelSessionOk,
            packetLossRatio = base.packetLossRatio
        )
        return base.copy(
            compatibility = compat,
            dnsAvailable = dnsOk,
            dnsSuccessRate = dnsRate,
            avgRttMs = rtts.takeIf { it.isNotEmpty() }?.average(),
            p50RttMs = percentile(rtts, 0.50),
            p95RttMs = percentile(rtts, 0.95),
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
        val nextSamples = (base.samples + ResolverHealthSample(
            timestampMs = now,
            rttMs = rtt,
            dnsOk = event.dnsAvailable,
            tunnelOk = event.tunnelSessionOk,
            lossRatio = event.packetLossRatio
        )).takeLast(MAX_HISTORY_SAMPLES)
        val rtts = nextSamples.filter { it.rttMs > 0.0 }.map { it.rttMs }
        val compat = classifyCompatibility(
            dnsAvailable = event.dnsAvailable,
            tunnelSessionOk = event.tunnelSessionOk,
            packetLossRatio = event.packetLossRatio
        )
        return base.copy(
            compatibility = compat,
            dnsAvailable = event.dnsAvailable,
            dnsSuccessRate = event.dnsSuccessRate ?: base.dnsSuccessRate,
            tunnelSessionOk = event.tunnelSessionOk,
            avgRttMs = event.avgRttMs ?: rtts.takeIf { it.isNotEmpty() }?.average(),
            p50RttMs = percentile(rtts, 0.50) ?: base.p50RttMs,
            p95RttMs = percentile(rtts, 0.95) ?: base.p95RttMs,
            packetLossRatio = event.packetLossRatio ?: base.packetLossRatio,
            retransmissions = event.retransmissions,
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
