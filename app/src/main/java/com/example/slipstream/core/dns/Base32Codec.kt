package com.example.slipstream.core.dns

/**
 * Port of crates/slipstream-dns/src/base32.rs.
 * RFC 4648 alphabet, uppercase, no padding on encode; case-insensitive, dot-stripping decode.
 */
object Base32Codec {
    private const val ENCODE_TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    sealed class DecodeResult {
        data class Ok(val bytes: ByteArray) : DecodeResult()
        data class Err(val error: Base32Error) : DecodeResult()
    }

    enum class Base32Error(val message: String) {
        INVALID_LENGTH("invalid base32 length"),
        INVALID_CHAR("invalid base32 character"),
        INVALID_PADDING("invalid base32 padding")
    }

    fun encode(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val capacity = (input.size * 8 + 4) / 5
        val out = StringBuilder(capacity)
        var buffer = 0
        var bits = 0

        for (raw in input) {
            val byte = raw.toInt() and 0xFF
            buffer = (buffer shl 8) or byte
            bits += 8
            while (bits >= 5) {
                val shift = bits - 5
                val index = (buffer shr shift) and 0x1F
                out.append(ENCODE_TABLE[index])
                bits -= 5
            }
        }

        if (bits > 0) {
            val index = (buffer shl (5 - bits)) and 0x1F
            out.append(ENCODE_TABLE[index])
        }
        return out.toString()
    }

    fun decode(input: String): DecodeResult {
        if (input.isEmpty()) return DecodeResult.Ok(ByteArray(0))

        val cleaned = ByteArray(input.length)
        var cleanedLen = 0
        var sawPad = false

        for (ch in input) {
            val code = ch.code
            if (code > 127) return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val b = code.toByte()
            if (b == '.'.code.toByte()) continue
            if (b == '='.code.toByte()) {
                sawPad = true
                cleaned[cleanedLen++] = b
                continue
            }
            if (sawPad) return DecodeResult.Err(Base32Error.INVALID_PADDING)
            cleaned[cleanedLen++] = b
        }

        if (cleanedLen == 0) return DecodeResult.Ok(ByteArray(0))

        var len = cleanedLen
        var pad = 0
        while (len > 0 && cleaned[len - 1] == '='.code.toByte()) {
            pad++
            len--
        }

        if (pad > 0) {
            for (i in 0 until len) {
                if (cleaned[i] == '='.code.toByte()) {
                    return DecodeResult.Err(Base32Error.INVALID_PADDING)
                }
            }
            if (cleanedLen < 8 || cleanedLen % 8 != 0 || pad > 6) {
                return DecodeResult.Err(Base32Error.INVALID_PADDING)
            }
        }

        val rem = len % 8
        if (rem != 0 && rem != 2 && rem != 4 && rem != 5 && rem != 7) {
            return DecodeResult.Err(Base32Error.INVALID_LENGTH)
        }

        val out = ByteArray((len * 5) / 8 + 4)
        var outLen = 0
        var index = 0

        while (index + 8 <= len) {
            val v1 = decodeValue(cleaned[index]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v2 = decodeValue(cleaned[index + 1]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v3 = decodeValue(cleaned[index + 2]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v4 = decodeValue(cleaned[index + 3]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v5 = decodeValue(cleaned[index + 4]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v6 = decodeValue(cleaned[index + 5]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v7 = decodeValue(cleaned[index + 6]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v8 = decodeValue(cleaned[index + 7]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)

            out[outLen++] = ((v1 shl 3) or (v2 shr 2)).toByte()
            out[outLen++] = ((v2 shl 6) or (v3 shl 1) or (v4 shr 4)).toByte()
            out[outLen++] = ((v4 shl 4) or (v5 shr 1)).toByte()
            out[outLen++] = ((v5 shl 7) or (v6 shl 2) or (v7 shr 3)).toByte()
            out[outLen++] = ((v7 shl 5) or v8).toByte()
            index += 8
        }

        val remaining = len - index
        if (remaining > 0) {
            val v1 = decodeValue(cleaned[index]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            val v2 = decodeValue(cleaned[index + 1]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
            out[outLen++] = ((v1 shl 3) or (v2 shr 2)).toByte()
            if (remaining > 2) {
                val v3 = decodeValue(cleaned[index + 2]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
                val v4 = decodeValue(cleaned[index + 3]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
                out[outLen++] = ((v2 shl 6) or (v3 shl 1) or (v4 shr 4)).toByte()
                if (remaining > 4) {
                    val v5 = decodeValue(cleaned[index + 4]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
                    out[outLen++] = ((v4 shl 4) or (v5 shr 1)).toByte()
                    if (remaining > 5) {
                        val v6 = decodeValue(cleaned[index + 5]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
                        val v7 = decodeValue(cleaned[index + 6]) ?: return DecodeResult.Err(Base32Error.INVALID_CHAR)
                        out[outLen++] = ((v5 shl 7) or (v6 shl 2) or (v7 shr 3)).toByte()
                    }
                }
            }
        }

        return DecodeResult.Ok(out.copyOf(outLen))
    }

    private fun decodeValue(b: Byte): Int? {
        val c = b.toInt() and 0xFF
        return when (c) {
            in 'A'.code..'Z'.code -> c - 'A'.code
            in 'a'.code..'z'.code -> c - 'a'.code
            in '2'.code..'7'.code -> c - '2'.code + 26
            else -> null
        }
    }
}
