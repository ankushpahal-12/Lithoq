package app.platform.client.core.network.interceptor

import android.os.Build
import app.platform.client.core.security.sim.SimGuardHeaders
import okhttp3.Interceptor
import okhttp3.Response
import java.util.UUID

/**
 * Mobile Platform Guard & Anti-Replay Header Injection Interceptor.
 *
 * 1. Attaches 'X-Platform: ANDROID' + 'X-Device-Id' (Required by Spring Boot filter).
 * 2. Anti-Replay Defense: Injects unique 128-bit UUID nonce + epoch timestamp.
 * 3. Injects User-Agent, hardware model name, and JSON accept headers.
 * 4. Optional network context (e.g. VPN status) to prevent false-positive server bans.
 * 5. Optional hardware/carrier SIM attestation headers (privacy-preserving SHA-256 digests only).
 */
class PlatformGuardInterceptor(
    private val deviceIdProvider: () -> String,
    private val appVersion: String = "1.0.0",
    private val networkRiskProvider: (() -> String)? = null,
    private val simContextProvider: (() -> SimGuardHeaders?)? = null
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val path = originalRequest.url.encodedPath

        // Anonymous file-vault routes (:8083) must NEVER leak device or SIM hardware fingerprints
        if (path.startsWith("/api/v1/files/")) {
            return chain.proceed(originalRequest)
        }

        val deviceModelName = listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .joinToString(" ")
            .ifBlank { "Android Device" }

        val requestBuilder = originalRequest.newBuilder()
            .header("X-Platform", "ANDROID")
            .header("X-Device-Id", deviceIdProvider())
            .header("X-Device-Name", deviceModelName)
            .header("User-Agent", "Lithoq-Android/$appVersion")
            .header("Accept", "application/json")
            .header("X-Request-Timestamp", System.currentTimeMillis().toString())
            .header("X-Request-Nonce", UUID.randomUUID().toString())

        networkRiskProvider?.invoke()?.let { riskSignal ->
            requestBuilder.header("X-Client-Network-Context", riskSignal)
        }

        simContextProvider?.invoke()?.let { sim ->
            requestBuilder.header("X-Sim-State", sim.simState)
            requestBuilder.header("X-Sim-Present", sim.simPresent.toString())
            requestBuilder.header("X-Sim-Slot-Count", sim.slotCount.toString())
            requestBuilder.header("X-Sim-Esim", sim.isEsim.toString())
            sim.simFingerprintHash?.takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("X-Sim-Fingerprint", it)
            }
            sim.carrierSignatureHash?.takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("X-Sim-Carrier-Sig", it)
            }
            sim.carrierMccMnc?.takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("X-Carrier-MccMnc", it)
            }
            sim.carrierName?.takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("X-Carrier-Name", it)
            }
            sim.countryIso?.takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("X-Sim-Country", it)
            }
            sim.msisdnHash?.takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("X-Sim-Msisdn-Hash", it)
            }
            if (sim.slotFingerprintHashes.isNotEmpty()) {
                requestBuilder.header("X-Sim-Slot-Hashes", sim.slotFingerprintHashes.joinToString(","))
            }
            if (sim.slotMsisdnHashes.isNotEmpty()) {
                requestBuilder.header("X-Sim-Slot-Msisdns", sim.slotMsisdnHashes.joinToString(","))
            }
        }

        return chain.proceed(requestBuilder.build())
    }
}
