package app.platform.client.repository

import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.factory.RetrofitFactory
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class RegistrationPowEndpointTest {

    private fun createApi(handler: (okhttp3.Request) -> Pair<Int, String>): IdentityApiService {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val request = chain.request()
                val (code, body) = handler(request)
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "Error")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        return RetrofitFactory.createService("https://unit.test.invalid/", client)
    }

    @Test
    fun solveRegistrationPowWithFallback_usesAccountsPowEndpointWhenAvailable() = runBlocking {
        val requestedPaths = mutableListOf<String>()
        val api = createApi { request ->
            requestedPaths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/api/v1/accounts/pow/challenge" -> 200 to """
                    {
                      "challengeId": "reg-pow-1",
                      "challenge": "lithoq-reg-challenge:",
                      "difficulty": 2,
                      "requiredPrefix": "00"
                    }
                """.trimIndent()
                else -> 500 to "{}"
            }
        }

        val repo = RegistrationRepository(apiService = api)
        val (challengeId, nonce) = repo.solveRegistrationPowWithFallback(api, difficulty = 2)

        assertEquals(listOf("/api/v1/accounts/pow/challenge"), requestedPaths)
        assertEquals("reg-pow-1", challengeId)
        assertNotNull(nonce)

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(("lithoq-reg-challenge:" + nonce).toByteArray(StandardCharsets.UTF_8))
        val hexPrefix = "%02x".format(digest[0])
        assertEquals("00", hexPrefix)
    }

    @Test
    fun solveRegistrationPowWithFallback_fallsBackToAuthPowEndpointWhenAccountsPowFails() = runBlocking {
        val requestedPaths = mutableListOf<String>()
        val api = createApi { request ->
            requestedPaths += request.url.encodedPath
            when (request.url.encodedPath) {
                "/api/v1/accounts/pow/challenge" -> 404 to """{"error":"Not Found"}"""
                "/api/v1/auth/pow/challenge" -> 200 to """
                    {
                      "challengeId": "auth-pow-2",
                      "challenge": "lithoq-auth-challenge:",
                      "difficulty": 2,
                      "requiredPrefix": "00"
                    }
                """.trimIndent()
                else -> 500 to "{}"
            }
        }

        val repo = RegistrationRepository(apiService = api)
        val (challengeId, nonce) = repo.solveRegistrationPowWithFallback(api, difficulty = 2)

        assertEquals(
            listOf("/api/v1/accounts/pow/challenge", "/api/v1/auth/pow/challenge"),
            requestedPaths
        )
        assertEquals("auth-pow-2", challengeId)
        assertTrue(!nonce.isNullOrBlank())
    }

    @Test
    fun solveRegistrationPowWithFallback_returnsNullPairWhenBothEndpointsFail() = runBlocking {
        val requestedPaths = mutableListOf<String>()
        val api = createApi { request ->
            requestedPaths += request.url.encodedPath
            503 to """{"error":"Unavailable"}"""
        }

        val repo = RegistrationRepository(apiService = api)
        val (challengeId, nonce) = repo.solveRegistrationPowWithFallback(api, difficulty = 2)

        assertEquals(
            listOf("/api/v1/accounts/pow/challenge", "/api/v1/auth/pow/challenge"),
            requestedPaths
        )
        assertNull(challengeId)
        assertNull(nonce)
    }
}
