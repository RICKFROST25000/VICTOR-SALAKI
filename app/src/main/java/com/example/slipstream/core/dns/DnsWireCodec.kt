package com.example.slipstream.core.dns

import java.io.ByteArrayOutputStream

/**
 * Port of crates/slipstream-dns/src/codec.rs and crates/slipstream-dns/src/wire.rs.
 * Wire-compatible with both the C and Rust Slipstream implementations.
 */
object DnsWireCodec {
    private data class Header(
        val id: Int,
        val isResponse: Boolean,
        val rd: Boolean,
        val cd: Boolean,
        val qdcount: Int,
        val ancount: Int,
        val rcode: Rcode?,
        val offset: Int
    )

    data class DecodedResponseDetails(
        val id: Int,
        val rcode: Rcode?,
        val rawRcode: Int,
        val ancount: Int,
        val qdcount: Int,
        val payload: ByteArray?
    )

    fun decodeQuery(packet: ByteArray, domain: String): DecodeQueryResult =
        decodeQueryWithDomains(packet, listOf(domain))

    fun decodeQueryWithDomains(packet: ByteArray, domains: List<String>): DecodeQueryResult {
        val header = parseHeader(packet) ?: return DecodeQueryResult.Drop
        val rd = header.rd
        val cd = header.cd

        if (header.isResponse || header.qdcount != 1) {
            val question = try {
                if (header.qdcount == 0) null else parseQuestion(packet, header.offset).first
            } catch (_: DnsCodecException) {
                return DecodeQueryResult.Drop
            }
            return DecodeQueryResult.Reply(
                id = header.id,
                rd = rd,
                cd = cd,
                question = question,
                rcode = Rcode.FORMAT_ERROR
            )
        }

        val question = try {
            parseQuestion(packet, header.offset).first
        } catch (_: DnsCodecException) {
            return DecodeQueryResult.Drop
        }

        if (question.qtype != DnsConstants.RR_TXT) {
            return DecodeQueryResult.Reply(
                id = header.id,
                rd = rd,
                cd = cd,
                question = question,
                rcode = Rcode.NAME_ERROR
            )
        }

        val subdomainRaw = DnsNameCodec.extractSubdomainMulti(question.name, domains)
            .getOrElse {
                return DecodeQueryResult.Reply(
                    id = header.id,
                    rd = rd,
                    cd = cd,
                    question = question,
                    rcode = Rcode.NAME_ERROR
                )
            }

        val undotted = Dotifier.undotify(subdomainRaw)
        if (undotted.isEmpty()) {
            return DecodeQueryResult.Reply(
                id = header.id,
                rd = rd,
                cd = cd,
                question = question,
                rcode = Rcode.NAME_ERROR
            )
        }

        val payload = when (val decoded = Base32Codec.decode(undotted)) {
            is Base32Codec.DecodeResult.Ok -> decoded.bytes
            is Base32Codec.DecodeResult.Err -> {
                return DecodeQueryResult.Reply(
                    id = header.id,
                    rd = rd,
                    cd = cd,
                    question = question,
                    rcode = Rcode.SERVER_FAILURE
                )
            }
        }

        return DecodeQueryResult.Success(
            DecodedQuery(
                id = header.id,
                rd = rd,
                cd = cd,
                question = question,
                payload = payload
            )
        )
    }

    fun encodeQuery(params: QueryParams): ByteArray {
        val out = ByteArrayOutputStream(256)
        var flags = 0
        if (!params.isQuery) flags = flags or 0x8000
        if (params.rd) flags = flags or 0x0100
        if (params.cd) flags = flags or 0x0010

        writeU16(out, params.id)
        writeU16(out, flags)
        writeU16(out, params.qdcount)
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 1) // ARCOUNT = 1 (EDNS0 OPT)

        if (params.qdcount > 0) {
            DnsNameCodec.encodeName(params.qname, out)
            writeU16(out, params.qtype)
            writeU16(out, params.qclass)
        }

