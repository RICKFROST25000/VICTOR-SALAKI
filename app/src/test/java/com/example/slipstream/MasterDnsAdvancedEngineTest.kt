package com.example.slipstream

import com.example.slipstream.core.config.DuplicationNegotiation
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.MasterDnsConfig
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.ProfileStoreCodec
import com.example.slipstream.core.config.TunnelErrorCode
import com.example.slipstream.core.engine.AdaptiveDuplicationController
import com.example.slipstream.core.engine.EngineEvent
import com.example.slipstream.core.engine.EngineEventParser
import com.example.slipstream.core.engine.NetworkRecoveryPolicy
import com.example.slipstream.core.engine.ProfileTelemetrySnapshot
import com.example.slipstream.core.engine.ResolverCompatibility
import com.example.slipstream.core.engine.ResolverDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MasterDnsAdvancedEngineTest {

    @Test
    fun highSpeedProfile_hasFixedDefaultsAndMigratesLegacyCatalog() {
        val cfg = MasterDnsConfigRules.highSpeedConfig()
        assertEquals("High Speed", cfg.profileName)
        assertEquals(1, cfg.packetDuplicationCount)
        assertEquals(2, cfg.setupPacketDuplicationCount)

        // Attempting to persist modified identity or duplication values enforces High Speed (1 / 2)
        val tampered = cfg.copy(
            profileName = "Balanced",
            packetDuplicationCount = 5,
            setupPacketDuplicationCount = 9
        )
        val restored = ProfileStoreCodec.decodeConfig(ProfileStoreCodec.encodeConfig(tampered))
        assertEquals("High Speed", restored.profileName)
        assertEquals(1, restored.packetDuplicationCount)
        assertEquals(2, restored.setupPacketDuplicationCount)

        // Migrating legacy multi-profile catalog preserves domains & encryption key while enforcing High Speed (1 / 2)
        val legacyJson = """
            {
              "activePresetId": "mobile_network",
              "profiles": {
                "high_speed": {
                  "profileName": "High Speed",
                  "domains": ["v.example.org"],
                  "encryptionKey": "secret-migrated",
                  "packetDuplicationCount": 3,
                  "setupPacketDuplicationCount": 5
                }
              }
            }
        """.trimIndent()
        val migrated = ProfileStoreCodec.migrateLegacyCatalog(legacyJson)
        assertNotNull(migrated)
        assertEquals("High Speed", migrated!!.profileName)
        assertEquals(listOf("v.example.org"), migrated.domains)
        assertEquals("secret-migrated", migrated.encryptionKey)
        assertEquals(1, migrated.packetDuplicationCount)
        assertEquals(2, migrated.setupPacketDuplicationCount)
    }

    @Test
    fun tomlGeneration_emitsHighSpeedDuplicationValuesAndExcludesServerParam() {
        val vpn = LocalVpnConfig()
        val cfg = MasterDnsConfigRules.highSpeedConfig()
        val toml = MasterDnsConfigRules.buildClientToml(cfg, vpn, redactSecrets = true)
        assertTrue(toml.contains("# Profile: High Speed (high_speed)"))
        assertTrue(toml.contains("PACKET_DUPLICATION_COUNT = 1"))
        assertTrue(toml.contains("SETUP_PACKET_DUPLICATION_COUNT = 2"))
        assertFalse(toml.contains("PACKET_BLOCK_CONTROL_DUPLICATION"))
    }

    @Test
    fun duplicationValidation_enforcesRangesAndSetupLowerBound() {
        assertTrue(MasterDnsConfigRules.validateDuplication(1, 1).isEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(10, 12).isEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(0, 2).isNotEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(11, 12).isNotEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(4, 3).isNotEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(4, 13).isNotEmpty())

        val bad = MasterDnsConfig(
            encryptionKey = "valid-key",
            packetDuplicationCount = 5,
            setupPacketDuplicationCount = 3
        )
        val result = MasterDnsConfigRules.validate(bad, LocalVpnConfig())
        assertTrue(result.errors.any { it.contains("SETUP_PACKET_DUPLICATION_COUNT") })
    }

    @Test
    fun serverNegotiation_capsEffectiveDuplicationWithoutHidingRequested() {
        val capped = DuplicationNegotiation(
            requestedNormal = 4,
            requestedSetup = 6,
            serverMaxNormal = 2,
            serverMaxSetup = 4
        )
        assertEquals(4, capped.requestedNormal)
        assertEquals(6, capped.requestedSetup)
        assertEquals(2, capped.effectiveNormal)
        assertEquals(4, capped.effectiveSetup)
        assertTrue(capped.wasCapped)

        val uncapped = DuplicationNegotiation(
            requestedNormal = 2,
            requestedSetup = 3,
            serverMaxNormal = 5,
            serverMaxSetup = 8
        )
        assertEquals(2, uncapped.effectiveNormal)
        assertEquals(3, uncapped.effectiveSetup)
        assertFalse(uncapped.wasCapped)
    }

    @Test
    fun adaptiveDuplication_ignoresPureLatencyStepsUpOnLossAndRespectsCapsAndCooldown() {
        val ctrl = AdaptiveDuplicationController(
            lossIncreaseThreshold = 0.08,
            retransmissionIncreaseThreshold = 0.12,
            lossDecreaseThreshold = 0.02,
            retransmissionDecreaseThreshold = 0.03,
            increaseConfirmSamples = 3,
            decreaseConfirmSamples = 4,
            minAdjustCooldownMs = 10_000L
        )

        // High latency (800ms) with low loss (1%) must NEVER increase duplication
        repeat(5) { idx ->
            val ev = ctrl.evaluate(
                currentNormal = 1, currentSetup = 2,
                profileMaxNormal = 4, profileMaxSetup = 6,
                serverMaxNormal = 3, serverMaxSetup = 5,
                lossRatio = 0.01, retransmissionRatio = 0.01, rttMs = 800.0,
                nowMs = 1_000L + idx * 1_000L
            )
            assertNull(ev)
        }

        // Sustained packet loss (15%) for 3 ticks triggers step-up 1 -> 2, appliedViaRestart=true
        assertNull(ctrl.evaluate(1, 2, 4, 6, 3, 5, 0.15, 0.10, 90.0, 10_000L))
        assertNull(ctrl.evaluate(1, 2, 4, 6, 3, 5, 0.15, 0.10, 90.0, 11_000L))
        val up = ctrl.evaluate(1, 2, 4, 6, 3, 5, 0.15, 0.10, 90.0, 12_000L)
        assertNotNull(up)
        assertEquals(2, up!!.newNormal)
        assertTrue(up.appliedViaRestart)

        // Cooldown suppresses rapid subsequent adjustments
        assertNull(ctrl.evaluate(2, 2, 4, 6, 3, 5, 0.25, 0.20, 90.0, 15_000L))
        assertNull(ctrl.evaluate(2, 2, 4, 6, 3, 5, 0.25, 0.20, 90.0, 16_000L))
        assertNull(ctrl.evaluate(2, 2, 4, 6, 3, 5, 0.25, 0.20, 90.0, 17_000L))

        // After cooldown, steps up to server max (3), never profile max (4)
        val upToCap = ctrl.evaluate(2, 2, 4, 6, 3, 5, 0.25, 0.20, 90.0, 25_000L)
        assertNotNull(upToCap)
        assertEquals(3, upToCap!!.newNormal)
        repeat(4) { i ->
            assertNull(ctrl.evaluate(3, 3, 4, 6, 3, 5, 0.30, 0.30, 90.0, 40_000L + i * 1_000L))
        }

        // Stable recovery steps down after confirm window + cooldown
        assertNull(ctrl.evaluate(3, 3, 4, 6, 3, 5, 0.0, 0.0, 40.0, 50_000L))
        assertNull(ctrl.evaluate(3, 3, 4, 6, 3, 5, 0.0, 0.0, 40.0, 51_000L))
        assertNull(ctrl.evaluate(3, 3, 4, 6, 3, 5, 0.0, 0.0, 40.0, 52_000L))
        val down = ctrl.evaluate(3, 3, 4, 6, 3, 5, 0.0, 0.0, 40.0, 53_000L)
        assertNotNull(down)
        assertEquals(2, down!!.newNormal)
    }

    @Test
    fun structuredIpcParser_classifiesErrorsRedactsSecretsAndParsesLimits() {
        val secretKey = "ultra-secret-enc-key"
        val secretPass = "ultra-secret-socks-pass"

        val errCases = mapOf(
            "DNS_FAILURE" to TunnelErrorCode.DNS_FAILURE,
            "ENCRYPTION_MISMATCH" to TunnelErrorCode.ENCRYPTION_MISMATCH,
            "SESSION_TIMEOUT" to TunnelErrorCode.SESSION_TIMEOUT,
            "NETWORK_CHANGED" to TunnelErrorCode.NETWORK_CHANGED,
            "RESOLVER_UNAVAILABLE" to TunnelErrorCode.RESOLVER_UNAVAILABLE,
            "SOCKS5_FAILURE" to TunnelErrorCode.SOCKS5_FAILURE,
            "TUNNEL_PROCESS_FAILURE" to TunnelErrorCode.TUNNEL_PROCESS_FAILURE
        )
        errCases.forEach { (wire, expected) ->
            val raw = """{"type":"error","code":"$wire","message":"boom key=$secretKey pass=$secretPass","timestamp_ms":100}"""
            val ev = EngineEventParser.parseLine(raw, secretKey, secretPass) as EngineEvent.ErrorEvent
            assertEquals(expected, ev.code)
            assertFalse(ev.message.contains(secretKey))
            assertFalse(ev.message.contains(secretPass))
        }

        val neg = EngineEventParser.parseLine(
            """{"type":"negotiation","server_max_packet_duplication":2,"server_max_setup_duplication":4,"upload_mtu":128,"download_mtu":220,"supports_live_duplication_update":false}"""
        ) as EngineEvent.NegotiationEvent
        assertEquals(2, neg.serverMaxPacketDuplication)
        assertEquals(4, neg.serverMaxSetupDuplication)
        assertFalse(neg.supportsLiveDuplicationUpdate)

        val stats = EngineEventParser.parseLine(
            """{"type":"stats","upload_bps":12000,"download_bps":48000,"total_upload_bytes":1000,"total_download_bytes":4000,"original_packets":100,"transmitted_copies":250,"retransmissions":5,"avg_latency_ms":65.0,"p50_latency_ms":60.0,"p95_latency_ms":110.0,"packet_loss_ratio":0.04,"healthy_resolvers":2,"total_resolvers":3}"""
        ) as EngineEvent.StatsEvent
        assertEquals(100L, stats.originalPackets)
        assertEquals(250L, stats.transmittedCopies)
        assertEquals(2, stats.healthyResolvers)

        assertNull(EngineEventParser.parseLine("plain text log line"))
    }

    @Test
    fun resolverDiagnostics_separatesDnsOnlyFromTunnelVerifiedAndPersistsHistory() {
        val dnsOnly = ResolverDiagnostics.recordDnsProbe(
            existing = null,
            resolverAddress = "1.1.1.1:53",
            dnsOk = true,
            rttMs = 32.0,
            nowMs = 1_000L
        )
        assertEquals(ResolverCompatibility.DNS_ONLY, dnsOnly.compatibility)
        assertFalse(dnsOnly.tunnelSessionOk)

        val verified = ResolverDiagnostics.recordEngineHealth(
            existing = dnsOnly,
            event = EngineEvent.ResolverHealthEvent(
                resolverAddress = "1.1.1.1:53",
                dnsAvailable = true,
                dnsSuccessRate = 1.0,
                tunnelSessionOk = true,
                avgRttMs = 58.0,
                packetLossRatio = 0.03,
                retransmissions = 2L,
                uploadBps = 20_000L,
                downloadBps = 95_000L,
                uploadMtu = 132,
                downloadMtu = 224,
                timestampMs = 2_000L
            ),
            fallbackNowMs = 2_000L
        )
        assertEquals(ResolverCompatibility.TUNNEL_VERIFIED, verified.compatibility)
        assertEquals(132, verified.uploadMtu)
        assertEquals(224, verified.downloadMtu)

        val encoded = ProfileStoreCodec.encodeResolverHistory(mapOf("1.1.1.1:53" to verified))
        val decoded = ProfileStoreCodec.decodeResolverHistory(encoded)
        assertEquals(ResolverCompatibility.TUNNEL_VERIFIED, decoded["1.1.1.1:53"]?.compatibility)
        assertEquals(2, decoded["1.1.1.1:53"]?.samples?.size)
    }

    @Test
    fun networkRecoveryPolicy_enforcesBackoffDuplicateGuardAndReset() {
        val policy = NetworkRecoveryPolicy(
            initialDelayMs = 1_000L,
            maxDelayMs = 4_000L,
            multiplier = 2.0,
            maxAttempts = 4
        )
        assertEquals(1_000L, policy.beginAttempt())
        assertNull("Duplicate in-flight attempt must be rejected", policy.beginAttempt())
        policy.onAttemptFinished(succeeded = false)

        assertEquals(2_000L, policy.beginAttempt())
        policy.onAttemptFinished(succeeded = false)

        assertEquals(4_000L, policy.beginAttempt())
        policy.onAttemptFinished(succeeded = false)

        assertEquals(4_000L, policy.beginAttempt()) // bounded at maxDelayMs
        policy.onAttemptFinished(succeeded = false)

        assertNull("Exceeding maxAttempts must pause auto-recovery", policy.beginAttempt())

        policy.reset()
        assertEquals(1_000L, policy.beginAttempt())
        policy.onAttemptFinished(succeeded = true)
        assertEquals(0, policy.attemptCount)
    }

    @Test
    fun highSpeedTelemetry_persistsAndComputesOverhead() {
        val snapshot = ProfileTelemetrySnapshot(
            profileId = "legacy_id",
            connectionStatus = "CONNECTED",
            requestedPacketDuplication = 1,
            requestedSetupDuplication = 2,
            effectivePacketDuplication = 1,
            effectiveSetupDuplication = 2,
            originalPackets = 100L,
            transmittedCopies = 140L,
            retransmissions = 2L,
            reconnectionCount = 1,
            structuredTelemetrySeen = true
        )

        val restored = ProfileStoreCodec.decodeTelemetry(ProfileStoreCodec.encodeTelemetry(snapshot))
        assertEquals(MasterDnsConfigRules.HIGH_SPEED_PROFILE_ID, restored.profileId)
        assertEquals("CONNECTED", restored.connectionStatus)
        assertEquals(1, restored.requestedPacketDuplication)
        assertEquals(2, restored.requestedSetupDuplication)
        assertEquals(0.40, restored.estimatedDuplicationOverheadRatio, 0.001)
        assertEquals(1, restored.reconnectionCount)
    }
}
