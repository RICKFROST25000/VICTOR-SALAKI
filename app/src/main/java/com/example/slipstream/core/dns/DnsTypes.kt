package com.example.slipstream.core.dns

/**
 * Port of crates/slipstream-dns/src/types.rs.
 */
object DnsConstants {
    const val RR_A: Int = 1
    const val RR_TXT: Int = 16
    const val RR_OPT: Int = 41
    const val CLASS_IN: Int = 1
    const val EDNS_UDP_PAYLOAD: Int = 1232
    const val MAX_DNS_QUERY_SIZE: Int = 512
    const val MAX_DNS_NAME_LEN: Int = 253
    const val DEFAULT_TXT_TTL: Long = 60L
}

enum class Rcode(val code: Int, val wireName: String) {
    OK(0, "OK"),
    FORMAT_ERROR(1, "FORMAT_ERROR"),
    SERVER_FAILURE(2, "SERVER_FAILURE"),
    NAME_ERROR(3, "NAME_ERROR");

    companion object {
        fun fromInt(value: Int): Rcode? = entries.firstOrNull { it.code == value }
    }
}

data class DnsQuestion(
    val name: String,
    val qtype: Int,
    val qclass: Int
)

data class DecodedQuery(
    val id: Int,
    val rd: Boolean,
    val cd: Boolean,
    val question: DnsQuestion,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedQuery) return false
        return id == other.id &&
            rd == other.rd &&
            cd == other.cd &&
            question == other.question &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + rd.hashCode()
        result = 31 * result + cd.hashCode()
        result = 31 * result + question.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

sealed class DecodeQueryResult {
    data class Success(val query: DecodedQuery) : DecodeQueryResult()
    data object Drop : DecodeQueryResult()
    data class Reply(
        val id: Int,
        val rd: Boolean,
        val cd: Boolean,
        val question: DnsQuestion?,
        val rcode: Rcode
    ) : DecodeQueryResult()
}

data class QueryParams(
    val id: Int,
    val qname: String,
    val qtype: Int = DnsConstants.RR_TXT,
    val qclass: Int = DnsConstants.CLASS_IN,
    val rd: Boolean = true,
    val cd: Boolean = false,
    val qdcount: Int = 1,
    val isQuery: Boolean = true
)

data class ResponseParams(
    val id: Int,
    val rd: Boolean,
    val cd: Boolean,
    val question: DnsQuestion,
    val payload: ByteArray? = null,
    val rcode: Rcode? = null
)

class DnsCodecException(message: String) : Exception(message)

fun ByteArray.toHexUpper(): String {
    val hex = "0123456789ABCDEF"
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = hex[v ushr 4]
        out[i * 2 + 1] = hex[v and 0x0F]
    }
    return String(out)
}

fun String.hexToByteArrayOrNull(): ByteArray? {
    val cleaned = replace(" ", "").replace("\n", "").replace("\r", "").replace(":", "")
    if (cleaned.length % 2 != 0) return null
    val out = ByteArray(cleaned.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(cleaned[i * 2], 16)
        val lo = Character.digit(cleaned[i * 2 + 1], 16)
        if (hi == -1 || lo == -1) return null
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}
