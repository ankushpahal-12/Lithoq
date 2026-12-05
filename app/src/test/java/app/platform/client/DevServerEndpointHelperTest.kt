package app.platform.client

import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.factory.HttpClientFactory
import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import app.platform.client.core.network.security.SovereignTlsValidator
import app.platform.client.ui.screens.components.DevServerEndpointHelper
import app.platform.client.ui.screens.components.EndpointValidationResult
import com.sun.net.httpserver.HttpServer
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.TlsVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

class DevServerEndpointHelperTest {

    @Test
    fun validateEndpoints_normalizesAllThreeServicesIncludingFileVault8083() {
        val result = DevServerEndpointHelper.validateEndpoints(
            rawIdentityUrl = "localhost:8081",
            rawMessagingUrl = "http://localhost:8082",
            rawFileUrl = "localhost:8083/",
            isDebugBuild = true
        )
        assertTrue(result is EndpointValidationResult.Valid)
        val endpoints = (result as EndpointValidationResult.Valid).endpoints
        assertEquals("http://localhost:8081/", endpoints.identityUrl)
        assertEquals("http://localhost:8082/", endpoints.messagingUrl)
        assertEquals("http://localhost:8083/", endpoints.fileUrl)
    }

    @Test
    fun validateEndpoints_flagsMissingOrInvalidFileVaultUrlExplicitly() {
        val result = DevServerEndpointHelper.validateEndpoints(
            rawIdentityUrl = "http://localhost:8081/",
            rawMessagingUrl = "http://localhost:8082/",
            rawFileUrl = "",
            isDebugBuild = true
        )
        assertTrue(result is EndpointValidationResult.Invalid)
        val message = (result as EndpointValidationResult.Invalid).message
        assertTrue(message.contains("File Vault (:8083)"))
    }

    @Test
    fun validateEndpoints_rejectsCleartextHttpWhenNotDebugBuild() {
        val result = DevServerEndpointHelper.validateEndpoints(
            rawIdentityUrl = "http://localhost:8081/",
            rawMessagingUrl = "https://api.lithoq.org/",
            rawFileUrl = "https://api.lithoq.org/",
            isDebugBuild = false
        )
        assertTrue(result is EndpointValidationResult.Invalid)
        assertTrue((result as EndpointValidationResult.Invalid).message.contains("Identity (:8081)"))
    }

    @Test
    fun deriveSiblingUrls_swapsExplicit8081PortOrSharesReverseProxyOrigin() {
        val portDerived = DevServerEndpointHelper.deriveSiblingUrls(
            rawIdentityUrl = "http://10.0.2.2:8081",
            isDebugBuild = true
        )
        assertNotNull(portDerived)
        assertEquals("http://10.0.2.2:8081/", portDerived!!.identityUrl)
        assertEquals("http://10.0.2.2:8082/", portDerived.messagingUrl)
        assertEquals("http://10.0.2.2:8083/", portDerived.fileUrl)

        val proxyDerived = DevServerEndpointHelper.deriveSiblingUrls(
            rawIdentityUrl = "https://edge.lithoq.example/gw",
            isDebugBuild = true
        )
        assertNotNull(proxyDerived)
        assertEquals("https://edge.lithoq.example/gw/", proxyDerived!!.identityUrl)
        assertEquals("https://edge.lithoq.example/gw/", proxyDerived.messagingUrl)
        assertEquals("https://edge.lithoq.example/gw/", proxyDerived.fileUrl)

        assertNull(DevServerEndpointHelper.deriveSiblingUrls("   ", isDebugBuild = true))
    }

    @Test
    fun detectNonLoopbackCleartextHosts_allowsLoopbackAndHttpsButFlagsLanHttp() {
        val safe = DevServerEndpointHelper.detectNonLoopbackCleartextHosts(
            "http://localhost:8081/",
            "http://127.0.0.1:8082/",
            "http://10.0.2.2:8083/",
            "https://192.168.1.10:8083/"
        )
        assertTrue(safe.isEmpty())

        val flagged = DevServerEndpointHelper.detectNonLoopbackCleartextHosts(
            "http://localhost:8081/",
            "http://192.168.1.10:8083/"
        )
        assertEquals(listOf("192.168.1.10"), flagged)
    }

    @Test
    fun formatCompactEndpointSummary_marksDifferentHostsAsCustom() {
        assertEquals(
            "localhost:8081",
            DevServerEndpointHelper.formatCompactEndpointSummary(
                "http://localhost:8081/",
                "http://localhost:8082/",
                "http://localhost:8083/"
            )
        )
        assertEquals(
            "localhost:8081 (+custom)",
            DevServerEndpointHelper.formatCompactEndpointSummary(
                "http://localhost:8081/",
                "http://localhost:8082/",
                "https://files.example.org/"
            )
        )
    }

    @Test
    fun networkModule_resolveDefaultBaseUrl_supports8083ForEmulatorLocalhostAndRelease() {
        assertEquals(
            "http://10.0.2.2:8083/",
            NetworkModule.resolveDefaultBaseUrl(port = 8083, buildConfigOverride = "", isEmulator = true, isDebugBuild = true)
        )
        assertEquals(
            "http://localhost:8083/",
            NetworkModule.resolveDefaultBaseUrl(port = 8083, buildConfigOverride = "", isEmulator = false, isDebugBuild = true)
        )
        assertEquals(
            "https://${SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN}/",
            NetworkModule.resolveDefaultBaseUrl(port = 8083, buildConfigOverride = "", isEmulator = true, isDebugBuild = false)
        )
    }

    @Test
    fun httpClientFactory_debugAllowsLocalCleartextHttp_releaseEnforcesTlsOnlyAndPinning() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/health") { exchange ->
            val bytes = "ok".toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val debugClient = HttpClientFactory.create(isDebug = true)
            assertTrue(debugClient.connectionSpecs.any { !it.isTls })

            val response = debugClient.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:${server.address.port}/health")
                    .get()
                    .build()
            ).execute()
            response.use {
                assertEquals(200, it.code)
                assertEquals("ok", it.body?.string())
            }
        } finally {
            server.stop(0)
        }

        val releaseClient = HttpClientFactory.create(
            isDebug = false,
            certificatePinner = SovereignCertificatePinner.create(
                productionHostname = SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN,
                isDebug = false,
                customPins = listOf("sha256/TestValidNonPlaceholderPinHash1234567890abcd=")
            )
        )
        assertTrue(releaseClient.connectionSpecs.all { it.isTls })
        SovereignTlsValidator.assertCompliant(releaseClient, requireCertificatePinner = true)

        val sneakyCleartextClient = OkHttpClient.Builder()
            .connectionSpecs(
                listOf(
                    ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS)
                        .tlsVersions(TlsVersion.TLS_1_3)
                        .build(),
                    ConnectionSpec.CLEARTEXT
                )
            )
            .certificatePinner(
                SovereignCertificatePinner.create(
                    productionHostname = SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN,
                    isDebug = false,
                    customPins = listOf("sha256/TestValidNonPlaceholderPinHash1234567890abcd=")
                )!!
            )
            .build()
        assertThrows(SecurityException::class.java) {
            SovereignTlsValidator.assertCompliant(sneakyCleartextClient, requireCertificatePinner = true)
        }
    }
}