        encodeOptRecord(out)
        return out.toByteArray()
    }

    fun encodeResponse(params: ResponseParams): ByteArray {
        val payloadLen = params.payload?.size ?: 0
        var rcode = params.rcode ?: if (payloadLen > 0) Rcode.OK else Rcode.NAME_ERROR
        var ancount = 0
        if (payloadLen > 0 && rcode == Rcode.OK) {
            ancount = 1
        } else if (params.rcode != null) {
            rcode = params.rcode
        }

        val out = ByteArrayOutputStream(256)
        var flags = 0x8000 or 0x0400 // QR=1, AA=1
        if (params.rd) flags = flags or 0x0100
        if (params.cd) flags = flags or 0x0010
        flags = flags or rcode.code

        writeU16(out, params.id)
        writeU16(out, flags)
        writeU16(out, 1)
        writeU16(out, ancount)
        writeU16(out, 0)
        writeU16(out, 1) // ARCOUNT = 1 (EDNS0 OPT)

        DnsNameCodec.encodeName(params.question.name, out)
        writeU16(out, params.question.qtype)
        writeU16(out, params.question.qclass)

        if (ancount == 1 && params.payload != null) {
            out.write(0xC0)
            out.write(0x0C)
            writeU16(out, params.question.qtype)
            writeU16(out, params.question.qclass)
            writeU32(out, DnsConstants.DEFAULT_TXT_TTL)
            val chunkCount = (payloadLen + 254) / 255
            val rdataLen = payloadLen + chunkCount
            if (rdataLen > 65535) throw DnsCodecException("payload too long")
            writeU16(out, rdataLen)
            var remaining = payloadLen
            var cursor = 0
            while (remaining > 0) {
                val chunkLen = minOf(remaining, 255)
                out.write(chunkLen)
                out.write(params.payload, cursor, chunkLen)
                cursor += chunkLen
                remaining -= chunkLen
            }
        }

        encodeOptRecord(out)
        return out.toByteArray()
    }

    fun decodeResponse(packet: ByteArray): ByteArray? =
        inspectResponse(packet)?.payload

    fun inspectResponse(packet: ByteArray): DecodedResponseDetails? {
        val header = parseHeader(packet) ?: return null
        if (!header.isResponse) return null
        val rawRcode = readU16(packet, 2)?.and(0x000F) ?: return null

        val payload = run {
            if (header.rcode != Rcode.OK || header.ancount != 1) return@run null
            var offset = header.offset
            repeat(header.qdcount) {
                val (_, next) = try {
                    DnsNameCodec.parseName(packet, offset)
                } catch (_: DnsCodecException) {
                    return@run null
                }
                offset = next
                if (offset + 4 > packet.size) return@run null
                offset += 4
            }
            val (_, afterName) = try {
                DnsNameCodec.parseName(packet, offset)
            } catch (_: DnsCodecException) {
                return@run null
            }
            offset = afterName
            if (offset + 10 > packet.size) return@run null
            val qtype = readU16(packet, offset) ?: return@run null
            offset += 8 // qtype(2) + qclass(2) + ttl(4)
            val rdlen = readU16(packet, offset) ?: return@run null
            offset += 2
            if (offset + rdlen > packet.size || rdlen < 1 || qtype != DnsConstants.RR_TXT) {
                return@run null
            }
            var remaining = rdlen
            var cursor = offset
            val out = ByteArrayOutputStream(rdlen)
            while (remaining > 0) {
                val txtLen = packet[cursor].toInt() and 0xFF
                cursor++
                remaining--
                if (txtLen > remaining) return@run null
                out.write(packet, cursor, txtLen)
                cursor += txtLen
                remaining -= txtLen
            }
            val bytes = out.toByteArray()
            if (bytes.isEmpty()) null else bytes
        }

        return DecodedResponseDetails(
            id = header.id,
            rcode = header.rcode,
            rawRcode = rawRcode,
            ancount = header.ancount,
            qdcount = header.qdcount,
            payload = payload
        )
    }

    fun isResponse(packet: ByteArray): Boolean = parseHeader(packet)?.isResponse ?: false

    private fun parseHeader(packet: ByteArray): Header? {
        if (packet.size < 12) return null
        val id = readU16(packet, 0) ?: return null
        val flags = readU16(packet, 2) ?: return null
        val qdcount = readU16(packet, 4) ?: return null
        val ancount = readU16(packet, 6) ?: return null
        return Header(
            id = id,
            isResponse = (flags and 0x8000) != 0,
            rd = (flags and 0x0100) != 0,
            cd = (flags and 0x0010) != 0,
            qdcount = qdcount,
            ancount = ancount,
            rcode = Rcode.fromInt(flags and 0x000F),
            offset = 12
        )
    }

    private fun parseQuestion(packet: ByteArray, offset: Int): Pair<DnsQuestion, Int> {
        val (name, afterName) = DnsNameCodec.parseName(packet, offset)
        if (afterName + 4 > packet.size) throw DnsCodecException("truncated question")
        val qtype = readU16(packet, afterName) ?: throw DnsCodecException("truncated qtype")
        val qclass = readU16(packet, afterName + 2) ?: throw DnsCodecException("truncated qclass")
        return DnsQuestion(name = name, qtype = qtype, qclass = qclass) to (afterName + 4)
    }

    private fun encodeOptRecord(out: ByteArrayOutputStream) {
        out.write(0)
        writeU16(out, DnsConstants.RR_OPT)
        writeU16(out, DnsConstants.EDNS_UDP_PAYLOAD)
        writeU32(out, 0L)
        writeU16(out, 0)
    }

    private fun readU16(packet: ByteArray, offset: Int): Int? {
        if (offset + 2 > packet.size) return null
        return ((packet[offset].toInt() and 0xFF) shl 8) or (packet[offset + 1].toInt() and 0xFF)
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }
}
