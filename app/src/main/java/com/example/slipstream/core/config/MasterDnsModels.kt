package com.example.slipstream.core.config

import kotlinx.serialization.Serializable

/**
 * Machine-readable error classifications for MasterDnsVPN + HEV orchestration and diagnostics.
 */
@Serializable
enum class TunnelErrorCode(val label: String) {
    DNS_FAILURE("DNS_FAILURE"),
    ENCRYPTION_MISMATCH("ENCRYPTION_MISMATCH"),
    SESSION_TIMEOUT("SESSION_TIMEOUT"),
    NETWORK_CHANGED("NETWORK_CHANGED"),
    RESOLVER_UNAVAILABLE("RESOLVER_UNAVAILABLE"),
    SOCKS5_FAILURE("SOCKS5_FAILURE"),
    TUNNEL_PROCESS_FAILURE("TUNNEL_PROCESS_FAILURE"),
    SOCKS5_UNAVAILABLE("SOCKS5_UNAVAILABLE"),
    HEV_START_FAILED("HEV_START_FAILED"),
    MASTERDNSVPN_PROCESS_FAILED("MASTERDNSVPN_PROCESS_FAILED");

    companion object {
        fun fromWireCode(raw: String): TunnelErrorCode? = when (raw.trim().uppercase()) {
            "DNS_FAILURE" -> DNS_FAILURE
            "ENCRYPTION_MISMATCH" -> ENCRYPTION_MISMATCH
            "SESSION_TIMEOUT" -> SESSION_TIMEOUT
            "NETWORK_CHANGED" -> NETWORK_CHANGED
            "RESOLVER_UNAVAILABLE", "NO_HEALTHY_RESOLVER" -> RESOLVER_UNAVAILABLE
            "SOCKS5_FAILURE" -> SOCKS5_FAILURE
            "SOCKS5_UNAVAILABLE" -> SOCKS5_UNAVAILABLE
            "TUNNEL_PROCESS_FAILURE" -> TUNNEL_PROCESS_FAILURE
            "HEV_START_FAILED" -> HEV_START_FAILED
            "MASTERDNSVPN_PROCESS_FAILURE" -> MASTERDNSVPN_PROCESS_FAILED
            else -> null
        }
    }
}

/**
 * Tracks requested client duplication counts against VPS-advertised session limits.
 * Client duplication is strictly distinct from server-side `PACKET_BLOCK_CONTROL_DUPLICATION`.
 */
@Serializable
data class DuplicationNegotiation(
    val requestedNormal: Int,
    val requestedSetup: Int,
    val serverMaxNormal: Int? = null,
    val serverMaxSetup: Int? = null
) {
    val effectiveNormal: Int
        get() {
            val req = requestedNormal.coerceIn(
                MasterDnsConfigRules.MIN_PACKET_DUPLICATION,
                MasterDnsConfigRules.MAX_PACKET_DUPLICATION
            )
            return serverMaxNormal?.let { max ->
                req.coerceAtMost(max.coerceIn(MasterDnsConfigRules.MIN_PACKET_DUPLICATION, MasterDnsConfigRules.MAX_PACKET_DUPLICATION))
            } ?: req
        }

    val effectiveSetup: Int
        get() {
            val req = requestedSetup.coerceIn(
                MasterDnsConfigRules.MIN_PACKET_DUPLICATION,
                MasterDnsConfigRules.MAX_SETUP_PACKET_DUPLICATION
            )
            val serverCap = serverMaxSetup?.coerceIn(
                MasterDnsConfigRules.MIN_PACKET_DUPLICATION,
                MasterDnsConfigRules.MAX_SETUP_PACKET_DUPLICATION
            )
            return serverCap?.let { req.coerceAtMost(it) } ?: req
        }

    val wasCapped: Boolean
        get() = effectiveNormal < requestedNormal || effectiveSetup < requestedSetup
}

@Serializable
enum class AddressFamily { V4, V6 }

