package com.example.slipstream.vpn

import android.content.Context
import java.io.File

/**
 * HEV SOCKS5 Tunnel YAML configuration values pointing to MasterDnsVPN's local SOCKS5 endpoint.
 * Default matches upstream MasterDnsVPN: `127.0.0.1:18000`.
 */
data class HevVpnConfig(
    val localSocksHost: String = "127.0.0.1",
    val localSocksPort: Int = 18000,
    val username: String = "",
    val password: String = "",
    /** HEV udp mode: 'tcp' or 'udp'. Do not assume UDP-over-TCP works without VPS verification. */
    val udpMode: String = "tcp"
)

object HevConfigWriter {
    fun buildYaml(config: HevVpnConfig): String {
        val host = config.localSocksHost.trim().ifEmpty { "127.0.0.1" }
        require(host == "127.0.0.1" || host == "localhost") {
            "HEV local SOCKS5 host must be loopback (127.0.0.1 or localhost)"
        }
        require(config.localSocksPort in 1..65535) { "Invalid local SOCKS5 port" }
        require(config.udpMode == "tcp" || config.udpMode == "udp") {
            "HEV UDP mode must be 'tcp' or 'udp'"
        }
        require(!config.username.contains('\n') && !config.password.contains('\n')) {
            "SOCKS5 credentials must not contain line breaks"
        }
        require(config.username.isEmpty() || config.password.isNotEmpty()) {
            "A SOCKS5 password is required when a username is supplied"
        }

        return buildString {
            appendLine("tunnel:")
            appendLine("  name: tun0")
            appendLine("  mtu: 1500")
            appendLine("  ipv4: 198.18.0.1")
            appendLine("  ipv6: 'fc00::1'")
            appendLine("  icmp: 'off'")
            appendLine()
            appendLine("socks5:")
            appendLine("  address: ${yamlQuote(host)}")
            appendLine("  port: ${config.localSocksPort}")
            appendLine("  udp: '${config.udpMode}'")
            if (config.username.isNotEmpty()) {
                appendLine("  username: ${yamlQuote(config.username)}")
                appendLine("  password: ${yamlQuote(config.password)}")
            }
            appendLine()
            appendLine("misc:")
            appendLine("  log-level: warn")
        }
    }

    fun write(context: Context, config: HevVpnConfig): File {
        val yaml = buildYaml(config)
        val directory = File(context.filesDir, "hev").apply {
            check(exists() || mkdirs()) { "Could not create HEV config directory" }
        }
        val file = File(directory, "hev-socks5-tunnel.yaml")
        file.writeText(yaml, Charsets.UTF_8)
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
        return file
    }

    private fun yamlQuote(value: String): String = "'${value.replace("'", "''")}'"
}
