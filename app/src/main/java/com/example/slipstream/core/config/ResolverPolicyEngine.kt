package com.example.slipstream.core.config

import kotlin.math.ceil

/**
 * Resolver health scoring and pacing budget calculator.
 */
enum class ResolverHealth { ACTIVE, STANDBY, DISABLED }

object ResolverPolicyEngine {
    const val SCORE_EWMA_ALPHA = 0.2
    const val DEMOTE_AFTER_BAD_TICKS = 3
    const val PROMOTE_AFTER_GOOD_TICKS = 5
    const val BAD_TICK_LOSS_THRESHOLD = 0.10
    const val DUPLICATE_LOSS_THRESHOLD = 0.05
    const val DISABLE_AFTER_PROBE_FAILURES = 8

    const val PACING_GAIN_BASE = 1.0
    const val PACING_GAIN_PROBE = 1.25
    const val PACING_GAIN_EPSILON = 0.05

    /** Exact formula: 1000 / (max(rttMs, 1) * (1 + lossRatio * 50)) */
    fun compositeScore(ewmaRttUs: Double, ewmaLossRatio: Double): Double {
        val rttMs = (ewmaRttUs / 1000.0).coerceAtLeast(1.0)
        val lossPenalty = 1.0 + ewmaLossRatio.coerceIn(0.0, 1.0) * 50.0
        return 1000.0 / (rttMs * lossPenalty)
    }

    fun evaluateHealth(
        currentHealth: ResolverHealth,
        isPrimary: Boolean,
        probeFailures: Int,
        consecutiveBadTicks: Int,
        consecutiveGoodTicks: Int
    ): ResolverHealth {
        if (probeFailures >= DISABLE_AFTER_PROBE_FAILURES && !isPrimary) {
            return ResolverHealth.DISABLED
        }
        if (isPrimary) return ResolverHealth.ACTIVE
        return when (currentHealth) {
            ResolverHealth.DISABLED -> ResolverHealth.DISABLED
            ResolverHealth.ACTIVE -> if (consecutiveBadTicks >= DEMOTE_AFTER_BAD_TICKS) {
                ResolverHealth.STANDBY
            } else {
                ResolverHealth.ACTIVE
            }
            ResolverHealth.STANDBY -> if (consecutiveGoodTicks >= PROMOTE_AFTER_GOOD_TICKS) {
                ResolverHealth.ACTIVE
            } else {
                ResolverHealth.STANDBY
            }
        }
    }

    fun shouldDuplicateSetupPackets(ewmaLossRatio: Double): Boolean =
        ewmaLossRatio >= DUPLICATE_LOSS_THRESHOLD

    data class PacingSnapshot(
        val pacingRateBytesPerSec: Long,
        val rttUs: Long,
        val mtu: Int,
        val gain: Double,
        val targetQps: Double,
        val targetInflightPolls: Int,
        val usedCwndFallback: Boolean
    )

    fun computePacingBudget(
        pacingRateBytesPerSec: Long,
        lastPacingRateBytesPerSec: Long,
        cwndBytes: Long,
        rttUs: Long,
        mtu: Int
    ): PacingSnapshot {
        val safeMtu = mtu.coerceAtLeast(1)
        val safeRttUs = rttUs.coerceAtLeast(1L)
        val rttSeconds = safeRttUs.toDouble() / 1_000_000.0

        if (pacingRateBytesPerSec <= 0L) {
            val targetInflight = cwndTargetPolls(cwndBytes, safeMtu)
            val qps = targetInflight.toDouble() / rttSeconds
            return PacingSnapshot(
                pacingRateBytesPerSec = 0L,
                rttUs = safeRttUs,
                mtu = safeMtu,
                gain = PACING_GAIN_BASE,
                targetQps = qps,
                targetInflightPolls = targetInflight,
                usedCwndFallback = true
            )
        }

        val gain = if (pacingRateBytesPerSec.toDouble() > lastPacingRateBytesPerSec.toDouble() * (1.0 + PACING_GAIN_EPSILON)) {
            PACING_GAIN_PROBE
        } else {
            PACING_GAIN_BASE
        }
        val qps = (pacingRateBytesPerSec.toDouble() / safeMtu.toDouble()) * gain
        val inflight = ceil(qps * rttSeconds).toInt().coerceAtLeast(1)
        return PacingSnapshot(
            pacingRateBytesPerSec = pacingRateBytesPerSec,
            rttUs = safeRttUs,
            mtu = safeMtu,
            gain = gain,
            targetQps = qps,
            targetInflightPolls = inflight,
            usedCwndFallback = false
        )
    }

    fun cwndTargetPolls(cwin: Long, mtu: Int): Int {
        val safeMtu = mtu.coerceAtLeast(1).toLong()
        return ((cwin.coerceAtLeast(0L) + safeMtu - 1L) / safeMtu).toInt()
    }
}
