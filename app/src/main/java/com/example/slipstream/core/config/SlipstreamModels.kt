package com.example.slipstream.core.config

import kotlinx.serialization.Serializable

@Serializable
enum class AddressFamily { V4, V6 }

@Serializable
enum class ResolverMode {
    RECURSIVE,
    AUTHORITATIVE;

    val defaultCongestionControl: String
        get() = when (this) {
            AUTHORITATIVE -> "bbr"
            RECURSIVE -> "dcubic"
        }
}

@Serializable
enum class CongestionControlOption(val cliValue: String?, val label: String) {
    AUTO(null, "Auto"),
    BBR("bbr", "BBR"),
    DCUBIC("dcubic", "DCUBIC")
}

@Serializable
enum class ResolverHealth {
    ACTIVE,
    STANDBY,
    DISABLED
}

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
    val family: AddressFamily = AddressFamily.V4,
    val mode: ResolverMode = ResolverMode.RECURSIVE,
    val mtuOverride: Int? = null
) {
    fun formatAddress(): String = HostPort(host, port, family).format()

    fun formatCliArg(): String = buildString {
        append(formatAddress())
        if (mtuOverride != null) {
            append('@')
            append(mtuOverride)
        }
    }
}

@Serializable
data class ClientProfile(
    val domain: String = "tunnel.example.com",
    val tcpListenHost: String = "127.0.0.1",
    val tcpListenPort: Int = 10808,
    val resolvers: List<ResolverSpec> = listOf(
        ResolverSpec(
            id = "res-primary",
            host = "1.1.1.1",
            port = 53,
            family = AddressFamily.V4,
            mode = ResolverMode.RECURSIVE
        )
    ),
    val congestionControl: CongestionControlOption = CongestionControlOption.AUTO,
    val keepAliveIntervalMs: Int = 400,
    val certPath: String = "",
    val certPemContent: String = "",
    val gsoEnabled: Boolean = false,
    val debugPoll: Boolean = false,
    val debugStreams: Boolean = false,
    val hevUdpMode: String = "tcp",
    val socksUsername: String = "",
    val socksPassword: String = ""
)

@Serializable
data class ServerProfile(
    val domains: List<String> = listOf("tunnel.example.com"),
    val dnsListenHost: String = "::",
    val dnsListenPort: Int = 53,
    val targetAddress: String = "127.0.0.1:5201",
    val certPath: String = "./cert.pem",
    val keyPath: String = "./key.pem",
    val resetSeedPath: String = "./reset-seed",
    val resetSeedHex: String = "",
    val maxConnections: Int = 256,
    val idleTimeoutSeconds: Int = 60,
    val fallbackAddress: String = "",
    val debugStreams: Boolean = false,
    val debugCommands: Boolean = false
)

/**
 * Port of Slipstream's validation, normalization, MTU calculation, and CLI builders.
 */
object SlipstreamConfigRules {
    const val DEFAULT_CLIENT_TCP_PORT = 5201
    const val HEV_DEFAULT_SOCKS_PORT = 10808
    const val DEFAULT_SERVER_DNS_PORT = 53
    const val DEFAULT_KEEP_ALIVE_MS = 400
    const val DEFAULT_SERVER_MTU = 900
    const val DEFAULT_STREAM_WRITE_BUFFER_BYTES = 8 * 1024 * 1024
    const val DEFAULT_STREAM_QUEUE_MAX_BYTES = 2 * 1024 * 1024
    const val DEFAULT_CONN_RESERVE_BYTES = 64 * 1024
    const val CLIENT_ALPN = "picoquic_sample"
    const val CLIENT_SNI = "test.example.com"

