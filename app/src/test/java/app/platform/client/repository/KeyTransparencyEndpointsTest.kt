package app.platform.client.repository

import app.platform.client.core.crypto.pqc.MlDsaEngine
import app.platform.client.core.network.api.IdentityApiService
import app.platform.client.core.network.api.WitnessSignatureRequest
import app.platform.client.core.network.factory.RetrofitFactory
import app.platform.client.core.network.model.NetworkResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class KeyTransparencyEndpointsTest {

    private val json = Json { ignoreUnknownKeys = true }

    private data class RecordedHttpCall(
        val method: String,
        val encodedPath: String,
        val query: String?,
        val body: String?
    )

    private fun createApi(
        recordedCalls: MutableList<RecordedHttpCall>,
        handler: (okhttp3.Request) -> Pair<Int, String>
    ): IdentityApiService {
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val request = chain.request()
                val reqBody = request.body?.let { body ->
                    Buffer().use { buf ->
                        body.writeTo(buf)
                        buf.readUtf8()
                    }
                }
                recordedCalls += RecordedHttpCall(
                    method = request.method,
                    encodedPath = request.url.encodedPath,
                    query = request.url.encodedQuery,
                    body = reqBody
                )
                val (code, bodyText) = handler(request)
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "Error")
                    .body(bodyText.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        return RetrofitFactory.createService("https://unit.test.invalid/", client)
    }

    @Test
    fun fetchRecipientInclusionProof_usesPathEndpointAndStripsLeadingAt() = runBlocking {
        val calls = mutableListOf<RecordedHttpCall>()
        val api = createApi(calls) { request ->
            if (request.url.encodedPath == "/api/v1/keys/transparency/proof/alice_handle") {
                200 to """{"accountId":"acc-alice","deviceId":"dev-1","leafIndex":3}"""
            } else {
                404 to "{}"
            }
        }

        val repo = KeyTransparencyRepository(apiService = api)
        val res = repo.fetchRecipientInclusionProof(api, " @alice_handle ", deviceId = null)

        assertTrue(res.isSuccessful)
        assertEquals("acc-alice", res.body()?.accountId)
        assertEquals(1, calls.size)
        assertEquals("/api/v1/keys/transparency/proof/alice_handle", calls[0].encodedPath)
        assertNull(calls[0].query)
    }

    @Test
    fun fetchRecipientInclusionProof_fallsBackToQueryEndpointWhenPathFails() = runBlocking {
        val calls = mutableListOf<RecordedHttpCall>()
        val api = createApi(calls) { request ->
            when (request.url.encodedPath) {
                "/api/v1/keys/transparency/proof/acc-alice" -> 404 to """{"error":"Not found"}"""
                "/api/v1/keys/transparency/inclusion-proof" ->
                    200 to """{"accountId":"acc-alice","deviceId":"dev-fallback","leafIndex":1}"""
                else -> 500 to "{}"
            }
        }

        val repo = KeyTransparencyRepository(apiService = api)
        val res = repo.fetchRecipientInclusionProof(api, "acc-alice", deviceId = null)

        assertTrue(res.isSuccessful)
        assertEquals("dev-fallback", res.body()?.deviceId)
        assertEquals(
            listOf(
                "/api/v1/keys/transparency/proof/acc-alice",
                "/api/v1/keys/transparency/inclusion-proof"
            ),
            calls.map { it.encodedPath }
        )
    }

    @Test
    fun fetchRecipientInclusionProof_usesQueryEndpointDirectlyWhenDeviceIdProvided() = runBlocking {
        val calls = mutableListOf<RecordedHttpCall>()
        val api = createApi(calls) {
            200 to """{"accountId":"acc-alice","deviceId":"dev-9","leafIndex":4}"""
        }

        val repo = KeyTransparencyRepository(apiService = api)
        val res = repo.fetchRecipientInclusionProof(api, "acc-alice", deviceId = "dev-9")

        assertTrue(res.isSuccessful)
        assertEquals(1, calls.size)
        assertEquals("/api/v1/keys/transparency/inclusion-proof", calls[0].encodedPath)
        assertEquals("accountId=acc-alice&deviceId=dev-9", calls[0].query)
    }

    @Test
    fun publishEpochWithService_handlesEmpty200BodyAndValidJson() = runBlocking {
        val calls = mutableListOf<RecordedHttpCall>()
        var step = 0
        val api = createApi(calls) {
            step++
            when (step) {
                1 -> 200 to ""
                2 -> 200 to """{"epochId":7,"treeSize":42,"rootHashBase64":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="}"""
                else -> 200 to "not-valid-json"
            }
        }
        val repo = KeyTransparencyRepository(apiService = api)

        val emptyRes = repo.publishEpochWithService(api)
        assertTrue(emptyRes is NetworkResult.Success)
        assertNull((emptyRes as NetworkResult.Success).data)

        val populatedRes = repo.publishEpochWithService(api)
        assertTrue(populatedRes is NetworkResult.Success)
        val sth = (populatedRes as NetworkResult.Success).data
        assertNotNull(sth)
        assertEquals(7L, sth?.epochId)
        assertEquals(42L, sth?.treeSize)

        val malformedRes = repo.publishEpochWithService(api)
        assertTrue(malformedRes is NetworkResult.Failure.NetworkError)

        assertEquals(listOf("POST", "POST", "POST"), calls.map { it.method })
        assertTrue(calls.all { it.encodedPath == "/api/v1/keys/transparency/publish" })
    }

    @Test
    fun submitWitnessIfEligible_failsClosedAndSignsVerifiedEpochWithMlDsa44() = runBlocking {
        val rootDigest = MessageDigest.getInstance("SHA-256").digest("epoch-12-root".toByteArray())
        val rootB64 = Base64.getEncoder().encodeToString(rootDigest)
        val kp = MlDsaEngine.generateKeyPair()
        val calls = mutableListOf<RecordedHttpCall>()

        val api = createApi(calls) {
            200 to """{"epochId":12,"treeSize":18,"rootHashBase64":"$rootB64"}"""
        }
        val repo = KeyTransparencyRepository(apiService = api)

        val verifiedAudit = ConsistencyAuditResult(
            isVerified = true,
            firstTreeSize = 10L,
            secondTreeSize = 18L,
            firstRootBase64 = rootB64,
            secondRootBase64 = rootB64,
            proofPathSteps = 2,
            auditTimestamp = 1234L,
            message = "ok",
            epochId = 12L,
            latestWitnessSignaturesJson = null
        )

        // 1. Fail-closed: unverified consistency must never co-sign
        val unverifiedRes = repo.submitWitnessIfEligible(
            api = api,
            consistencyAudit = verifiedAudit.copy(isVerified = false),
            accountId = "alice",
            deviceId = "dev1",
            mlDsaPrivateKey = kp.privateKey,
            mlDsaPublicKey = kp.publicKey,
            lastWitnessedEpoch = -1L
        )
        assertTrue(unverifiedRes is NetworkResult.Success && unverifiedRes.data == null)
        assertTrue(calls.isEmpty())

        // 2. Deduplication: already co-signed epoch skips POST
        val dedupLocalRes = repo.submitWitnessIfEligible(
            api = api,
            consistencyAudit = verifiedAudit,
            accountId = "alice",
            deviceId = "dev1",
            mlDsaPrivateKey = kp.privateKey,
            mlDsaPublicKey = kp.publicKey,
            lastWitnessedEpoch = 12L
        )
        assertTrue(dedupLocalRes is NetworkResult.Success && dedupLocalRes.data == null)
        assertTrue(calls.isEmpty())

        // 3. Deduplication: witness already present in server STH JSON skips POST
        val sanitizedId = repo.buildSanitizedWitnessId("alice@corp/1", "dev:2\"bad")
        assertTrue(sanitizedId.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))
        val dedupServerRes = repo.submitWitnessIfEligible(
            api = api,
            consistencyAudit = verifiedAudit.copy(
                latestWitnessSignaturesJson = """[{"witnessId":"$sanitizedId","signature":"abc"}]"""
            ),
            accountId = "alice@corp/1",
            deviceId = "dev:2\"bad",
            mlDsaPrivateKey = kp.privateKey,
            mlDsaPublicKey = kp.publicKey,
            lastWitnessedEpoch = -1L
        )
        assertTrue(dedupServerRes is NetworkResult.Success && dedupServerRes.data == null)
        assertTrue(calls.isEmpty())

        // 4. Verified + unwitnessed epoch posts sanitized witnessId + verifiable ML-DSA-44 signature
        val submittedRes = repo.submitWitnessIfEligible(
            api = api,
            consistencyAudit = verifiedAudit,
            accountId = "alice@corp/1",
            deviceId = "dev:2\"bad",
            mlDsaPrivateKey = kp.privateKey,
            mlDsaPublicKey = kp.publicKey,
            lastWitnessedEpoch = 11L
        )
        assertTrue(submittedRes is NetworkResult.Success)
        assertEquals(12L, (submittedRes as NetworkResult.Success).data?.epochId)
        assertEquals(1, calls.size)
        assertEquals("POST", calls[0].method)
        assertEquals("/api/v1/keys/transparency/witness", calls[0].encodedPath)

        val posted = json.decodeFromString<WitnessSignatureRequest>(calls[0].body!!)
        assertEquals(12L, posted.epochId)
        assertEquals(sanitizedId, posted.witnessId)
        assertTrue(posted.witnessId.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))

        val signedMsg = repo.buildWitnessCoSignMessage(
            epochId = 12L,
            treeSize = 18L,
            rootHashBase64 = rootB64,
            witnessId = sanitizedId
        )
        val sigBytes = Base64.getDecoder().decode(posted.signatureBase64)
        assertTrue(MlDsaEngine.verify(signedMsg, sigBytes, kp.publicKey))
    }
}
