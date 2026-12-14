package app.platform.client.core.network.security

import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

enum class DeepLinkAction {
    MAGIC_VERIFY,
    MAGIC_LOGIN,
    EMERGENCY_REVOKE,
    PANIC_LOCK
}

data class ValidatedDeepLink(
    val action: DeepLinkAction,
    val token: String
)

/**
 * Runtime fail-closed validator for incoming Android deep links.
 *
 * Ensures Release builds reject cleartext http:// URLs, arbitrary untrusted domains,
 * wildcard/spoofed hosts, loopback hosts, and unapproved URL paths even if an intent
 * is crafted locally.
 */
object DeepLinkSecurityValidator {

    private val ALLOWED_DEBUG_HTTP_HOSTS = setOf("10.0.2.2", "localhost", "127.0.0.1")

    private val PATH_TO_ACTION = mapOf(
        "/api/v1/accounts/magic-verify" to DeepLinkAction.MAGIC_VERIFY,
        "/api/v1/auth/magic-login" to DeepLinkAction.MAGIC_LOGIN,
        "/api/v1/auth/emergency-revoke" to DeepLinkAction.EMERGENCY_REVOKE,
        "/api/v1/auth/panic-lock" to DeepLinkAction.PANIC_LOCK
    )

    private val CUSTOM_HOST_TO_ACTION = mapOf(
        "magic-verify" to DeepLinkAction.MAGIC_VERIFY,
        "magic-login" to DeepLinkAction.MAGIC_LOGIN,
        "emergency-revoke" to DeepLinkAction.EMERGENCY_REVOKE,
        "panic-lock" to DeepLinkAction.PANIC_LOCK
    )

    fun parseAndValidate(
        rawUri: String?,
        allowedProductionHost: String = SovereignCertificatePinner.DEFAULT_PRODUCTION_DOMAIN,
        isDebugBuild: Boolean = false
    ): ValidatedDeepLink? {
        if (rawUri.isNullOrBlank()) return null

        val parsed = try {
            URI(rawUri.trim())
        } catch (_: Exception) {
            return null
        }

        val scheme = parsed.scheme?.lowercase()?.trim().orEmpty()
        val host = parsed.host?.lowercase()?.trim().orEmpty()
        if (scheme.isEmpty() || host.isEmpty() || host.contains("*")) {
            return null
        }

        val token = extractQueryParam(parsed.rawQuery, "token")?.trim().orEmpty()
        if (token.isEmpty() || token.length > 2048 || token.any { it.isISOControl() || it.isWhitespace() }) {
            return null
        }

        val action: DeepLinkAction? = when (scheme) {
            "lithoq" -> {
                if (!isDebugBuild) {
                    null
                } else {
                    val path = normalizePath(parsed.path)
                    if (path.isNotEmpty() && path != "/") null else CUSTOM_HOST_TO_ACTION[host]
                }
            }
            "https" -> {
                val expectedHost = normalizeHost(allowedProductionHost)
                val normalizedPath = normalizePath(parsed.path)
                val hostValid = if (isDebugBuild) {
                    host == expectedHost || host in ALLOWED_DEBUG_HTTP_HOSTS
                } else {
                    expectedHost.isNotEmpty() &&
                        !BuildFailClosedGuard.isLoopbackOrLocalHost(host) &&
                        host == expectedHost
                }
                if (hostValid) PATH_TO_ACTION[normalizedPath] else null
            }
            "http" -> {
                if (!isDebugBuild) {
                    null
                } else if (host in ALLOWED_DEBUG_HTTP_HOSTS) {
                    PATH_TO_ACTION[normalizePath(parsed.path)]
                } else {
                    null
                }
            }
            else -> null
        }

        return action?.let { ValidatedDeepLink(action = it, token = token) }
    }

    private fun normalizeHost(rawHost: String): String {
        val cleaned = rawHost.trim().lowercase()
        return if (cleaned.contains("://")) {
            try {
                URI(cleaned).host?.lowercase()?.trim().orEmpty()
            } catch (_: Exception) {
                ""
            }
        } else {
            cleaned.substringBefore(':')
        }
    }

    private fun normalizePath(rawPath: String?): String {
        val path = rawPath?.trim().orEmpty()
        if (path.isEmpty() || path == "/") return path
        return path.trimEnd('/')
    }

    private fun extractQueryParam(rawQuery: String?, targetKey: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split("&")) {
            val eqIdx = pair.indexOf('=')
            val key = URLDecoder.decode(
                if (eqIdx >= 0) pair.substring(0, eqIdx) else pair,
                StandardCharsets.UTF_8.name()
            )
            if (key == targetKey && eqIdx >= 0) {
                return URLDecoder.decode(pair.substring(eqIdx + 1), StandardCharsets.UTF_8.name())
            }
        }
        return null
    }
}