    fun normalizeDomain(input: String): Result<String> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Domain must not be empty"))
        val withoutDot = trimmed.trimEnd('.')
        if (withoutDot.isEmpty()) return Result.failure(IllegalArgumentException("Domain must not be empty"))
        if (withoutDot.length >= 240) {
            return Result.failure(IllegalArgumentException("Domain name is too long for DNS transport (>= 240 chars)"))
        }
        if (withoutDot.contains(' ')) {
            return Result.failure(IllegalArgumentException("Domain must not contain spaces"))
        }
        return Result.success(withoutDot)
    }

    /** Exact formula from crates/slipstream-client/src/runtime/setup.rs: floor((240 - domain_len) / 1.6) */
    fun computeClientMtu(domain: String): Result<Int> {
        val normalized = normalizeDomain(domain).getOrElse { return Result.failure(it) }
        val mtu = ((240.0 - normalized.length.toDouble()) / 1.6).toInt()
        if (mtu <= 0) {
            return Result.failure(IllegalArgumentException("MTU computed to zero; check domain length"))
        }
        return Result.success(mtu)
    }

    fun parseResolverWithMtu(input: String, mode: ResolverMode, id: String): Result<ResolverSpec> {
        val trimmed = input.trim()
        val atIdx = trimmed.lastIndexOf('@')
        val hostPortPart: String
        val mtuOverride: Int?
        if (atIdx >= 0) {
            hostPortPart = trimmed.substring(0, atIdx)
            val mtuPart = trimmed.substring(atIdx + 1).trim()
            val parsedMtu = mtuPart.toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid MTU override '$mtuPart' in '$trimmed'"))
            if (parsedMtu <= 0) {
                return Result.failure(IllegalArgumentException("MTU override in '$trimmed' must be > 0"))
            }
            mtuOverride = parsedMtu
        } else {
            hostPortPart = trimmed
            mtuOverride = null
        }

        val hp = parseHostPort(hostPortPart, 53, "resolver").getOrElse { return Result.failure(it) }
        return Result.success(
            ResolverSpec(
                id = id,
                host = hp.host,
                port = hp.port,
                family = hp.family,
                mode = mode,
                mtuOverride = mtuOverride
            )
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
            ?: return Result.failure(IllegalArgumentException("Invalid port number in $kindLabel address: $input"))
        if (port !in 1..65535) {
            return Result.failure(IllegalArgumentException("Invalid port number in $kindLabel address: $input"))
        }
        return Result.success(port)
    }

    fun validateClientProfile(profile: ClientProfile): List<String> {
        val errors = mutableListOf<String>()
        normalizeDomain(profile.domain).onFailure { errors.add(it.message ?: "Invalid domain") }
        if (profile.tcpListenPort !in 1..65535) {
            errors.add("TCP listen port must be 1..65535")
        }
        if (profile.resolvers.isEmpty()) {
            errors.add("At least one resolver is required")
        }
        val seen = mutableSetOf<String>()
        for (res in profile.resolvers) {
            val key = res.formatAddress().lowercase()
            if (!seen.add(key)) {
                errors.add("Duplicate resolver address: ${res.formatAddress()}")
            }
        }
        if (profile.keepAliveIntervalMs !in 0..65535) {
            errors.add("Keep-alive interval must be 0..65535 ms")
        }
        if (profile.hevUdpMode != "tcp" && profile.hevUdpMode != "udp") {
            errors.add("HEV UDP mode must be 'tcp' or 'udp'")
        }
        if (profile.socksUsername.isNotEmpty() && profile.socksPassword.isEmpty()) {
            errors.add("A SOCKS5 password is required when a username is supplied")
        }
        if (profile.socksUsername.contains('\n') || profile.socksPassword.contains('\n')) {
            errors.add("SOCKS5 credentials must not contain line breaks")
        }
        return errors
    }

    fun buildClientCliCommand(profile: ClientProfile): String {
        val parts = mutableListOf("slipstream-client")
        parts.add("--tcp-listen-host ${profile.tcpListenHost.ifBlank { "::" }}")
        parts.add("--tcp-listen-port ${profile.tcpListenPort}")
        val normalizedDomain = normalizeDomain(profile.domain).getOrDefault(profile.domain.trim())
        parts.add("--domain $normalizedDomain")
        for (resolver in profile.resolvers) {
            val flag = if (resolver.mode == ResolverMode.AUTHORITATIVE) "--authoritative" else "--resolver"
            parts.add("$flag ${resolver.formatCliArg()}")
        }
        profile.congestionControl.cliValue?.let { parts.add("--congestion-control $it") }
        if (profile.keepAliveIntervalMs != DEFAULT_KEEP_ALIVE_MS) {
            parts.add("--keep-alive-interval ${profile.keepAliveIntervalMs}")
        }
        if (profile.certPath.isNotBlank()) {
            parts.add("--cert ${profile.certPath.trim()}")
        }
        if (profile.gsoEnabled) parts.add("--gso")
        if (profile.debugPoll) parts.add("--debug-poll")
        if (profile.debugStreams) parts.add("--debug-streams")
        return parts.joinToString(" \\\n  ")
    }

    fun buildServerCliCommand(profile: ServerProfile): String {
        val parts = mutableListOf("slipstream-server")
        parts.add("--dns-listen-host ${profile.dnsListenHost.ifBlank { "::" }}")
        parts.add("--dns-listen-port ${profile.dnsListenPort}")
        parts.add("--target-address ${profile.targetAddress.ifBlank { "127.0.0.1:5201" }}")
        for (d in profile.domains.filter { it.isNotBlank() }) {
            parts.add("--domain ${d.trim().trimEnd('.')}")
        }
        parts.add("--cert ${profile.certPath.ifBlank { "./cert.pem" }}")
        parts.add("--key ${profile.keyPath.ifBlank { "./key.pem" }}")
        if (profile.resetSeedPath.isNotBlank()) {
            parts.add("--reset-seed ${profile.resetSeedPath.trim()}")
        }
        if (profile.maxConnections != 256) {
            parts.add("--max-connections ${profile.maxConnections}")
        }
        if (profile.idleTimeoutSeconds != 60) {
            parts.add("--idle-timeout-seconds ${profile.idleTimeoutSeconds}")
        }
        if (profile.fallbackAddress.isNotBlank()) {
            parts.add("--fallback ${profile.fallbackAddress.trim()}")
        }
        if (profile.debugStreams) parts.add("--debug-streams")
        if (profile.debugCommands) parts.add("--debug-commands")
        return parts.joinToString(" \\\n  ")
    }
}
