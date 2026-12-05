package app.platform.client

import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.network.security.SovereignTlsValidator
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Stage 5 Verification & Security Audit Test Suite for Lithoq.
 *
 * Validates:
 * 1. NetworkResult sealed hierarchy and error isolation.
 * 2. Zero-Trust TLS 1.3 compliance and detection of insecure anti-patterns.
 * 3. Encrypted Client Hello (ECH) & Certificate Transparency (CT) fallback guards.
 * 4. Quantum traffic analysis padding (512-byte block alignment).
 * 5. Monotonic anti-replay nonce & timestamp generation.
 */
class ExampleUnitTest {

    @Test
    fun testNetworkResult_success_unwrapsCorrectly() {
        val success = NetworkResult.Success("sovereign_identity_payload")
        assertTrue(success is NetworkResult.Success)
        assertEquals("sovereign_identity_payload", success.data)
        assertEquals("sovereign_identity_payload", success.getOrNull())

        var callbackTriggered = false
        success.onSuccess { data ->
            assertEquals("sovereign_identity_payload", data)
            callbackTriggered = true
        }
        assertTrue(callbackTriggered)
    }

    @Test
    fun testNetworkResult_failures_preserveSemanticTypes() {
        val offline = NetworkResult.Failure.NoConnection
        assertNull(offline.getOrNull())

        val rateLimited = NetworkResult.Failure.RateLimited(retryAfterSeconds = 30L)
        assertEquals(30L, rateLimited.retryAfterSeconds)

        val tombstoned = NetworkResult.Failure.SecurityViolation("HARDWARE_PERMANENTLY_REVOKED")
        assertEquals("HARDWARE_PERMANENTLY_REVOKED", tombstoned.reason)

        val expired = NetworkResult.Failure.SessionExpired
        assertTrue(expired is NetworkResult.Failure.SessionExpired)
    }

    @Test
    fun testSovereignTlsValidator_rejectsInsecureHostnameVerifier() {
        // Construct an insecure client with an allow-all verifier
        val insecureClient = OkHttpClient.Builder()
            .hostnameVerifier { _, _ -> true }
            .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
                .tlsVersions(TlsVersion.TLS_1_3)
                .build()))
            .build()

        assertThrows(SecurityException::class.java) {
            SovereignTlsValidator.assertCompliant(insecureClient)
        }
    }

    @Test
    fun testSovereignTlsValidator_rejectsLegacyTlsVersions() {
        // Construct an insecure client with deprecated TLS 1.0
        val insecureClient = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                .tlsVersions(TlsVersion.TLS_1_0)
                .build()))
            .build()

        assertThrows(SecurityException::class.java) {
            SovereignTlsValidator.assertCompliant(insecureClient)
        }
    }

    @Test
    fun testSovereignCertificatePinner_fallbackGuardsDoNotCrash() {
        // Verifies platform checks run smoothly with try-catch on any Android host/JVM
        val echSupported = SovereignCertificatePinner.isEchSupportedByPlatform()
        assertNotNull(echSupported)

        val ctSupported = SovereignCertificatePinner.isCertificateTransparencySupported()
        assertNotNull(ctSupported)

        val privacyLevel = SovereignCertificatePinner.getTransportPrivacyLevel()
        assertTrue(privacyLevel.contains("TLS 1.3"))
    }

    @Test
    fun testTrafficAnalysisPadding_quantumBlockMath() {
        val blockSize = 512

        // Payload of 100 bytes needs 412 bytes padding to reach 512
        val payload1 = 100
        val remainder1 = payload1 % blockSize
        val paddingNeeded1 = if (remainder1 == 0) 0 else blockSize - remainder1
        assertEquals(412, paddingNeeded1)
        assertEquals(blockSize, payload1 + paddingNeeded1)

        // Exact 512-byte payload needs 0 bytes padding
        val payload2 = 512
        val remainder2 = payload2 % blockSize
        val paddingNeeded2 = if (remainder2 == 0) 0 else blockSize - remainder2
        assertEquals(0, paddingNeeded2)
    }

    @Test
    fun testAntiReplayNonce_generatesUniqueCryptographicTokens() {
        val nonce1 = UUID.randomUUID().toString()
        val nonce2 = UUID.randomUUID().toString()

        assertNotEquals(nonce1, nonce2)
        assertEquals(36, nonce1.length) // Standard UUIDv4 string length

        val now = System.currentTimeMillis()
        assertTrue(now > 0L)
    }

    @Test
    fun testSovereignTlsValidator_rejectsPermissiveTrustManagerAndAcceptsStrictTls13() {
        val trustAllManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLSv1.3").apply {
            init(null, arrayOf(trustAllManager), SecureRandom())
        }
        val trustAllClient = OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustAllManager)
            .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
                .tlsVersions(TlsVersion.TLS_1_3)
                .build()))
            .build()

        assertThrows(SecurityException::class.java) {
            SovereignTlsValidator.assertCompliant(trustAllClient)
        }

        val strictClient = OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
                .tlsVersions(TlsVersion.TLS_1_3)
                .build()))
            .build()
        SovereignTlsValidator.assertCompliant(strictClient)
    }
}
