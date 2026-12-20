package com.example.slipstream.core.dns

/**
 * Exact byte-for-byte port of crates/slipstream-dns/src/dots.rs (matching tools/vector_gen/gen_vectors.c).
 *
 * The C/Rust implementation pre-populates `buf` with the input bytes, reserves space for `(len - 1) / 57`
 * dots, and walks backward while decrementing `currentPos` on both dot insertions and character copies.
 * Replicating this exact loop guarantees wire parity with all Slipstream golden vectors.
 */
object Dotifier {
    const val SEGMENT_SIZE = 57

    fun dotify(input: String): String {
        if (input.isEmpty()) return ""
        val bytes = input.toByteArray(Charsets.US_ASCII)
        val len = bytes.size
        val dots = (len - 1) / SEGMENT_SIZE
        val newLen = len + dots

        val buf = ByteArray(newLen)
        bytes.copyInto(buf, destinationOffset = 0, startIndex = 0, endIndex = len)

        var src = len - 1
        var dst = newLen - 1
        var nextDot = if (len % SEGMENT_SIZE == 0) {
            len - SEGMENT_SIZE
        } else {
            len - (len % SEGMENT_SIZE)
        }
        var currentPos = len

        while (currentPos > 0) {
            if (currentPos == nextDot) {
                buf[dst] = '.'.code.toByte()
                dst--
                nextDot = (nextDot - SEGMENT_SIZE).coerceAtLeast(0)
                currentPos--
                continue
            }
            buf[dst] = buf[src]
            dst--
            src--
            currentPos--
        }

        return String(buf, Charsets.US_ASCII)
    }

    fun undotify(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch != '.') sb.append(ch)
        }
        return sb.toString()
    }
}
