package com.example.slipstream.core.config

/**
 * Client-side port of crates/slipstream-core/src/sip003.rs.
 * Supports SS_LOCAL_*, SS_REMOTE_*, and SS_PLUGIN_OPTIONS with backslash escapes.
 */
data class Sip003Option(
    val key: String,
    val value: String
)

data class Sip003Bundle(
    val localHost: String = "",
    val localPort: String = "",
    val remoteHost: String = "",
    val remotePort: String = "",
    val pluginOptions: String = ""
) {
    fun toEnvText(): String = buildString {
        if (localHost.isNotBlank()) appendLine("SS_LOCAL_HOST=$localHost")
        if (localPort.isNotBlank()) appendLine("SS_LOCAL_PORT=$localPort")
        if (remoteHost.isNotBlank()) appendLine("SS_REMOTE_HOST=$remoteHost")
        if (remotePort.isNotBlank()) appendLine("SS_REMOTE_PORT=$remotePort")
        if (pluginOptions.isNotBlank()) append("SS_PLUGIN_OPTIONS=\"$pluginOptions\"")
    }.trim()
}

object Sip003Parser {
    fun parsePluginOptions(input: String): Result<List<Sip003Option>> {
        val options = mutableListOf<Sip003Option>()
        val key = StringBuilder()
        val value = StringBuilder()
        var inKey = true
        var escape = false
        var sawAny = false

        for (ch in input) {
            if (escape) {
                if (inKey) key.append(ch) else value.append(ch)
                escape = false
                sawAny = true
                continue
            }
            when (ch) {
                '\\' -> escape = true
                ';' -> {
                    if (inKey) {
                        if (!sawAny && key.isEmpty()) continue
                        if (allowsEmptyValueKey(key.toString())) {
                            pushOption(options, key, value).getOrElse { return Result.failure(it) }
                            inKey = true
                            sawAny = false
                            continue
                        }
                        return Result.failure(IllegalArgumentException("Invalid SS_PLUGIN_OPTIONS entry (missing '=')"))
                    }
                    pushOption(options, key, value).getOrElse { return Result.failure(it) }
                    inKey = true
                    sawAny = false
                }
                '=' -> {
                    if (inKey) {
                        inKey = false
                        sawAny = true
                    } else {
                        value.append('=')
                        sawAny = true
                    }
                }
                else -> {
                    if (inKey) key.append(ch) else value.append(ch)
                    sawAny = true
                }
            }
        }

        if (escape) {
            return Result.failure(IllegalArgumentException("Invalid SS_PLUGIN_OPTIONS entry (dangling escape)"))
        }

        if (sawAny || key.isNotEmpty() || value.isNotEmpty()) {
            if (inKey) {
                if (allowsEmptyValueKey(key.toString())) {
                    pushOption(options, key, value).getOrElse { return Result.failure(it) }
                } else {
                    return Result.failure(IllegalArgumentException("Invalid SS_PLUGIN_OPTIONS entry (missing '=')"))
                }
            } else {
                pushOption(options, key, value).getOrElse { return Result.failure(it) }
            }
        }

        return Result.success(options)
    }

    fun fromClientProfile(profile: ClientProfile, vpnConfig: LocalVpnConfig): Sip003Bundle {
        val opts = mutableListOf<String>()
        val normalized = SlipstreamConfigRules.normalizeDomain(profile.domain).getOrDefault(profile.domain.trim())
        if (normalized.isNotBlank()) opts.add("domain=${escapeOptionValue(normalized)}")

        val recursive = profile.resolvers.filter { it.mode == ResolverMode.RECURSIVE }.map { it.formatAddress() }
        val authoritative = profile.resolvers.filter { it.mode == ResolverMode.AUTHORITATIVE }.map { it.formatAddress() }
        if (recursive.isNotEmpty()) opts.add("resolver=${recursive.joinToString(",")}")
        if (authoritative.isNotEmpty()) opts.add("authoritative=${authoritative.joinToString(",")}")

        profile.congestionControl.cliValue?.let { opts.add("congestion-control=$it") }
        if (profile.keepAliveIntervalMs != SlipstreamConfigRules.DEFAULT_KEEP_ALIVE_MS) {
            opts.add("keep-alive-interval=${profile.keepAliveIntervalMs}")
        }
        if (profile.certPath.isNotBlank()) {
            opts.add("cert=${escapeOptionValue(profile.certPath.trim())}")
        }

        val primary = profile.resolvers.firstOrNull()
        return Sip003Bundle(
            localHost = vpnConfig.localTcpHost,
            localPort = vpnConfig.localTcpPort.toString(),
            remoteHost = primary?.host.orEmpty(),
            remotePort = primary?.port?.toString().orEmpty(),
            pluginOptions = opts.joinToString(";")
        )
    }

    private fun escapeOptionValue(raw: String): String =
        raw.replace("\\", "\\\\").replace(";", "\\;").replace("=", "\\=")

    private fun pushOption(
        options: MutableList<Sip003Option>,
        key: StringBuilder,
        value: StringBuilder
    ): Result<Unit> {
        val trimmedKey = key.toString().trim()
        if (trimmedKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("Invalid SS_PLUGIN_OPTIONS entry (empty key)"))
        }
        options.add(Sip003Option(trimmedKey.lowercase(), value.toString()))
        key.clear()
        value.clear()
        return Result.success(Unit)
    }

    private fun allowsEmptyValueKey(key: String): Boolean =
        key.trim().equals("authoritative", ignoreCase = true)
}
