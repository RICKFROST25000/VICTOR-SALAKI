package com.example.slipstream.core.dns

import java.io.ByteArrayOutputStream

/**
 * Port of crates/slipstream-dns/src/name.rs.
 * Supports compression pointer loop/depth guards and longest-suffix multi-domain matching.
 */
object DnsNameCodec {
    private const val MAX_POINTER_DEPTH = 16

    fun extractSubdomainMulti(qname: String, domains: List<String>): Result<String> {
        val qnameTrimmed = qname.trimEnd('.')
        if (qnameTrimmed.isEmpty()) return Result.failure(DnsCodecException(Rcode.NAME_ERROR.wireName))
        val qnameLower = qnameTrimmed.lowercase()

        var bestDomain: String? = null
        var bestLen = 0
        var bestEmpty = false

        for (rawDomain in domains) {
            val domainTrimmed = rawDomain.trimEnd('.')
            if (domainTrimmed.isEmpty()) continue
            val domainLower = domainTrimmed.lowercase()

            val isExact = qnameLower == domainLower
            val isSuffix = !isExact &&
                qnameLower.length > domainLower.length &&
                qnameLower.endsWith(domainLower) &&
                qnameLower[qnameLower.length - domainLower.length - 1] == '.'

            if (!isExact && !isSuffix) continue
            if (domainTrimmed.length > bestLen) {
                bestLen = domainTrimmed.length
                bestDomain = domainTrimmed
                bestEmpty = isExact
            }
        }

        val chosen = bestDomain ?: return Result.failure(DnsCodecException(Rcode.NAME_ERROR.wireName))
        if (bestEmpty) return Result.failure(DnsCodecException(Rcode.NAME_ERROR.wireName))

        return extractSubdomain(qname, chosen)
    }

    private fun extractSubdomain(qname: String, domain: String): Result<String> {
        val trimmed = domain.trimEnd('.')
        if (trimmed.isEmpty()) return Result.failure(DnsCodecException(Rcode.NAME_ERROR.wireName))
        val suffix = ".$trimmed."
        if (!qname.lowercase().endsWith(suffix.lowercase())) {
            return Result.failure(DnsCodecException(Rcode.NAME_ERROR.wireName))
        }
        if (qname.length <= trimmed.length + 2) {
            return Result.failure(DnsCodecException(Rcode.NAME_ERROR.wireName))
        }
        val dataLen = qname.length - trimmed.length - 2
        val subdomain = qname.substring(0, dataLen)
        if (subdomain.isEmpty()) return Result.failure(DnsCodecException(Rcode.NAME_ERROR.wireName))
        return Result.success(subdomain)
    }

    fun parseName(packet: ByteArray, start: Int): Pair<String, Int> {
        val labels = mutableListOf<String>()
        var offset = start
        var jumped = false
        var endOffset = start
        val seen = mutableSetOf<Int>()
        var depth = 0
        var nameLen = 0

        while (true) {
            if (offset >= packet.size) throw DnsCodecException("name out of range")
            val len = packet[offset].toInt() and 0xFF
            if ((len and 0xC0) == 0xC0) {
                if (offset + 1 >= packet.size) throw DnsCodecException("truncated pointer")
                val ptr = ((len and 0x3F) shl 8) or (packet[offset + 1].toInt() and 0xFF)
                if (ptr >= packet.size) throw DnsCodecException("pointer out of range")
                if (!seen.add(ptr)) throw DnsCodecException("pointer loop")
                if (!jumped) {
                    endOffset = offset + 2
                    jumped = true
                }
                offset = ptr
                depth++
                if (depth > MAX_POINTER_DEPTH) throw DnsCodecException("pointer depth exceeded")
                continue
            }
            if (len == 0) {
                offset++
                if (!jumped) endOffset = offset
                break
            }
            if (len > 63) throw DnsCodecException("label too long")
            offset++
            val end = offset + len
            if (end > packet.size) throw DnsCodecException("label out of range")
            if (labels.isNotEmpty()) nameLen++
            nameLen += len
            if (nameLen > DnsConstants.MAX_DNS_NAME_LEN) throw DnsCodecException("name too long")
            labels.add(String(packet, offset, len, Charsets.UTF_8))
            offset = end
            if (!jumped) endOffset = offset
        }

        val name = if (labels.isEmpty()) "." else labels.joinToString(".") + "."
        return name to endOffset
    }

    fun encodeName(name: String, out: ByteArrayOutputStream) {
        if (name == ".") {
            out.write(0)
            return
        }
        val trimmed = name.trimEnd('.')
        var nameLen = 0
        var first = true
        for (label in trimmed.split('.')) {
            if (label.isEmpty()) throw DnsCodecException("empty label")
            if (label.length > 63) throw DnsCodecException("label too long")
            if (!first) nameLen++
            nameLen += label.length
            if (nameLen > DnsConstants.MAX_DNS_NAME_LEN) throw DnsCodecException("name too long")
            val bytes = label.toByteArray(Charsets.UTF_8)
            out.write(bytes.size)
            out.write(bytes)
            first = false
        }
        out.write(0)
    }

    fun buildTunnelQname(payload: ByteArray, domain: String): String {
        val cleanDomain = domain.trim().trimEnd('.')
        val encoded = Base32Codec.encode(payload)
        val dotted = Dotifier.dotify(encoded)
        return if (dotted.isEmpty()) "$cleanDomain." else "$dotted.$cleanDomain."
    }
}
