package app.platform.client.core.network.transport

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import java.net.InetAddress
import java.net.ProxySelector
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Censorship-Resilient RFC 8484 DNS-over-HTTPS (DoH) Bootstrap Resolver.
 *
 * Uses hardcoded Anycast DoH endpoints (1.1.1.1, 8.8.8.8, 9.9.9.9) over TLS 1.3 so ISP
 * UDP port-53 DNS poisoning / NXDOMAIN blocking cannot blackhole sovereign domains.
 * Stores all cached answers strictly in RAM with bounded TTL (zero disk persistence).
 */
class CensorshipResilientDns(
    private val isDohEnabledProvider: () -> Boolean,
    private val isStrictDohProvider: () -> Boolean,
    private val proxySelectorProvider: (() -> ProxySelector?)? = null,
    private val systemDns: Dns = Dns.SYSTEM
) : Dns {

    private data class CachedRecord(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CachedRecord>()
    private val json = Json { ignoreUnknownKeys = true }

    private val dohBootstrapClient: OkHttpClient by lazy {
        val tlsSpec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
            .build()
        val builder = OkHttpClient.Builder()
            .connectionSpecs(listOf(tlsSpec))
            .cache(null)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .dns(systemDns)
        proxySelectorProvider?.invoke()?.let { builder.proxySelector(it) }
        app.platform.client.core.network.security.HybridPqcTlsConfigurator.applyToBuilder(builder)
        builder.build()
    }

    companion object {
        private val DOH_PROVIDERS = listOf(
            "https://1.1.1.1/dns-query",
            "https://1.0.0.1/dns-query",
            "https://8.8.8.8/resolve",
            "https://9.9.9.9:5053/dns-query"
        )
        private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val normalized = hostname.trim().lowercase()
        if (normalized.isEmpty()) {
            throw UnknownHostException("Hostname cannot be empty")
        }

        // Raw IP literals and local/emulator loopback bypass DoH directly
        if (IPV4_LITERAL_REGEX.matches(normalized) ||
            normalized.contains(":") ||
            normalized == "localhost" ||
            normalized == "10.0.2.2" ||
            normalized.endsWith(".local")
        ) {
            return systemDns.lookup(hostname)
        }

        if (!isDohEnabledProvider()) {
            return systemDns.lookup(hostname)
        }

        val now = System.currentTimeMillis()
        cache[normalized]?.let { entry ->
            if (now < entry.expiresAtMs && entry.addresses.isNotEmpty()) {
                return entry.addresses
            }
        }

        val resolved = resolveViaDohProviders(normalized)
        if (resolved.isNotEmpty()) {
            return resolved
        }

        if (isStrictDohProvider()) {
            throw UnknownHostException("Strict DoH failed to resolve $hostname across all DoH providers (failing closed against DNS poisoning).")
        }

        return systemDns.lookup(hostname)
    }

    fun clearCache() {
        cache.clear()
    }

    private fun resolveViaDohProviders(hostname: String): List<InetAddress> {
        var minTtlSeconds = 120L
        val results = mutableListOf<InetAddress>()

        for (endpoint in DOH_PROVIDERS) {
            try {
                for (recordType in listOf("A", "AAAA")) {
                    val url = endpoint.toHttpUrl().newBuilder()
                        .addQueryParameter("name", hostname)
                        .addQueryParameter("type", recordType)
                        .build()

                    val req = Request.Builder()
                        .url(url)
                        .header("Accept", "application/dns-json")
                        .get()
                        .build()

                    dohBootstrapClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        val bodyStr = resp.body?.string() ?: return@use
                        val root = json.parseToJsonElement(bodyStr).jsonObject
                        val answers = root["Answer"]?.jsonArray ?: return@use
                        for (element in answers) {
                            val obj = element.jsonObject
                            val type = obj["type"]?.jsonPrimitive?.intOrNull ?: continue
                            val data = obj["data"]?.jsonPrimitive?.content ?: continue
                            val ttl = obj["TTL"]?.jsonPrimitive?.intOrNull?.toLong() ?: 120L
                            if (type == 1 || type == 28) {
                                results.add(InetAddress.getByName(data))
                                minTtlSeconds = minOf(minTtlSeconds, ttl.coerceIn(30L, 300L))
                            }
                        }
                    }
                }
                if (results.isNotEmpty()) {
                    val unique = results.distinctBy { it.hostAddress }
                    cache[hostname] = CachedRecord(
                        addresses = unique,
                        expiresAtMs = System.currentTimeMillis() + (minTtlSeconds * 1000L)
                    )
                    return unique
                }
            } catch (_: Exception) {
                // Advance to next DoH bootstrap endpoint
            }
        }
        return emptyList()
    }
}
