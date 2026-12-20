package com.example.slipstream

import com.example.slipstream.core.config.AddressFamily
import com.example.slipstream.core.config.ClientProfile
import com.example.slipstream.core.config.CongestionControlOption
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.ResolverHealth
import com.example.slipstream.core.config.ResolverMode
import com.example.slipstream.core.config.ResolverPolicyEngine
import com.example.slipstream.core.config.ResolverSpec
import com.example.slipstream.core.config.Sip003Parser
import com.example.slipstream.core.config.SlipstreamConfigRules
import com.example.slipstream.core.dns.Base32Codec
import com.example.slipstream.core.dns.Dotifier
import com.example.slipstream.core.dns.VectorVerifier
import com.example.slipstream.vpn.SlipstreamProcessManager
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SlipstreamCodecAndConfigTest {
    @Test
    fun base32_roundTripAndDotStripping() {
        val raw = "hello".toByteArray(Charsets.UTF_8)
        assertEquals("NBSWY3DP", Base32Codec.encode(raw))
        val decoded = Base32Codec.decode("nbsw.y3dp") as Base32Codec.DecodeResult.Ok
        assertArrayEquals(raw, decoded.bytes)
    }

    @Test
    fun dotifier_skipsTrailingDot() {
        val exact57 = "A".repeat(57)
        assertEquals(exact57, Dotifier.dotify(exact57))
        assertFalse(Dotifier.dotify(exact57).endsWith('.'))
        val exact114 = "A".repeat(114)
        assertEquals("$exact57.$exact57", Dotifier.dotify(exact114))
    }

    @Test
    fun goldenVectors_passAllFixtures() {
        val candidates = listOf(
            File("src/main/assets/dns-vectors.json"),
            File("app/src/main/assets/dns-vectors.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("dns-vectors.json not found in test working dir")
        val summary = VectorVerifier.verifyJson(file.readText())
        assertTrue("Expected at least 1 golden vector", summary.total > 0)
        assertEquals(
            "Failed vectors: ${summary.results.filter { !it.passed }.map { "${it.name}: ${it.detail}" }}",
            0,
            summary.failed
        )
    }

    @Test
    fun sip003_parsesEscapesAndBareAuthoritative() {
        val opts = Sip003Parser.parsePluginOptions("""authoritative;mode=http\;tcp;path=dir\\file\=a""")
            .getOrThrow()
        assertEquals(3, opts.size)
        assertEquals("authoritative", opts[0].key)
        assertEquals("", opts[0].value)
        assertEquals("http;tcp", opts[1].value)
        assertEquals("""dir\file=a""", opts[2].value)
    }

    @Test
    fun mtuAndResolverParsing_matchRustRules() {
        assertEquals(145, SlipstreamConfigRules.computeClientMtu("test.com").getOrThrow())
        val spec = SlipstreamConfigRules.parseResolverWithMtu("[2001:db8::1]:5353@1200", ResolverMode.AUTHORITATIVE, "r1")
            .getOrThrow()
        assertEquals("2001:db8::1", spec.host)
        assertEquals(5353, spec.port)
        assertEquals(1200, spec.mtuOverride)
    }

    @Test
    fun resolverPolicyAndPacing_matchRustFormulas() {
        val scoreHealthy = ResolverPolicyEngine.compositeScore(20_000.0, 0.0)
        val scoreLossy = ResolverPolicyEngine.compositeScore(20_000.0, 0.10)
        assertTrue(scoreHealthy > scoreLossy)
        assertEquals(
            ResolverHealth.STANDBY,
            ResolverPolicyEngine.evaluateHealth(ResolverHealth.ACTIVE, false, 0, 3, 0)
        )
        assertTrue(ResolverPolicyEngine.shouldDuplicateSetupPackets(0.05))
        val snap = ResolverPolicyEngine.computePacingBudget(100_000L, 50_000L, 20_000L, 50_000L, 140)
        assertEquals(1.25, snap.gain, 0.001)
        assertTrue(snap.targetQps > 800.0)
    }

    @Test
    fun processManager_buildsVerifiedClientArgs() {
        val profile = ClientProfile(
            profileName = "Test VPS",
            domain = "t.example.com.",
            resolvers = listOf(
                ResolverSpec("r1", "1.1.1.1", 53, AddressFamily.V4, ResolverMode.RECURSIVE),
                ResolverSpec("r2", "2001:db8::1", 5353, AddressFamily.V6, ResolverMode.AUTHORITATIVE, 1200)
            ),
            congestionControl = CongestionControlOption.BBR,
            keepAliveIntervalMs = 250,
            gsoEnabled = true,
            debugPoll = true,
            debugStreams = false
        )

        val args = SlipstreamProcessManager.buildClientArgs(
            profile = profile,
            localPort = 10808,
            certFilePath = "/data/user/0/app/files/certs/pinned.pem"
        )

        assertEquals(
            listOf(
                "--tcp-listen-host", "127.0.0.1",
                "--tcp-listen-port", "10808",
                "--domain", "t.example.com",
                "--resolver", "1.1.1.1:53",
                "--authoritative", "[2001:db8::1]:5353@1200",
                "--congestion-control", "bbr",
                "--keep-alive-interval", "250",
                "--cert", "/data/user/0/app/files/certs/pinned.pem",
                "--gso",
                "--debug-poll"
            ),
            args
        )
    }

    @Test
    fun configValidation_enforcesSeparatedClientAndLocalVpnRules() {
        val validClient = ClientProfile()
        val validVpn = LocalVpnConfig()
        assertTrue(SlipstreamConfigRules.validate(validClient, validVpn).isEmpty())

        val badVpn = validVpn.copy(localTcpPort = 0, hevUdpMode = "invalid", socksUsername = "alice", socksPassword = "")
        val errors = SlipstreamConfigRules.validate(validClient, badVpn)
        assertTrue(errors.any { it.contains("Local loopback port") })
        assertTrue(errors.any { it.contains("HEV UDP mode") })
        assertTrue(errors.any { it.contains("SOCKS5 password") })
    }
}
