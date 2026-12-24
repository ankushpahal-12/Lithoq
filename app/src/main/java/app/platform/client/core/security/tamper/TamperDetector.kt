package app.platform.client.core.security.tamper

import android.os.Build
import android.os.Debug
import android.os.Looper
import app.platform.client.core.crypto.vault.HardwareSplitShareCustodyManager
import app.platform.client.core.database.engine.LithoqDatabase
import app.platform.client.core.database.security.UnifiedDatabaseKeyManager
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.interceptor.SovereignCertificatePinner
import app.platform.client.core.network.monitor.NetworkRiskAssessor
import app.platform.client.core.network.security.BuildFailClosedGuard
import app.platform.client.core.network.transport.SignedManifestVerifier
import app.platform.client.core.security.database.EncryptedDatabaseManager
import app.platform.client.core.security.privacy.DeviceEnvironmentGuard
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets

/**
 * Silicon Anti-Tamper, Anti-Debugging, and Anti-Hooking Watchdog.
 *
 * Hardened beyond hookable Java SDK checks by pairing POSIX syscall `/proc` inspection
 * ([KernelProcInspector]), multi-thread `TracerPid` & debugger parent-process checks,
 * ART `Method` native-trampoline detection, kernel `/proc/net/tcp` listener scans, and
 * active D-Bus Frida probes.
 */
object TamperDetector {

    @Volatile
    var isDebugBypassEnabled: Boolean = false
        get() = field && NetworkEnvironmentConfig.isDebugBuild
        set(value) {
            field = value && NetworkEnvironmentConfig.isDebugBuild
        }

    fun lockForReleaseBuild() {
        isDebugBypassEnabled = false
    }

