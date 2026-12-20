package com.example.slipstream.vpn

import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket

data class Socks5ProbeResult(
    val tcpReachable: Boolean,
    val handshakeOk: Boolean,
    val selectedMethod: Int? = null,
    val authOk: Boolean? = null,
    val error: String? = null
)

/**
 * Real RFC 1928 + RFC 1929 SOCKS5 loopback handshake probe.
 * Verifies that MasterDnsVPN is actually speaking SOCKS5 (not just holding an open socket).
 */
object Socks5Probe {
    private const val SOCKS5_VERSION: Byte = 0x05
    private const val METHOD_NO_AUTH: Byte = 0x00
    private const val METHOD_USER_PASS: Byte = 0x02
    private const val METHOD_NO_ACCEPTABLE = 0xFF
    private const val AUTH_VERSION: Byte = 0x01

    fun isTcpListening(host: String, port: Int, timeoutMs: Int = 500): Boolean =
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            true
        }.getOrDefault(false)

    fun probeHandshake(
        host: String,
        port: Int,
        username: String = "",
        password: String = "",
        timeoutMs: Int = 1200
    ): Socks5ProbeResult {
        val useAuth = username.isNotEmpty()
        return try {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress(host, port), timeoutMs)

                val out = socket.getOutputStream()
                val input = DataInputStream(socket.getInputStream())

                // RFC 1928 method negotiation greeting
                val greeting = if (useAuth) {
                    byteArrayOf(SOCKS5_VERSION, 0x02, METHOD_NO_AUTH, METHOD_USER_PASS)
                } else {
                    byteArrayOf(SOCKS5_VERSION, 0x01, METHOD_NO_AUTH)
                }
                out.write(greeting)
                out.flush()

                val ver = input.readUnsignedByte()
                val method = input.readUnsignedByte()
                if (ver != SOCKS5_VERSION.toInt()) {
                    return Socks5ProbeResult(
                        tcpReachable = true,
                        handshakeOk = false,
                        selectedMethod = method,
                        error = "Unexpected SOCKS version byte: $ver"
                    )
                }
                if (method == METHOD_NO_ACCEPTABLE) {
                    return Socks5ProbeResult(
                        tcpReachable = true,
                        handshakeOk = false,
                        selectedMethod = method,
                        error = "SOCKS5 server rejected all offered auth methods"
                    )
                }

                if (method == METHOD_USER_PASS.toInt()) {
                    if (!useAuth) {
                        return Socks5ProbeResult(
                            tcpReachable = true,
                            handshakeOk = false,
                            selectedMethod = method,
                            authOk = false,
                            error = "SOCKS5 server requires username/password auth"
                        )
                    }
                    val uBytes = username.toByteArray(Charsets.UTF_8)
                    val pBytes = password.toByteArray(Charsets.UTF_8)
                    if (uBytes.size > 255 || pBytes.size > 255) {
                        return Socks5ProbeResult(
                            tcpReachable = true,
                            handshakeOk = false,
                            selectedMethod = method,
                            authOk = false,
                            error = "SOCKS5 credentials exceed RFC 1929 255-byte limit"
                        )
                    }
                    val authPacket = ByteArray(3 + uBytes.size + pBytes.size)
                    authPacket[0] = AUTH_VERSION
                    authPacket[1] = uBytes.size.toByte()
                    System.arraycopy(uBytes, 0, authPacket, 2, uBytes.size)
                    authPacket[2 + uBytes.size] = pBytes.size.toByte()
                    System.arraycopy(pBytes, 0, authPacket, 3 + uBytes.size, pBytes.size)
                    out.write(authPacket)
                    out.flush()

                    val authVer = input.readUnsignedByte()
                    val status = input.readUnsignedByte()
                    val authPassed = authVer == AUTH_VERSION.toInt() && status == 0x00
                    return Socks5ProbeResult(
                        tcpReachable = true,
                        handshakeOk = authPassed,
                        selectedMethod = method,
                        authOk = authPassed,
                        error = if (authPassed) null else "SOCKS5 authentication failed (status=$status)"
                    )
                }

                Socks5ProbeResult(
                    tcpReachable = true,
                    handshakeOk = method == METHOD_NO_AUTH.toInt(),
                    selectedMethod = method,
                    authOk = if (method == METHOD_NO_AUTH.toInt()) true else null,
                    error = if (method == METHOD_NO_AUTH.toInt()) null else "Unexpected SOCKS5 method: $method"
                )
            }
        } catch (err: Exception) {
            Socks5ProbeResult(
                tcpReachable = false,
                handshakeOk = false,
                error = err.message ?: "SOCKS5 probe failed"
            )
        }
    }
}
