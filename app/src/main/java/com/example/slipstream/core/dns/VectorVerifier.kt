package com.example.slipstream.core.dns

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class VectorCheckResult(
    val name: String,
    val mode: String,
    val expectedAction: String,
    val passed: Boolean,
    val detail: String,
    val packetHexSample: String
)

data class VectorSuiteSummary(
    val schemaVersion: Int,
    val total: Int,
    val passed: Int,
    val failed: Int,
    val results: List<VectorCheckResult>
)

/**
 * Verifies the bundled fixtures/vectors/dns-vectors.json golden vectors
 * against the pure-Kotlin DnsWireCodec, Base32Codec, Dotifier, and DnsNameCodec.
 */
object VectorVerifier {
    fun runFromAssets(context: Context): VectorSuiteSummary {
        val raw = context.assets.open("dns-vectors.json").bufferedReader().use { it.readText() }
        return verifyJson(raw)
    }

    fun verifyJson(rawJson: String): VectorSuiteSummary {
        val root = Json.parseToJsonElement(rawJson).jsonObject
        val schemaVersion = root["schema_version"]?.jsonPrimitive?.int ?: 0
        val vectors = root["vectors"]?.jsonArray.orEmpty()
        val results = mutableListOf<VectorCheckResult>()

        for (item in vectors) {
            val obj = item.jsonObject
            val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
            val mode = obj["mode"]?.jsonPrimitive?.content.orEmpty()
            val expectedAction = obj["expected_action"]?.jsonPrimitive?.content.orEmpty()
            val domain = obj["domain"]?.jsonPrimitive?.content.orEmpty()
            val id = obj["id"]?.jsonPrimitive?.int ?: 0

            try {
                val res = when (mode) {
                    "normal" -> verifyNormalVector(obj, name, mode, expectedAction, domain, id)
                    "raw" -> verifyRawVector(obj, name, mode, expectedAction, domain)
                    "qtype" -> verifyErrorVector(obj, name, mode, expectedAction, domain, Rcode.NAME_ERROR)
                    else -> verifyErrorVector(obj, name, mode, expectedAction, domain, null)
                }
                results.add(res)
            } catch (err: Exception) {
                results.add(
                    VectorCheckResult(
                        name = name,
                        mode = mode,
                        expectedAction = expectedAction,
                        passed = false,
                        detail = err.message ?: "Verification error",
                        packetHexSample = ""
                    )
                )
            }
        }

        val passed = results.count { it.passed }
        return VectorSuiteSummary(
            schemaVersion = schemaVersion,
            total = results.size,
            passed = passed,
            failed = results.size - passed,
            results = results
        )
    }

    private fun verifyNormalVector(
        obj: kotlinx.serialization.json.JsonObject,
        name: String,
        mode: String,
        expectedAction: String,
        domain: String,
        id: Int
    ): VectorCheckResult {
        val payloadHex = obj["payload_hex"]?.jsonPrimitive?.content.orEmpty()
        val payload = payloadHex.hexToByteArrayOrNull() ?: ByteArray(0)
        val expectedQname = obj["qname"]?.jsonPrimitive?.content.orEmpty()
        val expectedQueryHex = obj["query"]?.jsonObject?.get("packet_hex")?.jsonPrimitive?.content.orEmpty()
        val expectedRespOkHex = obj["response_ok"]?.jsonObject?.get("packet_hex")?.jsonPrimitive?.content.orEmpty()
        val expectedRespNoDataHex = obj["response_no_data"]?.jsonObject?.get("packet_hex")?.jsonPrimitive?.content.orEmpty()

        val actualQname = DnsNameCodec.buildTunnelQname(payload, domain)
        val actualQuery = DnsWireCodec.encodeQuery(QueryParams(id = id, qname = actualQname))
        val actualQueryHex = actualQuery.toHexUpper()

        val decoded = DnsWireCodec.decodeQuery(actualQuery, domain)
        val decodedOk = decoded is DecodeQueryResult.Success &&
            decoded.query.payload.contentEquals(payload) &&
            decoded.query.id == id

        val question = DnsQuestion(actualQname, DnsConstants.RR_TXT, DnsConstants.CLASS_IN)
        val actualRespOk = DnsWireCodec.encodeResponse(
            ResponseParams(id = id, rd = true, cd = false, question = question, payload = payload)
        )
        val actualRespOkHex = actualRespOk.toHexUpper()
        val decodedRespOk = DnsWireCodec.decodeResponse(actualRespOk)
        val respPayloadOk = decodedRespOk?.contentEquals(payload) == true

        val actualRespNoData = DnsWireCodec.encodeResponse(
            ResponseParams(id = id, rd = true, cd = false, question = question, payload = null)
        )
        val actualRespNoDataHex = actualRespNoData.toHexUpper()
        val decodedRespNoDataNull = DnsWireCodec.decodeResponse(actualRespNoData) == null

        val checks = listOf(
            "qname" to (actualQname == expectedQname),
            "query" to (actualQueryHex == expectedQueryHex),
            "decodeQuery" to decodedOk,
            "respOk" to (actualRespOkHex == expectedRespOkHex),
            "decodeResp" to respPayloadOk,
            "respNx" to (actualRespNoDataHex == expectedRespNoDataHex),
            "nxNull" to decodedRespNoDataNull
        )
        val failed = checks.filter { !it.second }.map { it.first }
        val passed = failed.isEmpty()
        val detail = if (passed) {
            "Exact byte match: query ${actualQuery.size}B, resp ${actualRespOk.size}B, nx ${actualRespNoData.size}B"
        } else {
            "Mismatch in: ${failed.joinToString(", ")}"
        }
        return VectorCheckResult(name, mode, expectedAction, passed, detail, actualQueryHex.take(64))
    }