    private val ROOT_PATHS = arrayOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/system/sd/xbin/su",
        "/system/bin/failsafe/su",
        "/data/local/xbin/su",
        "/data/local/bin/su",
        "/data/local/su",
        "/data/adb/magisk",
        "/data/adb/ksu",
        "/data/adb/apatch",
        "/system/app/Superuser.apk"
    )

    private val PROTECTED_SECURITY_CLASSES: Array<Class<*>> = arrayOf(
        TamperDetector::class.java,
        KernelProcInspector::class.java,
        InstallSourceProvenanceGuard::class.java,
        DeviceEnvironmentGuard::class.java,
        SignedManifestVerifier::class.java,
        SovereignCertificatePinner::class.java,
        BuildFailClosedGuard::class.java,
        UnifiedDatabaseKeyManager::class.java,
        LithoqDatabase::class.java,
        LithoqDatabase.Companion::class.java,
        EncryptedDatabaseManager::class.java,
        HardwareSplitShareCustodyManager::class.java,
        NetworkRiskAssessor::class.java
    )

    data class IntegrityStatus(
        val isClean: Boolean,
        val isDebuggerAttached: Boolean,
        val isTracerPidActive: Boolean,
        val isFridaDetected: Boolean,
        val isRootDetected: Boolean,
        val violationDetails: List<String>,
        val isArtHookDetected: Boolean = false,
        val isMemoryTampered: Boolean = false
    )

    /**
     * Executes all environmental integrity checks across Java, ART VM, and kernel `/proc` layers.
     */
    fun evaluateIntegrity(): IntegrityStatus {
        val violations = mutableListOf<String>()
        val kernel = KernelProcInspector.inspectTamperSignals(PROTECTED_SECURITY_CLASSES)

        val debuggerAttached = checkDebuggerAttached() || kernel.suspiciousParentProcess != null
        if (debuggerAttached) {
            val detail = kernel.suspiciousParentProcess?.let { "Debugger attached / parent=$it" }
                ?: "Debugger actively attached (android.os.Debug)"
            violations.add(detail)
        }

        val tracerPidActive = kernel.maxTracerPid > 0
        if (tracerPidActive) {
            violations.add("Non-zero TracerPid (${kernel.maxTracerPid}) detected across process tasks")
        }

        val artHookDetected = kernel.artHookedMethods.isNotEmpty() || kernel.hookStackOrLoaderHits.isNotEmpty()
        if (artHookDetected) {
            violations.add(
                "ART/Java runtime hook detected: " +
                    (kernel.artHookedMethods + kernel.hookStackOrLoaderHits).joinToString(",")
            )
        }

        val memoryTampered = kernel.isMemoryTampered
        if (memoryTampered) {
            val detail = kernel.anonymousRwxHits.takeIf { it.isNotEmpty() }
                ?.joinToString(",")
                ?.let { " ($it)" }
                .orEmpty()
            violations.add("Suspicious anonymous/tmp executable memory mapping detected$detail")
        }

        val fridaDetected = kernel.isHookOrFridaDetected || checkFridaDbusPorts()
        if (fridaDetected) {
            val signals = buildList {
                if (kernel.hookMappingHits.isNotEmpty()) add("maps=${kernel.hookMappingHits.joinToString(",")}")
                if (kernel.suspiciousThreadNames.isNotEmpty()) add("threads=${kernel.suspiciousThreadNames.joinToString(",")}")
                if (kernel.suspiciousFdTargets.isNotEmpty()) add("fds=${kernel.suspiciousFdTargets.joinToString(",")}")
                if (kernel.suspiciousDebugTcpPorts.isNotEmpty()) add("tcp=${kernel.suspiciousDebugTcpPorts.joinToString(",")}")
            }.joinToString(" ").ifBlank { "dbus/port" }
            violations.add("Frida/hooking runtime or debug listener detected ($signals)")
        }

        val rootDetected = kernel.isRootMountDetected || checkRootBinariesPosix() || checkTestKeys()
        if (rootDetected) {
            val detail = if (kernel.suspiciousMounts.isNotEmpty()) {
                "Root/overlay mount artifacts detected (${kernel.suspiciousMounts.joinToString(",")})"
            } else {
                "Root privilege escalation artifacts or test-keys build detected"
            }
            violations.add(detail)
        }

        val isClean = violations.isEmpty()
        return IntegrityStatus(
            isClean = isClean,
            isDebuggerAttached = debuggerAttached,
            isTracerPidActive = tracerPidActive,
            isFridaDetected = fridaDetected,
            isRootDetected = rootDetected,
            violationDetails = violations,
            isArtHookDetected = artHookDetected,
            isMemoryTampered = memoryTampered
        )
    }

    /**
     * Asserts that the runtime environment is pristine.
     * Throws a SecurityException if any compromise is detected.
     */
    fun assertPristineEnvironment() {
        if (isDebugBypassEnabled) return
        val status = evaluateIntegrity()
        if (!status.isClean) {
            throw SecurityException(
                "Integrity violation detected. Refusing to mount encrypted storage: ${status.violationDetails.joinToString("; ")}"
            )
        }
    }

    /**
     * Enforces runtime tamper checks before opening SQLCipher or unsealing database keys.
     * Release builds ALWAYS enforce fail-closed checks (even if manifest flags were repackaged
     * with FLAG_DEBUGGABLE). Debug builds still enforce when [isDebuggableApp] is false.
     */
    fun assertPristineForDatabaseMount(
        isDebuggableApp: Boolean = false,
        context: android.content.Context? = null
    ) {
        if (NetworkEnvironmentConfig.isDebugBuild && isDebuggableApp) {
            return
        }
        assertPristineEnvironment()
        if (context != null) {
            verifyApkSigningCertificate(context)
            InstallSourceProvenanceGuard.assertTrustedBinaryPackaging(context)
        }
    }

    fun hasConfiguredApkSigningCertDigest(context: android.content.Context): Boolean =
        readConfiguredApkSigningCertDigests(context) != null

    fun readConfiguredApkSigningCertDigests(context: android.content.Context): String? {
        val raw = runCatching {
            context.getString(app.platform.client.R.string.lithoq_apk_signing_cert_sha256).trim()
        }.getOrNull().orEmpty()
        if (raw.isBlank()) return null
        val parsed = parseNormalizedSha256Digests(raw)
        if (parsed.isEmpty()) return null
        val allZero = ByteArray(32)
        if (parsed.any { java.security.MessageDigest.isEqual(it, allZero) }) return null
        return raw
    }

    fun verifyApkSigningCertificate(
        context: android.content.Context,
        expectedDigestsCsvOverride: String? = null
    ) {
        val isOverrideSupplied = expectedDigestsCsvOverride != null
        val configuredCsv = if (isOverrideSupplied) {
            expectedDigestsCsvOverride?.trim().orEmpty()
        } else {
            readConfiguredApkSigningCertDigests(context).orEmpty()
        }

        if (configuredCsv.isBlank()) {
            if (!NetworkEnvironmentConfig.isDebugBuild || isOverrideSupplied) {
                throw SecurityException(
                    "Release build is missing pinned APK signing certificate SHA-256 digest (LITHOQ_APK_SIGNING_CERT_SHA256)."
                )
            }
            return
        }

        if (NetworkEnvironmentConfig.isDebugBuild && !isOverrideSupplied) {
            // Debug/preview builds use a developer keystore even when release cert pins exist in gradle.properties.
            return
        }

        val pm = context.packageManager
        val pkgName = context.packageName
        val packageInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                pkgName,
                android.content.pm.PackageManager.PackageInfoFlags.of(
                    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES.toLong()
                )
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkgName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        }
        val signingInfo = packageInfo.signingInfo
            ?: throw SecurityException("APK SigningInfo is unavailable; refusing untrusted binary.")
        if (signingInfo.hasMultipleSigners()) {
            throw SecurityException("APK carries multiple active signers; refusing untrusted binary.")
        }
        val signers = signingInfo.apkContentsSigners
        if (signers.isNullOrEmpty()) {
            throw SecurityException("No APK signing certificate present; refusing untrusted binary.")
        }
        val actualDigest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(signers[0].toByteArray())
        if (!isApkCertDigestMatching(actualDigest, configuredCsv)) {
            val actualHex = actualDigest.joinToString("") { "%02x".format(it) }
            throw SecurityException(
                "APK signing certificate SHA-256 mismatch ($actualHex). Possible repackaged or unsigned binary."
            )
        }
    }

    internal fun isApkCertDigestMatching(
        actualCertSha256Bytes: ByteArray,
        expectedDigestsCsv: String?
    ): Boolean {
        if (actualCertSha256Bytes.size != 32) return false
        val expected = parseNormalizedSha256Digests(expectedDigestsCsv)
        if (expected.isEmpty()) return false
        var matched = false
        for (candidate in expected) {
            if (java.security.MessageDigest.isEqual(actualCertSha256Bytes, candidate)) {
                matched = true
            }
        }
        return matched
    }

    internal fun parseNormalizedSha256Digests(csv: String?): List<ByteArray> {
        if (csv.isNullOrBlank()) return emptyList()
        return csv.split(',', ';', ' ', '\n', '\t')
            .mapNotNull { normalizeSha256DigestToken(it) }
    }

    internal fun normalizeSha256DigestToken(token: String?): ByteArray? {
        val raw = token?.trim().orEmpty()
        if (raw.isBlank()) return null
        val hexCandidate = raw.replace(":", "")
        if (hexCandidate.length == 64 && hexCandidate.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return ByteArray(32) { idx ->
                val hi = Character.digit(hexCandidate[idx * 2], 16)
                val lo = Character.digit(hexCandidate[idx * 2 + 1], 16)
                ((hi shl 4) or lo).toByte()
            }
        }
        val decoded = runCatching {
            val decoder = if (raw.contains('-') || raw.contains('_')) {
                java.util.Base64.getUrlDecoder()
            } else {
                java.util.Base64.getDecoder()
            }
            decoder.decode(raw)
        }.getOrNull() ?: return null
        return decoded.takeIf { it.size == 32 }
    }

    private fun checkDebuggerAttached(): Boolean {
        return try {
            Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Probes common Frida server ports (27042, 27043) using D-Bus AUTH negotiation
     * to detect custom Frida binds alongside kernel `/proc/net/tcp` scanning.
     */
    private fun checkFridaDbusPorts(): Boolean {
        val onMainThread = try {
            Looper.getMainLooper()?.thread === Thread.currentThread()
        } catch (_: Throwable) {
            false
        }
        // Socket probes fail with NetworkOnMainThreadException on Android's UI thread; `/proc/net/tcp`
        // already inspects listening ports 27042/27043/23946 synchronously without socket calls.
        if (onMainThread) {
            return false
        }
        for (port in intArrayOf(27042, 27043)) {
            val detected = try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 45)
                    socket.soTimeout = 60
                    val out = DataOutputStream(socket.getOutputStream())
                    out.write("\u0000AUTH\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                    val input = DataInputStream(socket.getInputStream())
                    val buf = ByteArray(16)
                    val read = input.read(buf)
                    read >= 0 // Even silent TCP accept or REJECTED D-Bus reply indicates listener
                }
            } catch (_: Exception) {
                false
            }
            if (detected) return true
        }
        return false
    }

    private fun checkRootBinariesPosix(): Boolean {
        for (path in ROOT_PATHS) {
            if (KernelProcInspector.pathExistsViaPosixAccess(path)) return true
        }
        return false
    }

    private fun checkTestKeys(): Boolean {
        val buildTags = try {
            Build.TAGS
        } catch (_: Throwable) {
            null
        }
        return buildTags != null && buildTags.contains("test-keys")
    }
}