@Serializable
data class HostPort(
    val host: String,
    val port: Int,
    val family: AddressFamily
) {
    fun format(): String = when (family) {
        AddressFamily.V4 -> "$host:$port"
        AddressFamily.V6 -> "[$host]:$port"
    }
}

@Serializable
data class ResolverSpec(
    val id: String,
    val host: String,
    val port: Int = 53,
    val family: AddressFamily = AddressFamily.V4
) {
    fun formatAddress(): String = HostPort(host, port, family).format()
}

/**
 * Upstream MasterDnsVPN `DATA_ENCRYPTION_METHOD` values (0..5).
 */
@Serializable
enum class MasterDnsEncryptionMethod(val code: Int, val label: String) {
    NONE(0, "None (0)"),
    XOR(1, "XOR (1)"),
    CHACHA20(2, "ChaCha20 (2)"),
    AES_128_GCM(3, "AES-128-GCM (3)"),
    AES_192_GCM(4, "AES-192-GCM (4)"),
    AES_256_GCM(5, "AES-256-GCM (5)")
}

/**
 * Upstream MasterDnsVPN `UPLOAD_COMPRESSION_TYPE` / `DOWNLOAD_COMPRESSION_TYPE` values (0..3).
 */
@Serializable
enum class MasterDnsCompression(val code: Int, val label: String) {
    OFF(0, "OFF"),
    ZSTD(1, "ZSTD"),
    LZ4(2, "LZ4"),
    ZLIB(3, "ZLIB")
}

/**
 * Upstream MasterDnsVPN `RESOLVER_BALANCING_STRATEGY` values (0..9).
 */
@Serializable
enum class ResolverBalancingStrategy(val code: Int, val label: String) {
    ROUND_ROBIN(0, "Round Robin (0)"),
    RANDOM(1, "Random (1)"),
    LEAST_LOSS(3, "Least Loss (3)"),
    LOWEST_LATENCY(4, "Lowest Latency (4)"),
    HYBRID_SCORE(5, "Hybrid Score (5)"),
    LOSS_THEN_LATENCY(6, "Loss Then Latency (6)"),
    COMMON_SCORE_RANKING(9, "Common Score (9)")
}

@Serializable
enum class MasterDnsLogLevel(val tomlValue: String) {
    DEBUG("DEBUG"),
    INFO("INFO"),
    WARN("WARN"),
    ERROR("ERROR")
}

/**
 * Upstream MasterDnsVPN client configuration (`client_config.toml` + `client_resolvers.txt`).
 * Configured exclusively for the single active **High Speed** profile (`1/2` packet duplication).
 */
@Serializable
data class MasterDnsConfig(
    val profileName: String = MasterDnsConfigRules.HIGH_SPEED_PROFILE_NAME,
    val domains: List<String> = listOf("v.example.com"),
    val resolvers: List<ResolverSpec> = listOf(
        ResolverSpec(id = "res-1", host = "1.1.1.1", port = 53, family = AddressFamily.V4),
        ResolverSpec(id = "res-2", host = "8.8.8.8", port = 53, family = AddressFamily.V4)
    ),
    val encryptionMethod: MasterDnsEncryptionMethod = MasterDnsEncryptionMethod.CHACHA20,
    val encryptionKey: String = "",
    val uploadCompression: MasterDnsCompression = MasterDnsCompression.OFF,
    val downloadCompression: MasterDnsCompression = MasterDnsCompression.OFF,
    val resolverBalancingStrategy: ResolverBalancingStrategy = ResolverBalancingStrategy.COMMON_SCORE_RANKING,
    val logLevel: MasterDnsLogLevel = MasterDnsLogLevel.INFO,
    val packetDuplicationCount: Int = MasterDnsConfigRules.HIGH_SPEED_PACKET_DUPLICATION,
    val setupPacketDuplicationCount: Int = MasterDnsConfigRules.HIGH_SPEED_SETUP_DUPLICATION,
    val adaptiveDuplicationEnabled: Boolean = false,
    val autoReconnectOnNetworkChange: Boolean = true
)

