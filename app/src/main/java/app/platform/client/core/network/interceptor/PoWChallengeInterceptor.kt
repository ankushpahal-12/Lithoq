package app.platform.client.core.network.interceptor

import app.platform.client.core.crypto.pow.HashcashSolver
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * Autonomous Micro-PoW (mPoW) Challenge Interceptor.
 *
 * When the backend anti-abuse filter returns HTTP 428 (Precondition Required):
 * 1. Resolves the challenge from response headers ('X-PoW-Challenge-Id', 'X-PoW-Challenge',
 *    'X-PoW-Required-Prefix'), inline JSON challenge fields, or by fetching 'challengeEndpoint'.
 * 2. Invokes HashcashSolver across CPU cores to find the SHA-256 collision.
 * 3. Injects 'X-PoW-Challenge-Id' and 'X-PoW-Nonce' and replays the request seamlessly.
 */
class PoWChallengeInterceptor : Interceptor {

    private data class ResolvedChallenge(
        val challengeId: String,
        val challenge: String,
        val prefix: String
    )

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)

        if (response.code != 428) {
            return response
        }

        // Prevent infinite retry loops if caller already supplied PoW headers or replay still returns 428
        if (!request.header("X-PoW-Challenge-Id").isNullOrBlank() &&
            !request.header("X-PoW-Nonce").isNullOrBlank()
        ) {
            return response
        }

        val challengeSpec = resolveChallengeFrom428(chain, request, response) ?: return response

        val solution = runBlocking {
            HashcashSolver.solve(
                challengeId = challengeSpec.challengeId,
                challenge = challengeSpec.challenge,
                requiredPrefix = challengeSpec.prefix
            )
        }

        val powRequest = request.newBuilder()
            .header("X-PoW-Challenge-Id", solution.challengeId)
            .header("X-PoW-Nonce", solution.nonce)
            .build()

        return chain.proceed(powRequest)
    }

    private fun resolveChallengeFrom428(
        chain: Interceptor.Chain,
        originalRequest: Request,
        response: Response
    ): ResolvedChallenge? {
        // 1. Fast path: challenge metadata attached directly in HTTP 428 response headers
        val headerChallengeId = response.header("X-PoW-Challenge-Id")?.takeIf { it.isNotBlank() }
        val headerChallenge = response.header("X-PoW-Challenge")?.takeIf { it.isNotBlank() }
        if (headerChallengeId != null && headerChallenge != null) {
            val headerDifficulty = response.header("X-PoW-Difficulty")?.toIntOrNull()?.coerceIn(1, 8)
            val prefix = response.header("X-PoW-Required-Prefix")?.takeIf { it.isNotBlank() }
                ?: "0".repeat(headerDifficulty ?: 4)
            response.close()
            return ResolvedChallenge(headerChallengeId, headerChallenge, prefix)
        }

        // 2. Fallback: peek JSON body without losing body if we still need to return the original 428 response
        val jsonBody = parseJsonObject(
            try {
                response.peekBody(64L * 1024L).string()
            } catch (_: Exception) {
                null
            }
        ) ?: return null

        // 2A. Inline challenge fields inside 428 JSON body
        extractChallengeFromJson(jsonBody)?.let { inlineChallenge ->
            response.close()
            return inlineChallenge
        }

        // 2B. Fetch challengeEndpoint from 428 JSON body (e.g. "/api/v1/accounts/pow/challenge")
        val endpoint = jsonBody["challengeEndpoint"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null

        val targetUrl = originalRequest.url.resolve(endpoint) ?: return null

        // Close original 428 response before issuing challenge fetch + replay
        response.close()

        val challengeReq = Request.Builder()
            .url(targetUrl)
            .get()
            .build()

        val challengeResp = try {
            chain.proceed(challengeReq)
        } catch (_: Exception) {
            return null
        }

        return challengeResp.use { resp ->
            if (!resp.isSuccessful) return@use null
            val rawChallengeJson = try {
                resp.body?.string()
            } catch (_: Exception) {
                null
            }
            val parsed = parseJsonObject(rawChallengeJson) ?: return@use null
            extractChallengeFromJson(parsed)
        }
    }

    private fun parseJsonObject(raw: String?): JsonObject? {
        if (raw.isNullOrBlank()) return null
        return try {
            Json.parseToJsonElement(raw).jsonObject
        } catch (_: Exception) {
            null
        }
    }

    private fun extractChallengeFromJson(json: JsonObject): ResolvedChallenge? {
        val challengeId = json["challengeId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null
        val challenge = (json["challenge"] ?: json["challengeHex"])?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: return null
        val difficulty = json["difficulty"]?.jsonPrimitive?.intOrNull?.coerceIn(1, 8)
        val prefix = json["prefix"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: json["requiredPrefix"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: "0".repeat(difficulty ?: 4)
        return ResolvedChallenge(challengeId, challenge, prefix)
    }
}