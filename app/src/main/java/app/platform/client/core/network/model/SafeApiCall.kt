package app.platform.client.core.network.model

import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.FaultSource
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.monitor.NetworkMonitor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import retrofit2.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Universal safe execution wrapper for all Retrofit suspend calls in Lithoq.
 *
 * Catches all network volatility, rate-limits, and SSL anomalies, mapping them
 * to strongly-typed domain results without crashing the caller.
 */
suspend fun <T> safeApiCall(
    networkMonitor: NetworkMonitor? = null,
    apiCall: suspend () -> Response<T>
): NetworkResult<T> {
    // 1. Fast pre-flight check: fail immediately if device is offline
    if (networkMonitor != null && !networkMonitor.isCurrentlyOnline()) {
        return NetworkResult.Failure.NoConnection
    }

    return try {
        val response = apiCall()
        val body = response.body()

        if (response.isSuccessful && body != null) {
            NetworkResult.Success(body)
        } else {
            val errorBodyString = try {
                response.errorBody()?.string()
            } catch (_: Exception) {
                null
            }
            val parsedJson = try {
                errorBodyString?.takeIf { it.isNotBlank() }?.let { Json.parseToJsonElement(it).jsonObject }
            } catch (_: Exception) {
                null
            }
            val correlationId = response.headers()["X-Correlation-Id"]?.trim()?.takeIf { it.isNotBlank() }
                ?: parsedJson?.get("correlationId")?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: response.raw().request.header("X-Correlation-Id")?.trim()?.takeIf { it.isNotBlank() }
            val endpointTag = "${response.raw().request.method} ${response.raw().request.url.encodedPath}"
            val parsedMessage = parsedJson?.get("message")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }

            when (response.code()) {
                401 -> NetworkResult.Failure.SessionExpired
                403 -> {
                    if (errorBodyString?.contains("HARDWARE_PERMANENTLY_REVOKED") == true ||
                        errorBodyString?.contains("BRICK_AND_TERMINATE") == true
                    ) {
                        GlobalFaultHandler.recordFault(
                            source = FaultSource.SECURITY_POLICY,
                            title = "Device Hardware Revoked",
                            message = parsedMessage ?: "Hardware tombstone triggered by security filter.",
                            correlationId = correlationId,
                            severity = FaultSeverity.CRITICAL,
                            endpointOrComponent = endpointTag,
                            httpStatus = 403,
                            surfaceAlert = false
                        )
                        NetworkResult.Failure.SecurityViolation("HARDWARE_PERMANENTLY_REVOKED", correlationId)
                    } else {
                        NetworkResult.Failure.HttpError(
                            code = 403,
                            rawError = errorBodyString,
                            message = errorBodyString ?: "Access Forbidden",
                            correlationId = correlationId
                        )
                    }
                }
                429 -> {
                    val retryAfter = response.headers()["Retry-After"]?.toLongOrNull()
                    NetworkResult.Failure.RateLimited(
                        retryAfterSeconds = retryAfter,
                        correlationId = correlationId
                    )
                }
                else -> {
                    if (response.code() >= 500) {
                        GlobalFaultHandler.recordFault(
                            source = FaultSource.NETWORK_API,
                            title = "Server Error (HTTP ${response.code()})",
                            message = parsedMessage ?: errorBodyString ?: "Server returned HTTP ${response.code()}",
                            correlationId = correlationId,
                            severity = FaultSeverity.ERROR,
                            endpointOrComponent = endpointTag,
                            httpStatus = response.code(),
                            surfaceAlert = true
                        )
                    }
                    NetworkResult.Failure.HttpError(
                        code = response.code(),
                        rawError = errorBodyString,
                        message = errorBodyString ?: "Server returned HTTP ${response.code()}",
                        correlationId = correlationId
                    )
                }
            }
        }
    } catch (e: UnknownHostException) {
        NetworkResult.Failure.NoConnection
    } catch (e: SSLPeerUnverifiedException) {
        // Active MITM attack detected or SPKI Certificate Pinning mismatch
        val reason = "SSL_PIN_MISMATCH: Server certificate did not match pinned SPKI hashes."
        GlobalFaultHandler.recordFault(
            source = FaultSource.SECURITY_POLICY,
            title = "TLS Certificate Pin Mismatch",
            message = reason,
            severity = FaultSeverity.CRITICAL,
            throwable = e,
            surfaceAlert = true
        )
        NetworkResult.Failure.SecurityViolation(reason)
    } catch (e: SSLHandshakeException) {
        // Diagnosis for Fix D: Detects missing intermediate CA in Spring Boot chain
        val errorMsg = if (e.message?.contains("CertPathValidatorException") == true ||
            e.cause?.message?.contains("Trust anchor") == true
        ) {
            "SSL_HANDSHAKE_FAILED: Missing Intermediate CA certificate in server chain or untrusted Root CA."
        } else {
            "SSL_HANDSHAKE_FAILED: ${e.message}"
        }
        GlobalFaultHandler.recordFault(
            source = FaultSource.SECURITY_POLICY,
            title = "TLS Handshake Failed",
            message = errorMsg,
            severity = FaultSeverity.CRITICAL,
            throwable = e,
            surfaceAlert = true
        )
        NetworkResult.Failure.SecurityViolation(errorMsg)
    } catch (e: SocketTimeoutException) {
        NetworkResult.Failure.NetworkError(e)
    } catch (e: IOException) {
        NetworkResult.Failure.NetworkError(e)
    } catch (e: Exception) {
        GlobalFaultHandler.recordFault(
            source = FaultSource.NETWORK_API,
            title = "Unexpected Client Network Exception",
            message = e.message ?: e.javaClass.simpleName,
            severity = FaultSeverity.ERROR,
            throwable = e,
            surfaceAlert = true
        )
        NetworkResult.Failure.NetworkError(e)
    }
}

/**
 * Extracts a 'token' query parameter if the input is an HTTP/lithoq link,
 * otherwise returns the trimmed raw token string.
 */
fun extractTokenFromUrlOrRaw(rawInput: String): String {
    val trimmed = rawInput.trim()
    if (trimmed.isBlank()) return ""
    val queryMatch = Regex("[?&]token=([^&#\\s]+)", RegexOption.IGNORE_CASE).find(trimmed)
    if (queryMatch != null) {
        return try {
            java.net.URLDecoder.decode(queryMatch.groupValues[1], "UTF-8").trim()
        } catch (_: Exception) {
            queryMatch.groupValues[1].trim()
        }
    }
    return trimmed
}

/**
 * Extracts a clean user-facing error message from an unsuccessful Retrofit response.
 */
fun extractHttpErrorMessage(response: Response<*>, fallback: String): String {
    val rawBody = try {
        response.errorBody()?.string()?.trim()
    } catch (_: Exception) {
        null
    }
    if (!rawBody.isNullOrBlank()) {
        val parsedMessage = try {
            Json.parseToJsonElement(rawBody).jsonObject["message"]?.jsonPrimitive?.contentOrNull
        } catch (_: Exception) {
            null
        }
        if (!parsedMessage.isNullOrBlank()) {
            return parsedMessage
        }
        return rawBody
    }
    return "$fallback (${response.code()})"
}
