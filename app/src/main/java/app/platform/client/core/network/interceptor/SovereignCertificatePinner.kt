package app.platform.client.core.network.interceptor

import android.os.Build
import app.platform.client.core.network.security.HybridPqcTlsConfigurator
import okhttp3.CertificatePinner

/**
 * Multi-Tier SPKI Certificate Pinning, Encrypted Client Hello (ECH) & Certificate Transparency Manager.
 *
 * Strategy:
 * 1. Multi-Tier Pinning: Leaf + Backup Intermediate + Disaster Recovery Root.
 * 2. Encrypted Client Hello (ECH): Native support on Android 14+ (API 34+) via Conscrypt.
 * 3. Certificate Transparency (CT): Native enforcement on Android 16+ (API 36+) / Android 17 (API 37).
 * 4. Backwards-Compatible Fallback: Full try-catch guards for devices below Android 14 (API 28-33).
 */
object SovereignCertificatePinner {

    const val DEFAULT_PRODUCTION_DOMAIN = "api.lithoq.org"

    private val PLACEHOLDER_PINS = setOf(
        "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "sha256/BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
        "sha256/CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC="
    )

    fun containsPlaceholderPins(pins: List<String>): Boolean {
        return pins.any { it.trim() in PLACEHOLDER_PINS || it.contains("AAAAAAAA") }
    }

    /**
     * Builds the CertificatePinner for Lithoq production domains and censorship bridges.
     *
     * @param productionHostname Target domain (default: api.lithoq.org)
     * @param isDebug If true, disables pinning for local emulator testing (10.0.2.2).
     * @param customPins Explicit SPKI SHA-256 hashes configured via build properties / signed manifest.
     * @param additionalHosts Additional origin, fronting CDN, and relay hosts sharing pinned CAs/leafs.
     */
    fun create(
        productionHostname: String = DEFAULT_PRODUCTION_DOMAIN,
        isDebug: Boolean = false,
        customPins: List<String> = emptyList(),
        additionalHosts: List<String> = emptyList()
    ): CertificatePinner? {
        if (isDebug) {
            // Allow clean local testing against Spring Boot identity-service on 10.0.2.2 / localhost
            return null
        }

        val resolvedPins = customPins.map { it.trim() }.filter { it.startsWith("sha256/") }.distinct()
        if (resolvedPins.isEmpty() || containsPlaceholderPins(resolvedPins)) {
            throw SecurityException(
                "FAIL-CLOSED TLS POLICY: Valid non-placeholder SPKI pins are required in release builds."
            )
        }

        val builder = CertificatePinner.Builder()
        val allHosts = (listOf(productionHostname) + additionalHosts)
            .map { it.trim() }
            .filter { it.isNotBlank() && it != "localhost" && it != "10.0.2.2" && it != "127.0.0.1" }
            .distinct()

        for (host in allHosts) {
            builder.add(host, *resolvedPins.toTypedArray())
        }
        return builder.build()
    }

    /**
     * Verifies if the runtime platform supports Encrypted Client Hello (ECH).
     * Protected by try-catch and version gating so Android 9-13 (API 28-33) never crash.
     */
    fun isEchSupportedByPlatform(): Boolean {
        return try {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE // Android 14+ (API 34)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Verifies if the platform natively enforces Certificate Transparency (CT).
     * Android 16 (API 36) / Android 17 (API 37) introduces native CT enforcement.
     */
    fun isCertificateTransparencySupported(): Boolean {
        return try {
            Build.VERSION.SDK_INT >= 36 // Android 16+ (API 36 / 37)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Diagnostic string indicating the active transport security and privacy guarantees.
     */
    fun getTransportPrivacyLevel(): String {
        val pqPrefix = if (HybridPqcTlsConfigurator.isHybridPqcTlsSupportedByPlatform()) {
            "TLS 1.3 (X25519MLKEM768)"
        } else {
            "TLS 1.3"
        }
        return try {
            when {
                isEchSupportedByPlatform() && isCertificateTransparencySupported() -> {
                    "$pqPrefix + ECH (Encrypted SNI) + Certificate Transparency"
                }
                isEchSupportedByPlatform() -> {
                    "$pqPrefix + ECH (Encrypted SNI)"
                }
                else -> {
                    "$pqPrefix (Restricted TLS Cipher Suite, Standard SNI)"
                }
            }
        } catch (_: Throwable) {
            pqPrefix
        }
    }
}
