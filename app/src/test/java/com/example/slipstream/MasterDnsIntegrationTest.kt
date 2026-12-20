package com.example.slipstream

import com.example.slipstream.core.config.AddressFamily
import com.example.slipstream.core.config.LocalVpnConfig
import com.example.slipstream.core.config.MasterDnsCompression
import com.example.slipstream.core.config.MasterDnsConfig
import com.example.slipstream.core.config.MasterDnsConfigRules
import com.example.slipstream.core.config.MasterDnsEncryptionMethod
import com.example.slipstream.core.config.MasterDnsLogLevel
import com.example.slipstream.core.config.ResolverBalancingStrategy
import com.example.slipstream.core.config.ResolverHealth
import com.example.slipstream.core.config.ResolverPolicyEngine
import com.example.slipstream.core.config.ResolverSpec
import com.example.slipstream.core.config.TunnelErrorCode
import com.example.slipstream.core.dns.Base32Codec
import com.example.slipstream.core.dns.Dotifier
import com.example.slipstream.core.dns.VectorVerifier
import com.example.slipstream.vpn.HevConfigWriter
import com.example.slipstream.vpn.HevVpnConfig
import com.example.slipstream.vpn.MasterDnsVPNProcessManager
import com.example.slipstream.vpn.Socks5Probe
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MasterDnsIntegrationTest {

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
    fun resolverPolicyAndPacing_matchFormulas() {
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
    fun masterDnsValidation_reportsExpectedErrorCodes() {
        val valid = MasterDnsConfig(encryptionKey = "super-secret-key")
        val validVpn = LocalVpnConfig(localSocksHost = "127.0.0.1", localSocksPort = 18000)
        val okResult = MasterDnsConfigRules.validate(valid, validVpn)
        assertTrue(okResult.errors.isEmpty())
        assertNull(okResult.primaryErrorCode)

        val missingKey = MasterDnsConfigRules.validate(valid.copy(encryptionKey = ""), validVpn)
        assertEquals(TunnelErrorCode.ENCRYPTION_MISMATCH, missingKey.primaryErrorCode)

        val missingDomain = MasterDnsConfigRules.validate(valid.copy(domains = emptyList()), validVpn)
        assertEquals(TunnelErrorCode.DNS_FAILURE, missingDomain.primaryErrorCode)

        val duplicateResolver = MasterDnsConfigRules.validate(
            valid.copy(
                resolvers = listOf(
                    ResolverSpec("r1", "1.1.1.1", 53, AddressFamily.V4),
                    ResolverSpec("r2", "1.1.1.1", 53, AddressFamily.V4)
                )
            ),
            validVpn
        )
        assertEquals(TunnelErrorCode.DNS_FAILURE, duplicateResolver.primaryErrorCode)
        assertTrue(duplicateResolver.errors.any { it.contains("Duplicate resolver") })

        val badHost = MasterDnsConfigRules.validate(valid, validVpn.copy(localSocksHost = "10.0.0.1"))
        assertEquals(TunnelErrorCode.SOCKS5_UNAVAILABLE, badHost.primaryErrorCode)

        val badPort = MasterDnsConfigRules.validate(valid, validVpn.copy(localSocksPort = 0))
        assertEquals(TunnelErrorCode.SOCKS5_UNAVAILABLE, badPort.primaryErrorCode)

        val missingAuth = MasterDnsConfigRules.validate(
            valid,
            validVpn.copy(socksAuthEnabled = true, socksUsername = "alice", socksPassword = "")
        )
        assertEquals(TunnelErrorCode.SOCKS5_UNAVAILABLE, missingAuth.primaryErrorCode)
    }

    @Test
    fun clientTomlResolversAndCli_matchUpstreamContractAndRedactSecrets() {
        val cfg = MasterDnsConfig(
            domains = listOf("v.example.com."),
            resolvers = listOf(
                ResolverSpec("r1", "1.1.1.1", 53, AddressFamily.V4),
                ResolverSpec("r2", "2001:4860:4860::8888", 5353, AddressFamily.V6)
            ),
            encryptionMethod = MasterDnsEncryptionMethod.AES_256_GCM,
            encryptionKey = "my-secret-enc-key",
            uploadCompression = MasterDnsCompression.ZSTD,
            downloadCompression = MasterDnsCompression.LZ4,
            resolverBalancingStrategy = ResolverBalancingStrategy.COMMON_SCORE_RANKING,
            logLevel = MasterDnsLogLevel.DEBUG
        )
        val vpn = LocalVpnConfig(
            localSocksHost = "127.0.0.1",
            localSocksPort = 18000,
            socksAuthEnabled = true,
            socksUsername = "mobile",
            socksPassword = "my-socks-password"
        )

        val rawToml = MasterDnsConfigRules.buildClientToml(cfg, vpn, redactSecrets = false)
        assertTrue(rawToml.contains("""DOMAINS = ["v.example.com"]"""))
        assertTrue(rawToml.contains("""PROTOCOL_TYPE = "SOCKS5""""))
        assertTrue(rawToml.contains("""LISTEN_IP = "127.0.0.1""""))
        assertTrue(rawToml.contains("LISTEN_PORT = 18000"))
        assertTrue(rawToml.contains("SOCKS5_AUTH = true"))
        assertTrue(rawToml.contains("""SOCKS5_USER = "mobile""""))
        assertTrue(rawToml.contains("""SOCKS5_PASS = "my-socks-password""""))
        assertTrue(rawToml.contains("DATA_ENCRYPTION_METHOD = 5"))
        assertTrue(rawToml.contains("""ENCRYPTION_KEY = "my-secret-enc-key""""))
        assertTrue(rawToml.contains("UPLOAD_COMPRESSION_TYPE = 1"))
        assertTrue(rawToml.contains("DOWNLOAD_COMPRESSION_TYPE = 2"))
        assertTrue(rawToml.contains("RESOLVER_BALANCING_STRATEGY = 9"))
        assertTrue(rawToml.contains("""LOG_LEVEL = "DEBUG""""))

        val redactedToml = MasterDnsConfigRules.buildClientToml(cfg, vpn, redactSecrets = true)
        assertFalse(redactedToml.contains("my-secret-enc-key"))
        assertFalse(redactedToml.contains("my-socks-password"))
        assertTrue(redactedToml.contains("""ENCRYPTION_KEY = "<REDACTED>""""))
        assertTrue(redactedToml.contains("""SOCKS5_PASS = "<REDACTED>""""))

        val resolversTxt = MasterDnsConfigRules.buildResolversTxt(cfg)
        assertEquals("1.1.1.1:53\n[2001:4860:4860::8888]:5353\n", resolversTxt)

        val args = MasterDnsVPNProcessManager.buildClientArgs(
            configFilePath = "/data/user/0/app/files/masterdnsvpn/client_config.toml",
            resolversFilePath = "/data/user/0/app/files/masterdnsvpn/client_resolvers.txt"
        )
        assertEquals(
            listOf(
                "-config", "/data/user/0/app/files/masterdnsvpn/client_config.toml",
                "-resolvers", "/data/user/0/app/files/masterdnsvpn/client_resolvers.txt"
            ),
            args
        )
        assertFalse(args.any { it.contains("my-secret-enc-key") || it.contains("my-socks-password") })
    }

    @Test
    fun secretRedactionAndErrorClassification_coverAllRuntimeCases() {
        val redacted = MasterDnsConfigRules.redactSecrets(
            line = "startup encryption_key=topsecret123 socks5_pass: passw0rd99 literal=topsecret123",
            encryptionKey = "topsecret123",
            socksPassword = "passw0rd99"
        )
        assertFalse(redacted.contains("topsecret123"))
        assertFalse(redacted.contains("passw0rd99"))

        assertEquals(
            TunnelErrorCode.ENCRYPTION_MISMATCH,
            MasterDnsConfigRules.classifyLogError("ERROR failed to decrypt packet: invalid tag")
        )
        assertEquals(
            TunnelErrorCode.DNS_FAILURE,
            MasterDnsConfigRules.classifyLogError("WARN resolver failed: NXDOMAIN for v.example.com")
        )
        assertEquals(
            TunnelErrorCode.SESSION_TIMEOUT,
            MasterDnsConfigRules.classifyLogError("ERROR handshake timeout while establishing session")
        )
        assertEquals(
            TunnelErrorCode.NETWORK_CHANGED,
            MasterDnsConfigRules.classifyLogError("ERROR connect: network is unreachable")
        )
        assertEquals(
            TunnelErrorCode.SOCKS5_UNAVAILABLE,
            MasterDnsConfigRules.classifyLogError("FATAL bind tcp 127.0.0.1:18000: address already in use")
        )
        assertNull(MasterDnsConfigRules.classifyLogError("INFO client connected cleanly"))
    }

    @Test
    fun abiDetectionAndElfMagic_workAccurately() {
        assertEquals("arm64-v8a", MasterDnsVPNProcessManager.detectPreferredAbi(arrayOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("armeabi-v7a", MasterDnsVPNProcessManager.detectPreferredAbi(arrayOf("x86", "armeabi-v7a")))
        assertEquals("arm64-v8a", MasterDnsVPNProcessManager.detectPreferredAbi(arrayOf("x86_64")))

        val elfFile = File.createTempFile("masterdns-elf", ".so")
        val txtFile = File.createTempFile("masterdns-txt", ".so")
        try {
            elfFile.writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0))
            txtFile.writeText("not an elf binary")
            assertTrue(MasterDnsVPNProcessManager.hasElfMagic(elfFile))
            assertFalse(MasterDnsVPNProcessManager.hasElfMagic(txtFile))
        } finally {
            elfFile.delete()
            txtFile.delete()
        }
    }

    @Test
    fun hevConfigWriter_targetsLoopback18000AndRejectsRemoteHost() {
        val yaml = HevConfigWriter.buildYaml(HevVpnConfig(localSocksHost = "127.0.0.1", localSocksPort = 18000))
        assertTrue(yaml.contains("address: '127.0.0.1'"))
        assertTrue(yaml.contains("port: 18000"))
        assertTrue(yaml.contains("udp: 'tcp'"))

        val rejected = runCatching {
            HevConfigWriter.buildYaml(HevVpnConfig(localSocksHost = "8.8.8.8", localSocksPort = 18000))
        }
        assertTrue(rejected.isFailure)
    }

    @Test
    fun socks5Probe_noAuthSuccess() {
        withLocalServer(
            handler = { socket ->
                val input = DataInputStream(socket.getInputStream())
                val out = socket.getOutputStream()
                val ver = input.readUnsignedByte()
                val nMethods = input.readUnsignedByte()
                val methods = ByteArray(nMethods)
                input.readFully(methods)
                assertEquals(5, ver)
                assertTrue(methods.contains(0x00))
                out.write(byteArrayOf(0x05, 0x00))
                out.flush()
            }
        ) { port ->
            val result = Socks5Probe.probeHandshake("127.0.0.1", port, timeoutMs = 1500)
            assertTrue(result.tcpReachable)
            assertTrue(result.handshakeOk)
            assertEquals(0, result.selectedMethod)
        }
    }

    @Test
    fun socks5Probe_rfc1929AuthSuccessAndRejection() {
        // Success case
        withLocalServer(
            handler = { socket ->
                val input = DataInputStream(socket.getInputStream())
                val out = socket.getOutputStream()
                input.readUnsignedByte()
                val n = input.readUnsignedByte()
                input.readFully(ByteArray(n))
                out.write(byteArrayOf(0x05, 0x02))
                out.flush()

                val authVer = input.readUnsignedByte()
                val uLen = input.readUnsignedByte()
                val user = ByteArray(uLen).also { input.readFully(it) }.toString(Charsets.UTF_8)
                val pLen = input.readUnsignedByte()
                val pass = ByteArray(pLen).also { input.readFully(it) }.toString(Charsets.UTF_8)
                val ok = authVer == 1 && user == "alice" && pass == "secret123"
                out.write(byteArrayOf(0x01, if (ok) 0x00 else 0x01))
                out.flush()
            }
        ) { port ->
            val passed = Socks5Probe.probeHandshake("127.0.0.1", port, "alice", "secret123", timeoutMs = 1500)
            assertTrue(passed.handshakeOk)
            assertEquals(true, passed.authOk)
        }

        // Rejection case
        withLocalServer(
            handler = { socket ->
                val input = DataInputStream(socket.getInputStream())
                val out = socket.getOutputStream()
                input.readUnsignedByte()
                val n = input.readUnsignedByte()
                input.readFully(ByteArray(n))
                out.write(byteArrayOf(0x05, 0x02))
                out.flush()
                input.readUnsignedByte()
                val uLen = input.readUnsignedByte()
                input.readFully(ByteArray(uLen))
                val pLen = input.readUnsignedByte()
                input.readFully(ByteArray(pLen))
                out.write(byteArrayOf(0x01, 0x01))
                out.flush()
            }
        ) { port ->
            val denied = Socks5Probe.probeHandshake("127.0.0.1", port, "alice", "wrong", timeoutMs = 1500)
            assertTrue(denied.tcpReachable)
            assertFalse(denied.handshakeOk)
            assertEquals(false, denied.authOk)
        }
    }

    @Test
    fun socks5Probe_rejectsBadVersionAndClosedPort() {
        withLocalServer(
            handler = { socket ->
                val out = socket.getOutputStream()
                out.write(byteArrayOf(0x04, 0x00))
                out.flush()
            }
        ) { port ->
            val res = Socks5Probe.probeHandshake("127.0.0.1", port, timeoutMs = 1500)
            assertTrue(res.tcpReachable)
            assertFalse(res.handshakeOk)
        }

        val unusedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val closed = Socks5Probe.probeHandshake("127.0.0.1", unusedPort, timeoutMs = 500)
        assertFalse(closed.tcpReachable)
        assertFalse(closed.handshakeOk)
    }

    @Test
    fun localLoopbackTcpForwarding_roundTripsBytes() {
        withLocalServer(
            handler = { socket ->
                val buf = ByteArray(64)
                val read = socket.getInputStream().read(buf)
                if (read > 0) {
                    socket.getOutputStream().write(buf, 0, read)
                    socket.getOutputStream().flush()
                }
            }
        ) { port ->
            Socket("127.0.0.1", port).use { client ->
                client.soTimeout = 1500
                val payload = "masterdnsvpn-loopback-ok".toByteArray(Charsets.UTF_8)
                client.getOutputStream().write(payload)
                client.getOutputStream().flush()
                val echoed = ByteArray(payload.size)
                DataInputStream(client.getInputStream()).readFully(echoed)
                assertArrayEquals(payload, echoed)
            }
        }
    }

    @Test
    fun cliPreviewAndResolverHealth_coverRemainingContracts() {
        val preview = MasterDnsConfigRules.buildCliPreview(
            configPath = "/data/files/client_config.toml",
            resolversPath = "/data/files/client_resolvers.txt"
        )
        assertEquals(
            "masterdnsvpn-client -config /data/files/client_config.toml -resolvers /data/files/client_resolvers.txt",
            preview
        )
        assertFalse(preview.contains("ENCRYPTION_KEY"))

        assertEquals(
            ResolverHealth.DISABLED,
            ResolverPolicyEngine.evaluateHealth(ResolverHealth.ACTIVE, false, 8, 0, 0)
        )
        assertEquals(
            ResolverHealth.ACTIVE,
            ResolverPolicyEngine.evaluateHealth(ResolverHealth.STANDBY, false, 0, 0, 5)
        )
        assertEquals(
            ResolverHealth.ACTIVE,
            ResolverPolicyEngine.evaluateHealth(ResolverHealth.DISABLED, true, 12, 10, 0)
        )
    }

    @Test
    fun processLifecycle_startsRedactsLogsClassifiesErrorAndTerminates() {
        val secretKey = "unit-test-encryption-key-99"
        val secretPass = "unit-test-socks-pass-88"
        val proc = ProcessBuilder(
            "/bin/sh", "-c",
            "echo \"INFO started encryption_key=$secretKey socks5_pass=$secretPass\"; " +
                "echo \"ERROR failed to decrypt packet: invalid tag\" 1>&2; " +
                "sleep 10"
        )
            .redirectErrorStream(true)
            .start()

        val lines = mutableListOf<String>()
        var detected: TunnelErrorCode? = null
        try {
            assertTrue(proc.isAlive)
            proc.inputStream.bufferedReader().useLines { seq ->
                seq.take(2).forEach { raw ->
                    lines.add(MasterDnsConfigRules.redactSecrets(raw, secretKey, secretPass))
                    if (detected == null) {
                        detected = MasterDnsConfigRules.classifyLogError(raw)
                    }
                }
            }
            assertEquals(2, lines.size)
            assertFalse(lines.any { it.contains(secretKey) || it.contains(secretPass) })
            assertEquals(TunnelErrorCode.ENCRYPTION_MISMATCH, detected)
        } finally {
            proc.destroy()
            if (!proc.waitFor(1, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                proc.waitFor(1, TimeUnit.SECONDS)
            }
        }
        assertFalse(proc.isAlive)
    }

    private fun withLocalServer(handler: (Socket) -> Unit, block: (Int) -> Unit) {
        val executor = Executors.newSingleThreadExecutor()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val future = executor.submit {
                server.accept().use { client ->
                    handler(client)
                }
            }
            try {
                block(port)
                future.get(3, TimeUnit.SECONDS)
            } finally {
                executor.shutdownNow()
            }
        }
    }
}
