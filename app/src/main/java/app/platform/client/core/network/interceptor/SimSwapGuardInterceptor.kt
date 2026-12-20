package app.platform.client.core.network.interceptor

import android.content.Context
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.session.SessionManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Hardware/Carrier SIM-Ejection & SIM-Swap Circuit Breaker Interceptor.
 *
 * 1. Fail-closed outbound gate: when a bound account's SIM has been ejected or swapped,
 *    blocks all regular app/messaging/media traffic while keeping SIM-verify, PIN rebind,
 *    logout, emergency panic-lock, and recovery endpoints reachable.
 * 2. Intercepts HTTP 403 responses carrying error/code = "SIM_SWAP_DETECTED" or "SIM_EJECTED"
 *    and engages the full-screen SIM lock immediately.
 */
class SimSwapGuardInterceptor(
    private val context: Context
) : Interceptor {

    companion object {
        private val ALLOWLISTED_PATHS = setOf(
            "/api/v1/auth/sim-binding",
            "/api/v1/auth/sim-binding/verify",
            "/api/v1/auth/logout",
            "/api/v1/auth/panic-lock",
            "/api/v1/auth/panic-lock/token",
            "/api/v1/auth/emergency-revoke",
            "/api/v1/auth/lockout-account",
            "/api/v1/auth/remote-wipe",
            "/api/v1/auth/sovereign-challenge",
            "/api/v1/auth/sovereign-login",
            "/api/v1/accounts/me/contact",
            "/api/v1/accounts/me/contact/verify-pin"
        )

        private fun isAllowlistedDuringNumberChange(path: String): Boolean {
            return path in ALLOWLISTED_PATHS
                || path.startsWith("/api/v1/accounts/otp/")
                || path.startsWith("/api/v1/accounts/sna/")
        }

        private fun isAllowlistedDuringSimLock(path: String): Boolean {
            if (path in ALLOWLISTED_PATHS) return true
            if (path.startsWith("/api/v1/auth/recovery/")) return true
            if (path == "/api/v1/accounts"
                || path.startsWith("/api/v1/accounts/otp/")
                || path.startsWith("/api/v1/accounts/sna/")
                || path.startsWith("/api/v1/accounts/username/")
                || path == "/api/v1/accounts/attestation-challenge"
                || path == "/api/v1/accounts/attestation/challenge"
                || path == "/api/v1/accounts/magic-verify"
            ) {
                return true
            }
            return false
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = request.url.encodedPath

        if (SimBindingManager.isNumberChangeWindowActive() && !isAllowlistedDuringNumberChange(path)) {
            throw IOException("NUMBER_CHANGE_GATE_LOCKED: All chats and APIs remain locked until mobile number verification finishes.")
        }

        if (!isAllowlistedDuringSimLock(path)) {
            if (SimBindingManager.isSessionHardLocked(context)) {
                throw IOException("SIM_EJECTED_LOCK: Registered SIM is absent or mismatched.")
            }
            if (SimBindingManager.isAwaitingSimReadiness(context)) {
                throw IOException("SIM_BOOT_SETTLING: Waiting for registered SIM verification after reboot before allowing network traffic.")
            }
            val isLocalSoftLock = SessionManager.isAppLockLocked() ||
                UnifiedDatabaseKeyManager.authenticationRequired.value
            val isPreSealedScheduledRelay = SessionManager.isPreSealedDispatchActive() &&
                (path == "/api/v1/onion/forward" || path == "/api/v1/messages/deposit")
            if (isLocalSoftLock && !isPreSealedScheduledRelay) {
                throw IOException("SOFT_LOCK_GATE: Chat reads and writes are blocked until App Lock or StrongBox custody is unlocked.")
            }
        }

        val response = chain.proceed(request)

        if (response.code == 403) {
            val peekedBody = try {
                response.peekBody(2048).string()
            } catch (_: Exception) {
                ""
            }

            if (peekedBody.contains("SIM_SWAP_DETECTED", ignoreCase = false) ||
                peekedBody.contains("SIM_EJECTED", ignoreCase = false)
            ) {
                val parsed = try {
                    Json.parseToJsonElement(peekedBody).jsonObject
                } catch (_: Exception) {
                    null
                }
                val errorCode = parsed?.get("error")?.jsonPrimitive?.contentOrNull
                    ?: parsed?.get("code")?.jsonPrimitive?.contentOrNull
                if (errorCode == null || errorCode == "SIM_SWAP_DETECTED" || errorCode == "SIM_EJECTED") {
                    SimBindingManager.onServerSimSwapDetected(
                        context = context,
                        message = parsed?.get("message")?.jsonPrimitive?.contentOrNull,
                        expectedCarrier = parsed?.get("expectedCarrier")?.jsonPrimitive?.contentOrNull,
                        observedCarrier = parsed?.get("observedCarrier")?.jsonPrimitive?.contentOrNull,
                        boundHashPrefix = parsed?.get("boundHashPrefix")?.jsonPrimitive?.contentOrNull,
                        observedHashPrefix = parsed?.get("observedHashPrefix")?.jsonPrimitive?.contentOrNull,
                        isSimEjected = errorCode == "SIM_EJECTED" || peekedBody.contains("SIM_EJECTED")
                    )
                }
            }
        }

        return response
    }
}