/**
 * Local Android VpnService + HEV SOCKS5 Tunnel settings.
 * Connects HEV to MasterDnsVPN's local SOCKS5 endpoint (`127.0.0.1:18000`).
 */
@Serializable
data class LocalVpnConfig(
    val localSocksHost: String = "127.0.0.1",
    val localSocksPort: Int = 18000,
    val hevUdpMode: String = "tcp",
    val remoteSupportsHevUdpOverTcp: Boolean = false,
    val socksAuthEnabled: Boolean = false,
    val socksUsername: String = "",
    val socksPassword: String = ""
)

data class MasterDnsValidationResult(
    val errors: List<String>,
    val primaryErrorCode: TunnelErrorCode? = null
)

object MasterDnsConfigRules {
    const val DEFAULT_SOCKS_HOST = "127.0.0.1"
    const val DEFAULT_SOCKS_PORT = 18000
    const val HIGH_SPEED_PROFILE_ID = "high_speed"
    const val HIGH_SPEED_PROFILE_NAME = "High Speed"
    const val HIGH_SPEED_PACKET_DUPLICATION = 1
    const val HIGH_SPEED_SETUP_DUPLICATION = 2
    const val MIN_PACKET_DUPLICATION = 1
    const val MAX_PACKET_DUPLICATION = 10
    const val MAX_SETUP_PACKET_DUPLICATION = 12

    fun highSpeedConfig(): MasterDnsConfig = MasterDnsConfig(
        profileName = HIGH_SPEED_PROFILE_NAME,
        packetDuplicationCount = HIGH_SPEED_PACKET_DUPLICATION,
        setupPacketDuplicationCount = HIGH_SPEED_SETUP_DUPLICATION
    )

