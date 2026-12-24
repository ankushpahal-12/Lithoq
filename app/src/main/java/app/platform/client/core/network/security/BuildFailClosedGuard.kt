package app.platform.client.core.network.security

import android.content.Context
import app.platform.client.core.crypto.attestation.PlayIntegrityAttestor
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.network.transport.SignedManifestVerifier
import app.platform.client.core.security.privacy.DeviceEnvironmentGuard
import app.platform.client.core.security.tamper.TamperDetector

data class FailClosedBuildReport(
    val isDebugBuild: Boolean,
    val isFailClosedEnforced: Boolean,
    val httpsOnlySatisfied: Boolean,
    val certificatePinningActive: Boolean,
    val antiTamperActive: Boolean,
    val playIntegrityConfigured: Boolean,
    val violations: List<String>,
    val anonymousFileTransportActive: Boolean = true,
    val installerProvenanceTrusted: Boolean = true,
    val nativeLibsPageMapped: Boolean = true
)

/**
 * Verifies Fail-Closed Build & Runtime Invariants.
 *
 * In Release builds (`!NetworkEnvironmentConfig.isDebugBuild`), refuses to run with:
 * - Cleartext `http://` URLs or loopback hosts (`10.0.2.2`, `localhost`)
 * - Missing or placeholder SPKI certificate pins
 * - Enabled debug/tamper bypass flags
 * - Non-pristine debugger/hooking environment
 */
object BuildFailClosedGuard {

    fun lockDebugBypassesInRelease() {
        if (!NetworkEnvironmentConfig.isDebugBuild) {
            TamperDetector.lockForReleaseBuild()
            DeviceEnvironmentGuard.lockForReleaseBuild()
        }
    }

    fun evaluate(
        context: Context,
        identityBaseUrl: String,
        messagingBaseUrl: String,
        fileBaseUrl: String = "",
        callBaseUrl: String = ""
    ): FailClosedBuildReport {
        val isDebug = NetworkEnvironmentConfig.isDebugBuild
        val cfg = CensorshipResilientTransportManager.getConfig(context)
        val violations = mutableListOf<String>()

        val idHttps = identityBaseUrl.startsWith("https://", ignoreCase = true)
        val msgHttps = messagingBaseUrl.startsWith("https://", ignoreCase = true)
        val fileHttps = fileBaseUrl.isBlank() || fileBaseUrl.startsWith("https://", ignoreCase = true)
        val callHttps = callBaseUrl.isBlank() || callBaseUrl.startsWith("https://", ignoreCase = true)
        val httpsOnly = idHttps && msgHttps && fileHttps && callHttps

        val hasRealPins = cfg.spkiPins.isNotEmpty() && !SovereignCertificatePinner.containsPlaceholderPins(cfg.spkiPins)
        val hasManifestPins = SignedManifestVerifier.resolveConfiguredPins(context).isComplete()
        val playIntegrityConfigured = PlayIntegrityAttestor.readConfiguredCloudProjectNumber(context) != null
        val apkSigningCertConfigured = app.platform.client.core.security.tamper.TamperDetector
            .hasConfiguredApkSigningCertDigest(context)
        val tamperClean = try {
            TamperDetector.evaluateIntegrity().isClean
        } catch (_: Throwable) {
            false
        }
        val provenanceReport = runCatching {
            app.platform.client.core.security.tamper.InstallSourceProvenanceGuard.evaluate(context)
        }.getOrNull()
        val nativeLibsPageMapped = provenanceReport?.isNativeLibsPageMapped ?: true
        val installerProvenanceTrusted = provenanceReport?.isTrustedStoreInstall ?: false
        val strictStoreRequired = runCatching {
            app.platform.client.core.security.tamper.InstallSourceProvenanceGuard
                .isStrictStoreProvenanceRequired(context)
        }.getOrDefault(false)

        if (!isDebug) {
            if (!idHttps) violations.add("Identity URL must use https:// in release builds ($identityBaseUrl)")
            if (!msgHttps) violations.add("Messaging URL must use https:// in release builds ($messagingBaseUrl)")
            if (!fileHttps) violations.add("File vault URL must use https:// in release builds ($fileBaseUrl)")
            if (!callHttps) violations.add("Call service URL must use https:// in release builds ($callBaseUrl)")
            if (isLoopbackOrLocal(identityBaseUrl) || isLoopbackOrLocal(messagingBaseUrl) ||
                (fileBaseUrl.isNotBlank() && isLoopbackOrLocal(fileBaseUrl)) ||
                (callBaseUrl.isNotBlank() && isLoopbackOrLocal(callBaseUrl))
            ) {
                violations.add("Localhost / emulator endpoints are prohibited in release builds")
            }
            if (!hasRealPins) {
                violations.add("Non-placeholder SPKI certificate pins (LITHOQ_SPKI_PINS) are mandatory in release builds")
            }
            if (!hasManifestPins) {
                violations.add("Pinned RSA & ML-DSA-44 manifest root pins (LITHOQ_MANIFEST_RSA_SPKI_PINS & LITHOQ_MANIFEST_PQC_SPKI_PINS) are mandatory in release builds")
            }
            if (!playIntegrityConfigured) {
                violations.add("Google Play Integrity project number (LITHOQ_PLAY_CLOUD_PROJECT_NUMBER) is required in release builds")
            }
            if (!apkSigningCertConfigured) {
                violations.add("APK signing certificate SHA-256 digest (LITHOQ_APK_SIGNING_CERT_SHA256) is required in release builds")
            } else {
                val apkCertError = runCatching {
                    app.platform.client.core.security.tamper.TamperDetector.verifyApkSigningCertificate(context)
                }.exceptionOrNull()
                if (apkCertError != null) {
                    violations.add(apkCertError.message ?: "APK signing certificate SHA-256 verification failed")
                }
            }
            if (TamperDetector.isDebugBypassEnabled || DeviceEnvironmentGuard.isDebugBypassEnabled) {
                violations.add("Runtime debug bypasses must be disabled in release builds")
            }
            if (cfg.requireAnonymousFileTransport && !CensorshipResilientTransportManager.isAnonymousFileTransportActive(cfg)) {
                violations.add("Anonymous file transport (Sphinx onion tunnel or Tor/Obfs4 SOCKS5) is required")
            }
            if (!nativeLibsPageMapped) {
                violations.add(
                    provenanceReport?.warningSummary
                        ?: "Native libraries must remain directly page-mapped (extractNativeLibs=\"false\") in release builds"
                )
            }
            if (strictStoreRequired && !installerProvenanceTrusted) {
                violations.add(
                    provenanceReport?.warningSummary
                        ?: "Release build requires installation via verified store provenance"
                )
            }
        }

        return FailClosedBuildReport(
            isDebugBuild = isDebug,
            isFailClosedEnforced = !isDebug,
            httpsOnlySatisfied = httpsOnly,
            certificatePinningActive = hasRealPins,
            antiTamperActive = tamperClean && !TamperDetector.isDebugBypassEnabled,
            playIntegrityConfigured = playIntegrityConfigured,
            violations = violations,
            anonymousFileTransportActive = CensorshipResilientTransportManager.isAnonymousFileTransportActive(cfg),
            installerProvenanceTrusted = installerProvenanceTrusted,
            nativeLibsPageMapped = nativeLibsPageMapped
        )
    }

