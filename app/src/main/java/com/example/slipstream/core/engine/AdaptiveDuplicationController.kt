package com.example.slipstream.core.engine

import com.example.slipstream.core.config.MasterDnsConfigRules

/**
 * Loss-driven adaptive packet duplication controller with hysteresis and cooldown.
 *
 * Key safety invariants:
 * - High latency alone (without sustained packet loss or retransmission pressure) NEVER increases duplication.
 * - Never exceeds `min(profileMax, serverNegotiatedMax)`.
 * - Enforces consecutive confirmation windows and cooldown to avoid oscillation.
 * - Applies changes via controlled restart unless the Go engine explicitly advertises live hot-reload support.
 */
class AdaptiveDuplicationController(
    private val lossIncreaseThreshold: Double = 0.08,
    private val retransmissionIncreaseThreshold: Double = 0.12,
    private val lossDecreaseThreshold: Double = 0.02,
    private val retransmissionDecreaseThreshold: Double = 0.03,
    private val increaseConfirmSamples: Int = 3,
    private val decreaseConfirmSamples: Int = 6,
    private val minAdjustCooldownMs: Long = 15_000L
) {
    private var consecutiveLossSamples = 0
    private var consecutiveStableSamples = 0
    private var lastAdjustmentMs = 0L

    fun reset() {
        consecutiveLossSamples = 0
        consecutiveStableSamples = 0
        lastAdjustmentMs = 0L
    }

    fun evaluate(
        currentNormal: Int,
        currentSetup: Int,
        profileMaxNormal: Int,
        profileMaxSetup: Int,
        serverMaxNormal: Int?,
        serverMaxSetup: Int?,
        lossRatio: Double,
        retransmissionRatio: Double,
        rttMs: Double,
        nowMs: Long,
        supportsLiveUpdate: Boolean = false,
        profileId: String = "high_speed"
    ): DuplicationAdjustmentEvent? {
        val safeMaxNormal = minOf(
            profileMaxNormal.coerceIn(MasterDnsConfigRules.MIN_PACKET_DUPLICATION, MasterDnsConfigRules.MAX_PACKET_DUPLICATION),
            serverMaxNormal?.coerceIn(MasterDnsConfigRules.MIN_PACKET_DUPLICATION, MasterDnsConfigRules.MAX_PACKET_DUPLICATION)
                ?: MasterDnsConfigRules.MAX_PACKET_DUPLICATION
        )
        val safeMaxSetup = minOf(
            profileMaxSetup.coerceIn(MasterDnsConfigRules.MIN_PACKET_DUPLICATION, MasterDnsConfigRules.MAX_SETUP_PACKET_DUPLICATION),
            serverMaxSetup?.coerceIn(MasterDnsConfigRules.MIN_PACKET_DUPLICATION, MasterDnsConfigRules.MAX_SETUP_PACKET_DUPLICATION)
                ?: MasterDnsConfigRules.MAX_SETUP_PACKET_DUPLICATION
        )

        val underLossPressure = lossRatio >= lossIncreaseThreshold ||
            retransmissionRatio >= retransmissionIncreaseThreshold
        val stableRecovery = lossRatio <= lossDecreaseThreshold &&
            retransmissionRatio <= retransmissionDecreaseThreshold

        if (underLossPressure) {
            consecutiveLossSamples += 1
            consecutiveStableSamples = 0
        } else if (stableRecovery) {
            consecutiveStableSamples += 1
            consecutiveLossSamples = 0
        } else {
            // Neutral zone: neither step up nor step down (prevents oscillation)
            consecutiveLossSamples = 0
            consecutiveStableSamples = 0
        }

        if (lastAdjustmentMs > 0L && (nowMs - lastAdjustmentMs) < minAdjustCooldownMs) {
            return null
        }

        if (consecutiveLossSamples >= increaseConfirmSamples && currentNormal < safeMaxNormal) {
            val nextNormal = (currentNormal + 1).coerceAtMost(safeMaxNormal)
            val nextSetup = maxOf(currentSetup, nextNormal).coerceAtMost(safeMaxSetup)
            if (nextNormal == currentNormal && nextSetup == currentSetup) return null
            consecutiveLossSamples = 0
            lastAdjustmentMs = nowMs
            return DuplicationAdjustmentEvent(
                timestampMs = nowMs,
                profileId = profileId,
                reason = "Sustained loss/retransmission pressure (loss=%.1f%%, retrans=%.1f%%)".format(
                    lossRatio * 100.0,
                    retransmissionRatio * 100.0
                ),
                previousNormal = currentNormal,
                newNormal = nextNormal,
                previousSetup = currentSetup,
                newSetup = nextSetup,
                lossRatio = lossRatio,
                retransmissionRatio = retransmissionRatio,
                rttMs = rttMs,
                appliedViaRestart = !supportsLiveUpdate
            )
        }

        if (consecutiveStableSamples >= decreaseConfirmSamples && currentNormal > MasterDnsConfigRules.MIN_PACKET_DUPLICATION) {
            val nextNormal = (currentNormal - 1).coerceAtLeast(MasterDnsConfigRules.MIN_PACKET_DUPLICATION)
            val nextSetup = currentSetup.coerceIn(nextNormal, safeMaxSetup)
            consecutiveStableSamples = 0
            lastAdjustmentMs = nowMs
            return DuplicationAdjustmentEvent(
                timestampMs = nowMs,
                profileId = profileId,
                reason = "Stable recovery window (loss=%.1f%%, retrans=%.1f%%)".format(
                    lossRatio * 100.0,
                    retransmissionRatio * 100.0
                ),
                previousNormal = currentNormal,
                newNormal = nextNormal,
                previousSetup = currentSetup,
                newSetup = nextSetup,
                lossRatio = lossRatio,
                retransmissionRatio = retransmissionRatio,
                rttMs = rttMs,
                appliedViaRestart = !supportsLiveUpdate
            )
        }

        return null
    }
}
