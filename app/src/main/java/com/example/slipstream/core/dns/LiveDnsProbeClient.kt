package com.example.slipstream.core.dns

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import kotlin.random.Random

data class DnsProbeResult(
    val resolverDisplay: String,
    val qname: String,
    val queryId: Int,
    val queryBytes: Int,
    val responseBytes: Int?,
    val rttMs: Double,
    val rcodeLabel: String,
    val ancount: Int,
    val decodedPayloadHex: String?,
    val decodedPayloadText: String?,
    val queryHex: String,
    val responseHex: String?,
    val error: String? = null
)

/**
 * Sends a real Slipstream-encoded DNS TXT query over UDP to a resolver/server IP:PORT
 * and decodes the real DNS response using DnsWireCodec.
 */
object LiveDnsProbeClient {
    suspend fun sendProbe(
        host: String,
        port: Int,
        domain: String,
        payload: ByteArray,
        timeoutMs: Int = 3000
    ): DnsProbeResult = withContext(Dispatchers.IO) {
        val queryId = Random.nextInt(1, 65535)
        val qname = DnsNameCodec.buildTunnelQname(payload, domain)
        val queryPacketBytes = DnsWireCodec.encodeQuery(QueryParams(id = queryId, qname = qname))
        val resolverDisplay = if (host.contains(':')) "[$host]:$port" else "$host:$port"
        val startNs = System.nanoTime()

        try {
            val address = InetAddress.getByName(host)
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val outPacket = DatagramPacket(
                    queryPacketBytes,
                    queryPacketBytes.size,
                    InetSocketAddress(address, port)
                )
                socket.send(outPacket)

                val recvBuffer = ByteArray(2048)
                val inPacket = DatagramPacket(recvBuffer, recvBuffer.size)
                socket.receive(inPacket)

                val rttMs = (System.nanoTime() - startNs) / 1_000_000.0
                val responseBytes = inPacket.data.copyOf(inPacket.length)
                val inspected = DnsWireCodec.inspectResponse(responseBytes)
                val decodedPayload = inspected?.payload

                DnsProbeResult(
                    resolverDisplay = resolverDisplay,
                    qname = qname,
                    queryId = queryId,
                    queryBytes = queryPacketBytes.size,
                    responseBytes = responseBytes.size,
                    rttMs = rttMs,
                    rcodeLabel = inspected?.rcode?.wireName ?: "RCODE(${inspected?.rawRcode ?: -1})",
                    ancount = inspected?.ancount ?: 0,
                    decodedPayloadHex = decodedPayload?.toHexUpper(),
                    decodedPayloadText = decodedPayload?.let { bytes ->
                        if (bytes.all { b -> val c = b.toInt() and 0xFF; c in 32..126 || c == 10 || c == 13 || c == 9 }) {
                            String(bytes, Charsets.UTF_8)
                        } else {
                            null
                        }
                    },
                    queryHex = queryPacketBytes.toHexUpper(),
                    responseHex = responseBytes.toHexUpper()
                )
            }
        } catch (timeout: SocketTimeoutException) {
            val rttMs = (System.nanoTime() - startNs) / 1_000_000.0
            DnsProbeResult(
                resolverDisplay = resolverDisplay,
                qname = qname,
                queryId = queryId,
                queryBytes = queryPacketBytes.size,
                responseBytes = null,
                rttMs = rttMs,
                rcodeLabel = "TIMEOUT",
                ancount = 0,
                decodedPayloadHex = null,
                decodedPayloadText = null,
                queryHex = queryPacketBytes.toHexUpper(),
                responseHex = null,
                error = "Timed out after ${timeoutMs}ms waiting for UDP reply"
            )
        } catch (err: Exception) {
            val rttMs = (System.nanoTime() - startNs) / 1_000_000.0
            DnsProbeResult(
                resolverDisplay = resolverDisplay,
                qname = qname,
                queryId = queryId,
                queryBytes = queryPacketBytes.size,
                responseBytes = null,
                rttMs = rttMs,
                rcodeLabel = "ERROR",
                ancount = 0,
                decodedPayloadHex = null,
                decodedPayloadText = null,
                queryHex = queryPacketBytes.toHexUpper(),
                responseHex = null,
                error = err.message ?: err::class.java.simpleName
            )
        }
    }
}