    fun assertReleaseInvariants(
        context: Context,
        identityBaseUrl: String,
        messagingBaseUrl: String,
        fileBaseUrl: String = "",
        callBaseUrl: String = ""
    ) {
        lockDebugBypassesInRelease()
        if (NetworkEnvironmentConfig.isDebugBuild) {
            return
        }
        val report = evaluate(context, identityBaseUrl, messagingBaseUrl, fileBaseUrl, callBaseUrl)
        if (report.violations.isNotEmpty()) {
            throw SecurityException(
                "FAIL-CLOSED RELEASE BUILD VIOLATION: ${report.violations.joinToString("; ")}"
            )
        }
        TamperDetector.assertPristineEnvironment()
    }

    internal fun isLoopbackOrLocal(url: String): Boolean {
        val raw = url.trim()
        if (raw.isEmpty()) return false
        val parsedHost = try {
            java.net.URI(if (raw.contains("://")) raw else "https://$raw").host
        } catch (_: Exception) {
            null
        }
        if (isLoopbackOrLocalHost(parsedHost)) {
            return true
        }
        val lower = raw.lowercase()
        return lower.contains("://localhost") ||
            lower.contains("://127.") ||
            lower.contains("://10.0.2.2") ||
            lower.contains("://[::1]") ||
            lower.contains("://0.0.0.0")
    }

    internal fun isLoopbackOrLocalHost(host: String?): Boolean {
        val normalized = host?.trim()?.trim('[', ']')?.lowercase().orEmpty()
        if (normalized.isEmpty()) return false
        return normalized == "localhost" ||
            normalized.endsWith(".localhost") ||
            normalized.endsWith(".local") ||
            normalized == "10.0.2.2" ||
            normalized == "0.0.0.0" ||
            normalized == "::1" ||
            normalized == "0:0:0:0:0:0:0:1" ||
            normalized.startsWith("127.")
    }
}