    fun normalizeDomain(input: String): Result<String> {
        val trimmed = input.trim().trimEnd('.')
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Domain must not be empty"))
        }
        if (trimmed.length >= 240) {
            return Result.failure(IllegalArgumentException("Domain is too long for DNS transport (>= 240 chars)"))
        }
        if (trimmed.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Domain must not contain whitespace"))
        }
        if (!trimmed.contains('.')) {
            return Result.failure(IllegalArgumentException("Domain must include at least one dot"))
        }
        return Result.success(trimmed)
    }

    fun parseResolver(input: String, id: String): Result<ResolverSpec> {
        val hp = parseHostPort(input, defaultPort = 53, kindLabel = "resolver")
            .getOrElse { return Result.failure(it) }
        return Result.success(
            ResolverSpec(id = id, host = hp.host, port = hp.port, family = hp.family)
        )
    }

    fun parseHostPort(input: String, defaultPort: Int, kindLabel: String): Result<HostPort> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Invalid $kindLabel address: empty"))
        }
        if (trimmed.startsWith('[')) {
            val end = trimmed.indexOf(']')
            if (end < 0) {
                return Result.failure(IllegalArgumentException("Invalid IPv6 format (missing ']'): $trimmed"))
            }
            val host = trimmed.substring(1, end)
            if (host.isEmpty()) {
                return Result.failure(IllegalArgumentException("Invalid IPv6 address in $kindLabel: $trimmed"))
            }
            val remainder = trimmed.substring(end + 1)
            val port = when {
                remainder.isEmpty() -> defaultPort
                remainder.startsWith(':') -> parsePort(remainder.substring(1), trimmed, kindLabel)
                    .getOrElse { return Result.failure(it) }
                else -> return Result.failure(IllegalArgumentException("Invalid IPv6 format: $trimmed"))
            }
            return Result.success(HostPort(host, port, AddressFamily.V6))
        }

        val colon = trimmed.indexOf(':')
        var host = trimmed
        var port = defaultPort
        if (colon >= 0) {
            val left = trimmed.substring(0, colon)
            val right = trimmed.substring(colon + 1)
            if (right.isEmpty() || !right.all { it.isDigit() }) {
                return Result.failure(IllegalArgumentException("Invalid port in $kindLabel address: $trimmed"))
            }
            host = left
            port = parsePort(right, trimmed, kindLabel).getOrElse { return Result.failure(it) }
        }
        if (host.isEmpty()) {
            return Result.failure(IllegalArgumentException("Invalid $kindLabel address: $trimmed"))
        }
        return Result.success(HostPort(host, port, AddressFamily.V4))
    }

    private fun parsePort(portStr: String, input: String, kindLabel: String): Result<Int> {
        val port = portStr.toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid port in $kindLabel address: $input"))
        if (port !in 1..65535) {
            return Result.failure(IllegalArgumentException("Port out of range (1..65535) in $kindLabel: $input"))
        }
        return Result.success(port)
    }

    fun validateDuplication(packetCount: Int, setupCount: Int): List<String> {
        val errors = mutableListOf<String>()
        if (packetCount !in MIN_PACKET_DUPLICATION..MAX_PACKET_DUPLICATION) {
            errors.add("PACKET_DUPLICATION_COUNT must be between $MIN_PACKET_DUPLICATION and $MAX_PACKET_DUPLICATION")
        }
        if (setupCount !in packetCount..MAX_SETUP_PACKET_DUPLICATION) {
            errors.add("SETUP_PACKET_DUPLICATION_COUNT must be between PACKET_DUPLICATION_COUNT ($packetCount) and $MAX_SETUP_PACKET_DUPLICATION")
        }
        return errors
    }

    fun validate(config: MasterDnsConfig, vpnConfig: LocalVpnConfig): MasterDnsValidationResult {
        val errors = mutableListOf<String>()
        var code: TunnelErrorCode? = null

        if (config.domains.isEmpty()) {
            errors.add("At least one tunnel domain is required in DOMAINS")
            code = code ?: TunnelErrorCode.DNS_FAILURE
        } else {
            for (domain in config.domains) {
                normalizeDomain(domain).onFailure {
                    errors.add(it.message ?: "Invalid domain: $domain")
                    code = code ?: TunnelErrorCode.DNS_FAILURE
                }
            }
        }

        if (config.resolvers.isEmpty()) {
            errors.add("At least one DNS resolver is required")
            code = code ?: TunnelErrorCode.RESOLVER_UNAVAILABLE
        }
        val seenResolvers = mutableSetOf<String>()
        for (res in config.resolvers) {
            val key = res.formatAddress().lowercase()
            if (!seenResolvers.add(key)) {
                errors.add("Duplicate resolver address: ${res.formatAddress()}")
                code = code ?: TunnelErrorCode.DNS_FAILURE
            }
        }

        val dupErrors = validateDuplication(config.packetDuplicationCount, config.setupPacketDuplicationCount)
        if (dupErrors.isNotEmpty()) {
            errors.addAll(dupErrors)
            code = code ?: TunnelErrorCode.TUNNEL_PROCESS_FAILURE
        }

        if (config.encryptionMethod != MasterDnsEncryptionMethod.NONE && config.encryptionKey.isBlank()) {
            errors.add("ENCRYPTION_KEY is required when DATA_ENCRYPTION_METHOD != 0")
            code = code ?: TunnelErrorCode.ENCRYPTION_MISMATCH
        }
        if (config.encryptionKey.contains('\n') || config.encryptionKey.contains('\r')) {
            errors.add("ENCRYPTION_KEY must not contain line breaks")
            code = code ?: TunnelErrorCode.ENCRYPTION_MISMATCH
        }

        if (vpnConfig.localSocksHost.isBlank()) {
            errors.add("LISTEN_IP must not be empty")
            code = code ?: TunnelErrorCode.SOCKS5_UNAVAILABLE
        }
        if (vpnConfig.localSocksHost != "127.0.0.1" && vpnConfig.localSocksHost != "localhost") {
            errors.add("LISTEN_IP must be a loopback address (127.0.0.1) for local HEV integration")
            code = code ?: TunnelErrorCode.SOCKS5_UNAVAILABLE
        }
        if (vpnConfig.localSocksPort !in 1..65535) {
            errors.add("LISTEN_PORT must be in 1..65535")
            code = code ?: TunnelErrorCode.SOCKS5_UNAVAILABLE
        }
        if (vpnConfig.hevUdpMode != "tcp" && vpnConfig.hevUdpMode != "udp") {
            errors.add("HEV UDP mode must be 'tcp' or 'udp'")
            code = code ?: TunnelErrorCode.HEV_START_FAILED
        }
        if (vpnConfig.socksAuthEnabled) {
            if (vpnConfig.socksUsername.isBlank() || vpnConfig.socksPassword.isBlank()) {
                errors.add("SOCKS5_USER and SOCKS5_PASS are required when SOCKS5_AUTH is enabled")
                code = code ?: TunnelErrorCode.SOCKS5_UNAVAILABLE
            }
            if (vpnConfig.socksUsername.contains('\n') || vpnConfig.socksPassword.contains('\n')) {
                errors.add("SOCKS5 credentials must not contain line breaks")
                code = code ?: TunnelErrorCode.SOCKS5_UNAVAILABLE
            }
        }

        return MasterDnsValidationResult(errors = errors, primaryErrorCode = code)
    }

    /**
     * Generates an upstream-compatible `client_config.toml` for the selected profile.
     * Emits client-side `PACKET_DUPLICATION_COUNT` and `SETUP_PACKET_DUPLICATION_COUNT` only
     * (distinct from server-side `PACKET_BLOCK_CONTROL_DUPLICATION`).
     */
    fun buildClientToml(
        config: MasterDnsConfig,
        vpnConfig: LocalVpnConfig,
        redactSecrets: Boolean = false,
        overridePacketDuplication: Int? = null,
        overrideSetupDuplication: Int? = null
    ): String {
        val domainList = config.domains
            .map { normalizeDomain(it).getOrDefault(it.trim()) }
            .filter { it.isNotEmpty() }
            .joinToString(", ") { tomlString(it) }

        val keyValue = when {
            config.encryptionMethod == MasterDnsEncryptionMethod.NONE -> ""
            redactSecrets && config.encryptionKey.isNotEmpty() -> "<REDACTED>"
            else -> config.encryptionKey
        }
        val passValue = when {
            !vpnConfig.socksAuthEnabled -> ""
            redactSecrets && vpnConfig.socksPassword.isNotEmpty() -> "<REDACTED>"
            else -> vpnConfig.socksPassword
        }

        val packetDup = (overridePacketDuplication ?: config.packetDuplicationCount)
            .coerceIn(MIN_PACKET_DUPLICATION, MAX_PACKET_DUPLICATION)
        val setupDup = (overrideSetupDuplication ?: config.setupPacketDuplicationCount)
            .coerceIn(packetDup, MAX_SETUP_PACKET_DUPLICATION)

        return buildString {
            appendLine("# Generated for upstream masterdnsvpn-client (-config client_config.toml)")
            appendLine("# Profile: $HIGH_SPEED_PROFILE_NAME ($HIGH_SPEED_PROFILE_ID)")
            appendLine("DOMAINS = [$domainList]")
            appendLine("PROTOCOL_TYPE = \"SOCKS5\"")
            appendLine("LISTEN_IP = ${tomlString(vpnConfig.localSocksHost.ifBlank { DEFAULT_SOCKS_HOST })}")
            appendLine("LISTEN_PORT = ${vpnConfig.localSocksPort}")
            appendLine("SOCKS5_AUTH = ${vpnConfig.socksAuthEnabled}")
            if (vpnConfig.socksAuthEnabled) {
                appendLine("SOCKS5_USER = ${tomlString(vpnConfig.socksUsername)}")
                appendLine("SOCKS5_PASS = ${tomlString(passValue)}")
            }
            appendLine("DATA_ENCRYPTION_METHOD = ${config.encryptionMethod.code}")
            appendLine("ENCRYPTION_KEY = ${tomlString(keyValue)}")
            appendLine("UPLOAD_COMPRESSION_TYPE = ${config.uploadCompression.code}")
            appendLine("DOWNLOAD_COMPRESSION_TYPE = ${config.downloadCompression.code}")
            appendLine("RESOLVER_BALANCING_STRATEGY = ${config.resolverBalancingStrategy.code}")
            appendLine("PACKET_DUPLICATION_COUNT = $packetDup")
            appendLine("SETUP_PACKET_DUPLICATION_COUNT = $setupDup")
            appendLine("LOG_LEVEL = ${tomlString(config.logLevel.tomlValue)}")
        }
    }

    /** Generates `client_resolvers.txt` (one resolver per line: IP or IP:PORT). */
    fun buildResolversTxt(config: MasterDnsConfig): String =
        config.resolvers.joinToString("\n") { it.formatAddress() } + if (config.resolvers.isNotEmpty()) "\n" else ""

    /** Builds the exact upstream CLI preview (never places ENCRYPTION_KEY on the command line). */
    fun buildCliPreview(configPath: String, resolversPath: String): String =
        "masterdnsvpn-client -config $configPath -resolvers $resolversPath"

    /** Strips secrets so encryption keys and passwords never appear in logs or telemetry output. */
    fun redactSecrets(line: String, encryptionKey: String, socksPassword: String): String {
        var sanitized = line
        if (encryptionKey.length >= 3) {
            sanitized = sanitized.replace(encryptionKey, "<REDACTED_KEY>")
        }
        if (socksPassword.length >= 3) {
            sanitized = sanitized.replace(socksPassword, "<REDACTED_PASS>")
        }
        sanitized = sanitized.replace(
            Regex("""(?i)(encryption[_-]?key|socks5[_-]?pass|password)\s*[:=]\s*("[^"]*"|'[^']*'|\S+)"""),
            "$1=<REDACTED>"
        )
        return sanitized
    }

    /**
     * Fallback classifier for non-JSON plain text runtime lines.
     * Prefer structured [com.example.slipstream.core.engine.EngineEvent.ErrorEvent] JSON IPC when emitted by the Go engine.
     */
    fun classifyLogError(line: String): TunnelErrorCode? {
        val lower = line.lowercase()
        return when {
            lower.contains("decrypt") || lower.contains("encryption") ||
                lower.contains("bad key") || lower.contains("key mismatch") ||
                lower.contains("invalid tag") || lower.contains("auth tag") ->
                TunnelErrorCode.ENCRYPTION_MISMATCH
            lower.contains("session timeout") || lower.contains("handshake timeout") ||
                lower.contains("timed out waiting for session") ->
                TunnelErrorCode.SESSION_TIMEOUT
            lower.contains("no healthy resolver") || lower.contains("resolver unavailable") ||
                lower.contains("all resolvers failed") ->
                TunnelErrorCode.RESOLVER_UNAVAILABLE
            lower.contains("nxdomain") || lower.contains("servfail") ||
                lower.contains("dns lookup") || lower.contains("no resolver") ||
                lower.contains("resolver failed") ->
                TunnelErrorCode.DNS_FAILURE
            lower.contains("network is unreachable") || lower.contains("network changed") ->
                TunnelErrorCode.NETWORK_CHANGED
            lower.contains("bind") && lower.contains("address already in use") ->
                TunnelErrorCode.SOCKS5_UNAVAILABLE
            else -> null
        }
    }

    private fun tomlString(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
        return "\"$escaped\""
    }
}
