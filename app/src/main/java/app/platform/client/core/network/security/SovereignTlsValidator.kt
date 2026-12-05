package app.platform.client.core.network.security

import okhttp3.CertificatePinner
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import okhttp3.internal.tls.OkHostnameVerifier

/**
 * Sovereign TLS & Cryptographic Anti-Pattern Enforcement Guard.
 *
 * Programmatically guarantees compliance with Google's official Android SSL/TLS guidelines:
 * 1. Prohibits any wildcard or empty HostnameVerifier (no 'verify { _, _ -> true }').
 * 2. Prohibits deprecated/broken protocols (SSLv3, TLS 1.0, TLS 1.1).
 * 3. Enforces presence of TLS 1.3 support.
 * 4. Enforces non-default SPKI CertificatePinner when [requireCertificatePinner] is true.
 */
object SovereignTlsValidator {

    /**
     * Audits an OkHttpClient instance to verify zero security regressions.
     * Throws [SecurityException] if any insecure anti-pattern is detected.
     */
    fun assertCompliant(client: OkHttpClient) {
        assertCompliant(client, requireCertificatePinner = false)
    }

    /**
     * Audits an OkHttpClient instance and optionally enforces active SPKI certificate pinning.
     */
    fun assertCompliant(client: OkHttpClient, requireCertificatePinner: Boolean) {
        // 1. Audit Hostname Verifier: must strictly be OkHttp's RFC 2818 OkHostnameVerifier
        val hostnameVerifier = client.hostnameVerifier
        if (hostnameVerifier !is OkHostnameVerifier) {
            throw SecurityException(
                "CRITICAL: Insecure or non-standard HostnameVerifier detected on OkHttpClient: ${hostnameVerifier.javaClass.name}"
            )
        }

        // 1b. Audit X509TrustManager: reject trust-all implementations that accept empty chains
        val trustManager = client.x509TrustManager
            ?: throw SecurityException("CRITICAL: Missing X509TrustManager on OkHttpClient.")
        val acceptedEmptyChain = try {
            trustManager.checkServerTrusted(emptyArray(), "RSA")
            true
        } catch (_: Throwable) {
            false
        }
        if (acceptedEmptyChain) {
            throw SecurityException(
                "CRITICAL: Permissive X509TrustManager detected on OkHttpClient: ${trustManager.javaClass.name}"
            )
        }

        // 2. Audit TLS Protocol versions: must contain TLS 1.3
        val connectionSpecs = client.connectionSpecs
        val supportedTlsVersions = connectionSpecs.flatMap { it.tlsVersions.orEmpty() }

        val hasTls13 = supportedTlsVersions.contains(TlsVersion.TLS_1_3)
        if (!hasTls13) {
            throw SecurityException("CRITICAL: TLS 1.3 protocol is missing from OkHttpClient connection specifications.")
        }

        val hasInsecureLegacyTls = supportedTlsVersions.any {
            it == TlsVersion.SSL_3_0 || it == TlsVersion.TLS_1_0 || it == TlsVersion.TLS_1_1
        }
        if (hasInsecureLegacyTls) {
            throw SecurityException("CRITICAL: Insecure legacy TLS protocol (SSLv3/TLS 1.0/TLS 1.1) permitted on OkHttpClient.")
        }

        // 3. Enforce SPKI Certificate Pinning and zero cleartext specs in release fail-closed builds
        if (requireCertificatePinner && connectionSpecs.any { !it.isTls }) {
            throw SecurityException("CRITICAL: Cleartext ConnectionSpec is prohibited on fail-closed OkHttpClient.")
        }
        if (requireCertificatePinner && client.certificatePinner == CertificatePinner.DEFAULT) {
            throw SecurityException("CRITICAL: SPKI CertificatePinner is missing on fail-closed OkHttpClient.")
        }
    }
}