    private fun verifyRawVector(
        obj: kotlinx.serialization.json.JsonObject,
        name: String,
        mode: String,
        expectedAction: String,
        domain: String
    ): VectorCheckResult {
        val rawHex = obj["raw_packet_hex"]?.jsonPrimitive?.content
            ?: obj["query"]?.jsonObject?.get("packet_hex")?.jsonPrimitive?.content.orEmpty()
        val packet = rawHex.hexToByteArrayOrNull() ?: return VectorCheckResult(
            name, mode, expectedAction, false, "Invalid hex in fixture", ""
        )
        val decoded = DnsWireCodec.decodeQuery(packet, domain)
        val passed = when (expectedAction) {
            "drop" -> decoded is DecodeQueryResult.Drop
            "reply" -> decoded is DecodeQueryResult.Reply || decoded is DecodeQueryResult.Success
            else -> true
        }
        val detail = when (decoded) {
            is DecodeQueryResult.Drop -> "Dropped malformed packet (${packet.size}B)"
            is DecodeQueryResult.Reply -> "Replied ${decoded.rcode.wireName}"
            is DecodeQueryResult.Success -> "Decoded ${decoded.query.payload.size}B payload"
        }
        return VectorCheckResult(name, mode, expectedAction, passed, detail, rawHex.take(64))
    }

    private fun verifyErrorVector(
        obj: kotlinx.serialization.json.JsonObject,
        name: String,
        mode: String,
        expectedAction: String,
        domain: String,
        fallbackRcode: Rcode?
    ): VectorCheckResult {
        val queryHex = obj["query"]?.jsonObject?.get("packet_hex")?.jsonPrimitive?.content.orEmpty()
        val expectedRcodeName = obj["expected_rcode"]?.jsonPrimitive?.content
            ?: obj["response"]?.jsonObject?.get("rcode")?.jsonPrimitive?.content
            ?: fallbackRcode?.wireName
        val packet = queryHex.hexToByteArrayOrNull() ?: return VectorCheckResult(
            name, mode, expectedAction, false, "Invalid query hex", ""
        )
        val decoded = DnsWireCodec.decodeQuery(packet, domain)
        val passed = when (expectedAction) {
            "drop" -> decoded is DecodeQueryResult.Drop
            "reply" -> decoded is DecodeQueryResult.Reply &&
                (expectedRcodeName == null || decoded.rcode.wireName == expectedRcodeName)
            else -> decoded is DecodeQueryResult.Reply
        }
        val detail = when (decoded) {
            is DecodeQueryResult.Drop -> "Dropped packet"
            is DecodeQueryResult.Reply -> "RCODE=${decoded.rcode.wireName} (expected ${expectedRcodeName ?: "error"})"
            is DecodeQueryResult.Success -> "Unexpected success (${decoded.query.payload.size}B)"
        }
        return VectorCheckResult(name, mode, expectedAction, passed, detail, queryHex.take(64))
    }
}
