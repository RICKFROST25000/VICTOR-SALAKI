package com.example.slipstream.core.engine

import kotlin.math.min
import kotlin.math.pow

/**
 * Explicit user-facing recovery lifecycle states for network transitions.
 */
enum class RecoveryState(val label: String) {
    IDLE("Idle"),
    NETWORK_CHANGED("Network changed"),
    WAITING_FOR_NETWORK("Waiting for network"),
    RECONNECTING_RESOLVER("Reconnecting resolver"),
    STARTING_MASTERDNSVPN("Starting MasterDnsVPN"),
    CHECKING_SOCKS5("Checking SOCKS5 endpoint"),
    RESTORING_HEV("Restoring HEV"),
    TUNNEL_RECOVERED("Tunnel recovered"),
    RECOVERY_FAILED("Recovery failed")
}

/**
 * Bounded exponential backoff state machine preventing duplicate restarts and recovery storms.
 */
class NetworkRecoveryPolicy(
    private val initialDelayMs: Long = 1_500L,
    private val maxDelayMs: Long = 30_000L,
    private val multiplier: Double = 2.0,
    private val maxAttempts: Int = 6
) {
    var attemptCount: Int = 0
        private set

    var recoveryInFlight: Boolean = false
        private set

    var state: RecoveryState = RecoveryState.IDLE
        private set

    fun updateState(next: RecoveryState) {
        state = next
    }

    fun beginAttempt(): Long? {
        if (recoveryInFlight || attemptCount >= maxAttempts) {
            return null
        }
        val exponent = attemptCount.toDouble()
        val rawDelay = (initialDelayMs.toDouble() * multiplier.pow(exponent)).toLong()
        val boundedDelay = min(rawDelay, maxDelayMs)
        attemptCount += 1
        recoveryInFlight = true
        return boundedDelay
    }

    fun onAttemptFinished(succeeded: Boolean) {
        recoveryInFlight = false
        if (succeeded) {
            attemptCount = 0
            state = RecoveryState.TUNNEL_RECOVERED
        } else {
            state = RecoveryState.RECOVERY_FAILED
        }
    }

    fun reset() {
        attemptCount = 0
        recoveryInFlight = false
        state = RecoveryState.IDLE
    }
}
