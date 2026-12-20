package com.example.slipstream.core.config

import com.example.slipstream.core.dns.toHexUpper
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class PinnedCertInfo(
    val subject: String,
    val issuer: String,
    val algorithm: String,
    val sha256Fingerprint: String,
    val notBefore: String,
    val notAfter: String,
    val serialHex: String,
    val derSizeBytes: Int
)

/**
 * Strict single-leaf PEM validator mirroring crates/slipstream-client/src/pinning.rs.
 * Rejects CA bundles (must contain exactly one X.509 certificate).
 */
object CertPinInspector {
    fun inspectPem(pemText: String): Result<PinnedCertInfo> {
        val trimmed = pemText.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Certificate PEM is empty"))
        }
        return try {
            val factory = CertificateFactory.getInstance("X.509")
            val certs = factory.generateCertificates(
                ByteArrayInputStream(trimmed.toByteArray(Charsets.UTF_8))
            )
            if (certs.size != 1) {
                return Result.failure(
                    IllegalArgumentException("Pinned cert must contain exactly one certificate (found ${certs.size})")
                )
            }
            val cert = certs.first() as X509Certificate
            val der = cert.encoded
            val digest = MessageDigest.getInstance("SHA-256").digest(der)
            val fingerprint = digest.toHexUpper().chunked(2).joinToString(":")
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm 'UTC'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            Result.success(
                PinnedCertInfo(
                    subject = cert.subjectX500Principal.name,
                    issuer = cert.issuerX500Principal.name,
                    algorithm = cert.publicKey.algorithm,
                    sha256Fingerprint = fingerprint,
                    notBefore = fmt.format(cert.notBefore),
                    notAfter = fmt.format(cert.notAfter),
                    serialHex = cert.serialNumber.toString(16).uppercase(Locale.US),
                    derSizeBytes = der.size
                )
            )
        } catch (err: Exception) {
            Result.failure(IllegalArgumentException("Failed to parse PEM: ${err.message}"))
        }
    }
}
