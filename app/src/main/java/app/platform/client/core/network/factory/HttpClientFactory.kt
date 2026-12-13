package app.platform.client.core.network.factory

import app.platform.client.core.network.interceptor.AntiForensicCacheInterceptor
import app.platform.client.core.network.interceptor.TrafficAnalysisPaddingInterceptor
import app.platform.client.core.network.security.HybridPqcTlsConfigurator
import app.platform.client.core.network.security.SovereignTlsValidator
import okhttp3.Authenticator
import okhttp3.CertificatePinner
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import okhttp3.logging.HttpLoggingInterceptor
import java.net.Proxy
import java.net.ProxySelector
import java.util.concurrent.TimeUnit

/**
 * Hardened Zero-Trust OkHttpClient Factory.
 *
 * 1. Strict TLS 1.3 / 1.2 Protocol Enclosure (SSLv3, TLS 1.0, 1.1 prohibited).
 * 2. SPKI SHA-256 Multi-Tier Certificate Pinning against rogue CA / MITM interception.
 * 3. Anti-Forensic Zero-Disk Cache policy (builder.cache(null)).
 * 4. Uniform Traffic Analysis Padding against packet size fingerprinting.
 * 5. Optional Censorship-Resilient DoH Resolver & SOCKS5 / Tor Proxy support.
 * 6. Runtime fail-closed verification via [SovereignTlsValidator.assertCompliant].
 */
object HttpClientFactory {

    private const val TIMEOUT_CONNECT_SECONDS = 15L
    private const val TIMEOUT_READ_SECONDS = 30L
    private const val TIMEOUT_WRITE_SECONDS = 30L

    /**
     * Builds an OkHttpClient configured for quantum-safe sovereign identity operations.
     *
     * @param interceptors Operational interceptors (PlatformGuard, HardwareTombstone, DPoP, Auth)
     * @param authenticator Thread-safe token authenticator for seamless 401 handling
     * @param certificatePinner Multi-tier certificate pinner for production domains
     * @param isDebug If true, enables HTTP payload logging
     * @param dns Optional custom DNS-over-HTTPS resolver
     * @param proxy Optional SOCKS5 / Tor proxy
     */
    fun create(
        interceptors: List<Interceptor> = emptyList(),
        authenticator: Authenticator? = null,
        certificatePinner: CertificatePinner? = null,
        isDebug: Boolean = false,
        dns: Dns? = null,
        proxy: Proxy? = null,
        proxySelector: ProxySelector? = null
    ): OkHttpClient {
        // Strict restricted TLS 1.3 cipher suite specification
        val restrictedTlsSpec = ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
            .tlsVersions(TlsVersion.TLS_1_3)
            .build()

        // Modern fallback for enterprise networks requiring TLS 1.2
        val modernTlsFallbackSpec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
            .build()

        // Strictly TLS-only in release builds; allow ConnectionSpec.CLEARTEXT in debug so
        // localhost/10.0.2.2 dev endpoints permitted by debug network_security_config work cleanly.
        val specs = if (isDebug) {
            listOf(restrictedTlsSpec, modernTlsFallbackSpec, ConnectionSpec.CLEARTEXT)
        } else {
            listOf(restrictedTlsSpec, modernTlsFallbackSpec)
        }

        val builder = OkHttpClient.Builder()
            // 1. Enforce strict TLS 1.3 / 1.2 protocols + Hybrid PQC TLS (X25519MLKEM768) preference
            .connectionSpecs(specs)
            .also { HybridPqcTlsConfigurator.applyToBuilder(it) }

            // 2. Anti-Forensic: Strictly eliminate HTTP disk caching
            .cache(null)

            // 3. Tuned connection pooling for low latency
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(TIMEOUT_CONNECT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_READ_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_WRITE_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)

        if (dns != null) {
            builder.dns(dns)
        }
        if (proxy != null) {
            builder.proxy(proxy)
        } else if (proxySelector != null) {
            builder.proxySelector(proxySelector)
        }

        // 4. Attach Certificate Pinning if provided
        if (certificatePinner != null) {
            builder.certificatePinner(certificatePinner)
        }

        // 5. Attach Authenticator for automatic 401 refresh-token rotation
        if (authenticator != null) {
            builder.authenticator(authenticator)
        }

        // 6. Default Anti-Forensic & Privacy Interceptors
        builder.addInterceptor(AntiForensicCacheInterceptor())
        builder.addInterceptor(TrafficAnalysisPaddingInterceptor(blockSize = 512))

        // 7. Application Security Interceptors (PlatformGuard, DPoP, PoW, RateLimit, Auth, Tombstone)
        for (interceptor in interceptors) {
            builder.addInterceptor(interceptor)
        }

        // 8. Debug logging (strictly suppressed in fail-closed release builds)
        if (isDebug) {
            val logging = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BODY
            }
            builder.addInterceptor(logging)
        }

        val client = builder.build()
        SovereignTlsValidator.assertCompliant(client, requireCertificatePinner = !isDebug)
        return client
    }
}
