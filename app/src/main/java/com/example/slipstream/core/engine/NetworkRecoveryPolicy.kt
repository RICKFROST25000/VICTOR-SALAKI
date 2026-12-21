package com.example.slipstream.core.engine

import kotlin.math.min
import kotlin.math.pow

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
        }
    }

    fun reset() {
        attemptCount = 0
        recoveryInFlight = false
    }
}
