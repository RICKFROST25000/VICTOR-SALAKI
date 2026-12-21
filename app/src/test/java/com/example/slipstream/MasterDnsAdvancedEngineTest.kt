package com.example.slipstream

import com.example.slipstream.core.config.DuplicationNegotiation
import com.example.slipstream.core.config.ErrorSeverity
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.MasterDnsConfig
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.ProfileCatalog
import com.example.slipstream.core.config.ProfileStoreCodec
import com.example.slipstream.core.config.TunnelErrorCode
import com.example.slipstream.core.config.VpnProfilePreset
import com.example.slipstream.core.engine.AdaptiveDuplicationController
import com.example.slipstream.core.engine.EngineEvent
import com.example.slipstream.core.engine.EngineEventParser
import com.example.slipstream.core.engine.NetworkRecoveryPolicy
import com.example.slipstream.core.engine.ProfileTelemetrySnapshot
import com.example.slipstream.core.engine.RecoveryState
import com.example.slipstream.core.engine.ResolverCompatibility
import com.example.slipstream.core.engine.ResolverDiagnostics
import com.example.slipstream.core.engine.ResolverHealthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MasterDnsAdvancedEngineTest {

    // ── Three-profile configuration ───────────────────────────────────────────

    @Test
    fun exactlyThreeProfiles_existAllDefaultToFourAndHighSpeedIsDefault() {
        assertEquals(3, VpnProfilePreset.entries.size)
        assertEquals(
            listOf("balanced", "high_speed", "high_reliability"),
            VpnProfilePreset.entries.map { it.id }
        )
        assertEquals(
            listOf("Balanced", "High Speed", "High Reliability"),
            VpnProfilePreset.entries.map { it.displayName }
        )
        assertEquals(VpnProfilePreset.HIGH_SPEED, VpnProfilePreset.DEFAULT)

        VpnProfilePreset.entries.forEach { preset ->
            assertEquals(4, preset.defaultPacketDuplication)
            assertEquals(4, preset.defaultSetupPacketDuplication)
        }

        // Legacy/removed profiles must NOT resolve to a fourth profile
        assertNull(VpnProfilePreset.fromId("mobile_network"))
        assertNull(VpnProfilePreset.fromId("data_saver"))
        assertNull(VpnProfilePreset.fromId("custom"))

        val defaultCatalog = ProfileStoreCodec.defaultCatalog()
        assertEquals(VpnProfilePreset.HIGH_SPEED, defaultCatalog.activePreset)
        assertEquals(3, defaultCatalog.profiles.size)
    }

    @Test
    fun profileCatalog_persistsIndependentlyAndRejectsFourthProfile() {
        var catalog = ProfileStoreCodec.defaultCatalog()
        val balancedEdited = catalog.profileFor(VpnProfilePreset.BALANCED).copy(
            domains = listOf("balanced.example.com"),
            packetDuplicationCount = 5,
            setupPacketDuplicationCount = 7
        )
        val reliabilityEdited = catalog.profileFor(VpnProfilePreset.HIGH_RELIABILITY).copy(
            domains = listOf("rel.example.com"),
            packetDuplicationCount = 6,
            setupPacketDuplicationCount = 8
        )
        catalog = catalog
            .withUpdatedProfile(VpnProfilePreset.BALANCED, balancedEdited)
            .withUpdatedProfile(VpnProfilePreset.HIGH_RELIABILITY, reliabilityEdited)
            .withActivePreset(VpnProfilePreset.BALANCED)

        // Inject an unauthorized 4th profile directly into the JSON payload
        val injectedJson = ProfileStoreCodec.encodeCatalog(catalog).replace(
            """"profiles":{""",
            """"profiles":{"custom":{"profileId":"custom","profileName":"Custom","packetDuplicationCount":9,"setupPacketDuplicationCount":12},"""
        )
        val restored = ProfileStoreCodec.decodeCatalog(injectedJson)

        assertEquals(3, restored.profiles.size)
        assertFalse(restored.profiles.containsKey("custom"))
        assertEquals(VpnProfilePreset.BALANCED, restored.activePreset)
        assertEquals(5, restored.profileFor(VpnProfilePreset.BALANCED).packetDuplicationCount)
        assertEquals(7, restored.profileFor(VpnProfilePreset.BALANCED).setupPacketDuplicationCount)
        assertEquals(listOf("balanced.example.com"), restored.profileFor(VpnProfilePreset.BALANCED).domains)
        // High Speed remains completely untouched at 4 / 4
        assertEquals(4, restored.profileFor(VpnProfilePreset.HIGH_SPEED).packetDuplicationCount)
        assertEquals(4, restored.profileFor(VpnProfilePreset.HIGH_SPEED).setupPacketDuplicationCount)
        // High Reliability preserved independently
        assertEquals(6, restored.profileFor(VpnProfilePreset.HIGH_RELIABILITY).packetDuplicationCount)
        assertEquals(8, restored.profileFor(VpnProfilePreset.HIGH_RELIABILITY).setupPacketDuplicationCount)
    }

    @Test
    fun legacyMigrations_restoreThreeProfilesAtFourFour() {
        val singleJson = """
            {"profileName":"High Speed","domains":["v.migrated.org"],"encryptionKey":"mig-key","packetDuplicationCount":1,"setupPacketDuplicationCount":2}
        """.trimIndent()
        val fromSingle = ProfileStoreCodec.migrateLegacySingleConfig(singleJson)
        assertNotNull(fromSingle)
        assertEquals(3, fromSingle!!.profiles.size)
        assertEquals(VpnProfilePreset.HIGH_SPEED, fromSingle.activePreset)
        VpnProfilePreset.entries.forEach { preset ->
            val cfg = fromSingle.profileFor(preset)
            assertEquals(listOf("v.migrated.org"), cfg.domains)
            assertEquals("mig-key", cfg.encryptionKey)
            assertEquals(4, cfg.packetDuplicationCount)
            assertEquals(4, cfg.setupPacketDuplicationCount)
        }

        val sixJson = """
            {
              "activePresetId": "mobile_network",
              "profiles": {
                "balanced": {"domains":["b.example.com"],"packetDuplicationCount":2,"setupPacketDuplicationCount":3},
                "high_speed": {"domains":["hs.example.com"],"packetDuplicationCount":1,"setupPacketDuplicationCount":2},
                "mobile_network": {"domains":["m.example.com"],"packetDuplicationCount":3,"setupPacketDuplicationCount":5}
              }
            }
        """.trimIndent()
        val fromSix = ProfileStoreCodec.migrateLegacySixProfileCatalog(sixJson)
        assertNotNull(fromSix)
        assertEquals(3, fromSix!!.profiles.size)
        assertEquals(VpnProfilePreset.HIGH_SPEED, fromSix.activePreset) // unknown legacy active falls back to High Speed
        assertEquals(listOf("b.example.com"), fromSix.profileFor(VpnProfilePreset.BALANCED).domains)
        assertEquals(4, fromSix.profileFor(VpnProfilePreset.BALANCED).packetDuplicationCount)
        assertEquals(4, fromSix.profileFor(VpnProfilePreset.BALANCED).setupPacketDuplicationCount)
        assertEquals(4, fromSix.profileFor(VpnProfilePreset.HIGH_RELIABILITY).packetDuplicationCount)
    }

    // ── Packet duplication & TOML ─────────────────────────────────────────────

    @Test
    fun tomlGeneration_emitsFourFourForAllThreeProfilesAndExcludesServerParam() {
        val vpn = LocalVpnConfig()
        VpnProfilePreset.entries.forEach { preset ->
            val cfg = MasterDnsConfigRules.defaultConfigFor(preset)
            val toml = MasterDnsConfigRules.buildClientToml(cfg, vpn, redactSecrets = true)
            assertTrue(toml.contains("# Profile: ${preset.displayName} (${preset.id})"))
            assertTrue(toml.contains("PACKET_DUPLICATION_COUNT = 4"))
            assertTrue(toml.contains("SETUP_PACKET_DUPLICATION_COUNT = 4"))
            assertFalse(toml.contains("PACKET_BLOCK_CONTROL_DUPLICATION"))
        }
    }

    @Test
    fun duplicationValidation_enforcesRangesAndSetupLowerBound() {
        assertTrue(MasterDnsConfigRules.validateDuplication(1, 1).isEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(4, 4).isEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(10, 12).isEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(0, 2).isNotEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(11, 12).isNotEmpty())
        assertTrue(MasterDnsConfigRules.validateDuplication(5, 4).isNotEmpty())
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
    fun serverNegotiation_capsRequestedFourWithoutMisrepresenting() {
        val capped = DuplicationNegotiation(
            requestedNormal = 4,
            requestedSetup = 4,
            serverMaxNormal = 2,
            serverMaxSetup = 3
        )
        assertEquals(4, capped.requestedNormal)
        assertEquals(4, capped.requestedSetup)
        assertEquals(2, capped.effectiveNormal)
        assertEquals(3, capped.effectiveSetup)
        assertTrue(capped.wasCapped)

        val uncapped = DuplicationNegotiation(
            requestedNormal = 4,
            requestedSetup = 4,
            serverMaxNormal = 6,
            serverMaxSetup = 8
        )
        assertEquals(4, uncapped.effectiveNormal)
        assertEquals(4, uncapped.effectiveSetup)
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

        repeat(5) { idx ->
            assertNull(
                ctrl.evaluate(
                    currentNormal = 1, currentSetup = 2,
                    profileMaxNormal = 4, profileMaxSetup = 4,
                    serverMaxNormal = 3, serverMaxSetup = 4,
                    lossRatio = 0.01, retransmissionRatio = 0.01, rttMs = 800.0,
                    nowMs = 1_000L + idx * 1_000L,
                    profileId = VpnProfilePreset.HIGH_SPEED.id
                )
            )
        }

        assertNull(ctrl.evaluate(1, 2, 4, 4, 3, 4, 0.15, 0.10, 90.0, 10_000L))
        assertNull(ctrl.evaluate(1, 2, 4, 4, 3, 4, 0.15, 0.10, 90.0, 11_000L))
        val up = ctrl.evaluate(1, 2, 4, 4, 3, 4, 0.15, 0.10, 90.0, 12_000L, profileId = "balanced")
        assertNotNull(up)
        assertEquals(2, up!!.newNormal)
        assertEquals("balanced", up.profileId)
        assertTrue(up.appliedViaRestart)

        assertNull(ctrl.evaluate(2, 2, 4, 4, 3, 4, 0.25, 0.20, 90.0, 15_000L))
        assertNull(ctrl.evaluate(2, 2, 4, 4, 3, 4, 0.25, 0.20, 90.0, 16_000L))
        assertNull(ctrl.evaluate(2, 2, 4, 4, 3, 4, 0.25, 0.20, 90.0, 17_000L))

        val upToCap = ctrl.evaluate(2, 2, 4, 4, 3, 4, 0.25, 0.20, 90.0, 25_000L)
        assertNotNull(upToCap)
        assertEquals(3, upToCap!!.newNormal)
        repeat(4) { i ->
            assertNull(ctrl.evaluate(3, 3, 4, 4, 3, 4, 0.30, 0.30, 90.0, 40_000L + i * 1_000L))
        }

        assertNull(ctrl.evaluate(3, 3, 4, 4, 3, 4, 0.0, 0.0, 40.0, 50_000L))
        assertNull(ctrl.evaluate(3, 3, 4, 4, 3, 4, 0.0, 0.0, 40.0, 51_000L))
        assertNull(ctrl.evaluate(3, 3, 4, 4, 3, 4, 0.0, 0.0, 40.0, 52_000L))
        val down = ctrl.evaluate(3, 3, 4, 4, 3, 4, 0.0, 0.0, 40.0, 53_000L)
        assertNotNull(down)
        assertEquals(2, down!!.newNormal)
    }

    // ── Error classification & secret redaction ───────────────────────────────

    @Test
    fun structuredIpcParser_classifiesAllErrorsWithSeverityActionAndRedactsSecrets() {
        val secretKey = "ultra-secret-enc-key"
        val secretPass = "ultra-secret-socks-pass"

        val errCases = mapOf(
            "DNS_FAILURE" to (TunnelErrorCode.DNS_FAILURE to ErrorSeverity.ERROR),
            "ENCRYPTION_MISMATCH" to (TunnelErrorCode.ENCRYPTION_MISMATCH to ErrorSeverity.CRITICAL),
            "SESSION_TIMEOUT" to (TunnelErrorCode.SESSION_TIMEOUT to ErrorSeverity.WARNING),
            "NETWORK_CHANGED" to (TunnelErrorCode.NETWORK_CHANGED to ErrorSeverity.WARNING),
            "RESOLVER_UNAVAILABLE" to (TunnelErrorCode.RESOLVER_UNAVAILABLE to ErrorSeverity.ERROR),
            "SOCKS5_FAILURE" to (TunnelErrorCode.SOCKS5_FAILURE to ErrorSeverity.ERROR),
            "TUNNEL_PROCESS_FAILURE" to (TunnelErrorCode.TUNNEL_PROCESS_FAILURE to ErrorSeverity.CRITICAL)
        )
        errCases.forEach { (wire, expectedPair) ->
            val raw = """{"type":"error","code":"$wire","message":"boom key=$secretKey pass=$secretPass","profile_id":"high_speed","timestamp_ms":100}"""
            val ev = EngineEventParser.parseLine(raw, secretKey, secretPass) as EngineEvent.ErrorEvent
            assertEquals(expectedPair.first, ev.code)
            assertEquals(expectedPair.second, ev.severity)
            assertTrue(ev.recommendedAction.isNotBlank())
            assertEquals("high_speed", ev.profileId)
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
            """{"type":"stats","upload_bps":12000,"download_bps":48000,"total_upload_bytes":1000,"total_download_bytes":4000,"original_packets":100,"transmitted_copies":400,"retransmissions":5,"avg_latency_ms":65.0,"p50_latency_ms":60.0,"p95_latency_ms":110.0,"packet_loss_ratio":0.04,"healthy_resolvers":2,"total_resolvers":3,"failed_resolvers":1,"active_resolver":"1.1.1.1:53"}"""
        ) as EngineEvent.StatsEvent
        assertEquals(100L, stats.originalPackets)
        assertEquals(400L, stats.transmittedCopies)
        assertEquals(2, stats.healthyResolvers)
        assertEquals(1, stats.failedResolvers)
        assertEquals("1.1.1.1:53", stats.activeResolver)

        assertNull(EngineEventParser.parseLine("plain text log line"))
    }

    // ── Resolver monitoring ───────────────────────────────────────────────────

    @Test
    fun resolverDiagnostics_separatesDnsOnlyFromTunnelAndTracksRecoveryTime() {
        val dnsOnly = ResolverDiagnostics.recordDnsProbe(
            existing = null,
            resolverAddress = "1.1.1.1:53",
            dnsOk = true,
            rttMs = 32.0,
            nowMs = 1_000L
        )
        assertEquals(ResolverCompatibility.DNS_ONLY, dnsOnly.compatibility)
        assertEquals(ResolverHealthState.TESTING, dnsOnly.healthState)
        assertFalse(dnsOnly.tunnelSessionOk)
        assertFalse(dnsOnly.trafficForwardingOk)

        // Three consecutive failures mark it UNAVAILABLE
        var rec = dnsOnly
        repeat(3) { idx ->
            rec = ResolverDiagnostics.recordDnsProbe(
                existing = rec,
                resolverAddress = "1.1.1.1:53",
                dnsOk = false,
                rttMs = 0.0,
                nowMs = 2_000L + idx * 1_000L
            )
        }
        assertEquals(ResolverHealthState.UNAVAILABLE, rec.healthState)
        assertEquals(3, rec.failureCount)

        // Verified tunnel + traffic forwarding promotes to HEALTHY and computes recovery time
        val verified = ResolverDiagnostics.recordEngineHealth(
            existing = rec,
            event = EngineEvent.ResolverHealthEvent(
                resolverAddress = "1.1.1.1:53",
                dnsAvailable = true,
                dnsSuccessRate = 0.8,
                tunnelInitSuccessRate = 0.9,
                tunnelSessionOk = true,
                trafficForwardingOk = true,
                avgRttMs = 58.0,
                packetLossRatio = 0.03,
                retransmissions = 2L,
                uploadBps = 20_000L,
                downloadBps = 95_000L,
                uploadMtu = 132,
                downloadMtu = 224,
                timestampMs = 10_000L
            ),
            fallbackNowMs = 10_000L
        )
        assertEquals(ResolverCompatibility.TUNNEL_VERIFIED, verified.compatibility)
        assertEquals(ResolverHealthState.HEALTHY, verified.healthState)
        assertTrue(verified.trafficForwardingOk)
        assertEquals(132, verified.uploadMtu)
        assertEquals(224, verified.downloadMtu)
        assertEquals(6_000L, verified.recoveryTimeMs)

        val encoded = ProfileStoreCodec.encodeResolverHistory(mapOf("1.1.1.1:53" to verified))
        val decoded = ProfileStoreCodec.decodeResolverHistory(encoded)
        assertEquals(ResolverHealthState.HEALTHY, decoded["1.1.1.1:53"]?.healthState)
        assertEquals(5, decoded["1.1.1.1:53"]?.samples?.size)
    }

    // ── Network recovery ──────────────────────────────────────────────────────

    @Test
    fun networkRecoveryPolicy_enforcesBackoffDuplicateGuardStatesAndReset() {
        val policy = NetworkRecoveryPolicy(
            initialDelayMs = 1_000L,
            maxDelayMs = 4_000L,
            multiplier = 2.0,
            maxAttempts = 4
        )
        assertEquals(RecoveryState.IDLE, policy.state)
        policy.updateState(RecoveryState.NETWORK_CHANGED)
        assertEquals(RecoveryState.NETWORK_CHANGED, policy.state)

        assertEquals(1_000L, policy.beginAttempt())
        assertNull("Duplicate in-flight attempt must be rejected", policy.beginAttempt())
        policy.onAttemptFinished(succeeded = false)
        assertEquals(RecoveryState.RECOVERY_FAILED, policy.state)

        assertEquals(2_000L, policy.beginAttempt())
        policy.onAttemptFinished(succeeded = false)

        assertEquals(4_000L, policy.beginAttempt())
        policy.onAttemptFinished(succeeded = false)

        assertEquals(4_000L, policy.beginAttempt())
        policy.onAttemptFinished(succeeded = false)

        assertNull("Exceeding maxAttempts must pause auto-recovery", policy.beginAttempt())

        policy.reset()
        assertEquals(RecoveryState.IDLE, policy.state)
        assertEquals(1_000L, policy.beginAttempt())
        policy.onAttemptFinished(succeeded = true)
        assertEquals(0, policy.attemptCount)
        assertEquals(RecoveryState.TUNNEL_RECOVERED, policy.state)
    }

    // ── Independent telemetry ─────────────────────────────────────────────────

    @Test
    fun independentThreeProfileTelemetry_tracksSpeedsOverheadRecoveryAndUnavailableFields() {
        val defaults = ProfileStoreCodec.defaultTelemetryMap()
        assertEquals(3, defaults.size)
        // Unmeasured metrics must be null (Unavailable), never fabricated zeros
        val fresh = defaults[VpnProfilePreset.BALANCED.id]!!
        assertNull(fresh.uploadBps)
        assertNull(fresh.downloadBps)
        assertNull(fresh.estimatedDuplicationOverheadRatio)
        assertNull(fresh.avgRecoveryTimeMs)

        val highSpeedStats = defaults[VpnProfilePreset.HIGH_SPEED.id]!!
            .withSpeedSample(10_000L, 40_000L)
            .withSpeedSample(30_000L, 80_000L)
            .withRecoveryOutcome(succeeded = true, durationMs = 1_200L, reason = "Wi-Fi → Mobile", timestampMs = 5_000L)
            .withRecoveryOutcome(succeeded = false, durationMs = 4_000L, reason = "Timeout", timestampMs = 9_000L)
            .copy(
                connectionStatus = "CONNECTED",
                originalPackets = 100L,
                transmittedCopies = 400L,
                retransmissions = 3L,
                structuredTelemetrySeen = true
            )

        val reliabilityStats = defaults[VpnProfilePreset.HIGH_RELIABILITY.id]!!.copy(
            connectionStatus = "DISCONNECTED",
            originalPackets = 50L,
            transmittedCopies = 150L,
            structuredTelemetrySeen = true
        )

        val map = defaults.toMutableMap().apply {
            put(VpnProfilePreset.HIGH_SPEED.id, highSpeedStats)
            put(VpnProfilePreset.HIGH_RELIABILITY.id, reliabilityStats)
            put("custom", ProfileTelemetrySnapshot(profileId = "custom")) // must be dropped
        }

        val restored = ProfileStoreCodec.decodeTelemetryMap(ProfileStoreCodec.encodeTelemetryMap(map))
        assertEquals(3, restored.size)
        assertFalse(restored.containsKey("custom"))

        val hs = restored[VpnProfilePreset.HIGH_SPEED.id]!!
        assertEquals(20_000L, hs.avgUploadBps)
        assertEquals(30_000L, hs.peakUploadBps)
        assertEquals(60_000L, hs.avgDownloadBps)
        assertEquals(80_000L, hs.peakDownloadBps)
        assertEquals(3.0, hs.estimatedDuplicationOverheadRatio!!, 0.001)
        assertEquals(2, hs.totalReconnectAttempts)
        assertEquals(1, hs.successfulReconnections)
        assertEquals(1, hs.failedReconnections)
        assertEquals(1_200L, hs.avgRecoveryTimeMs)

        val rel = restored[VpnProfilePreset.HIGH_RELIABILITY.id]!!
        assertEquals(2.0, rel.estimatedDuplicationOverheadRatio!!, 0.001)
        assertEquals(0, rel.totalReconnectAttempts)

        // Balanced remained isolated and unmeasured
        assertNull(restored[VpnProfilePreset.BALANCED.id]!!.uploadBps)
        assertEquals("DISCONNECTED", restored[VpnProfilePreset.BALANCED.id]!!.connectionStatus)
    }
}
