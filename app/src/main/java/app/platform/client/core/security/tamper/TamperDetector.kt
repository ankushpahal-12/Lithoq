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
            violations.add("Suspicious anonymous/tmp executable memory mapping detected")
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
    fun assertPristineForDatabaseMount(isDebuggableApp: Boolean = false) {
        if (NetworkEnvironmentConfig.isDebugBuild && isDebuggableApp) {
            return
        }
        assertPristineEnvironment()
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
