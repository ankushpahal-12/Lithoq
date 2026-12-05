package app.platform.client.core.security.privacy

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Debug
import android.provider.Settings
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.security.tamper.KernelProcInspector
import java.net.NetworkInterface

/**
 * Silicon Hardware Port & Runtime Environment Guard.
 *
 * Audits runtime execution integrity:
 * 1. Developer Options & ADB Debugging detection
 * 2. Active JDWP debugger & native ptrace (TracerPid) inspection
 * 3. USB Data cable connection (Juice-Jacking defense)
 * 4. USB Tethering & RNDIS ethernet bridge detection
 */
object DeviceEnvironmentGuard {

    @Volatile
    var isDebugBypassEnabled: Boolean = false
        get() = field && NetworkEnvironmentConfig.isDebugBuild
        set(value) {
            field = value && NetworkEnvironmentConfig.isDebugBuild
        }

    fun lockForReleaseBuild() {
        isDebugBypassEnabled = false
    }

    data class SecurityReport(
        val isDeveloperOptionsEnabled: Boolean,
        val isAdbEnabled: Boolean,
        val isDebuggerAttached: Boolean,
        val isUsbDataConnected: Boolean,
        val isUsbTetheringActive: Boolean
    ) {
        /**
         * Returns true if any high-risk debugging or tethering vector is compromised.
         */
        val isCompromised: Boolean
            get() = isDeveloperOptionsEnabled || isAdbEnabled || isDebuggerAttached || isUsbTetheringActive
    }

    /**
     * Executes a full hardware and environment audit.
     */
    fun evaluateEnvironment(context: Context): SecurityReport {
        return SecurityReport(
            isDeveloperOptionsEnabled = isDeveloperOptionsEnabled(context),
            isAdbEnabled = isAdbEnabled(context),
            isDebuggerAttached = isDebuggerOrTracerAttached(),
            isUsbDataConnected = isUsbDataConnected(context),
            isUsbTetheringActive = isUsbTetheringActive(context)
        )
    }

    /**
     * Checks if Android Developer Settings are currently unlocked.
     */
    fun isDeveloperOptionsEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0
            ) != 0
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Checks if USB Debugging (ADB) is actively toggled on.
     */
    fun isAdbEnabled(context: Context): Boolean {
        return try {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.ADB_ENABLED,
                0
            ) != 0
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Detects if a Java debugger (JDWP), native ptrace tracer across any thread,
     * suspicious debugger parent process, or ART native method hook is active.
     */
    fun isDebuggerOrTracerAttached(): Boolean {
        if (isDebugBypassEnabled) return false
        val javaDebug = try {
            Debug.isDebuggerConnected() || Debug.waitingForDebugger()
        } catch (_: Throwable) {
            false
        }
        if (javaDebug) {
            return true
        }
        if (KernelProcInspector.readMaxTracerPidAcrossAllTasks() > 0) {
            return true
        }
        if (KernelProcInspector.checkSuspiciousParentProcess() != null) {
            return true
        }
        return KernelProcInspector.detectArtNativeMethodHooks(
            DeviceEnvironmentGuard::class.java
        ).isNotEmpty()
    }

    /**
     * Detects whether an active USB cable with data lines is plugged into a host PC.
     */
    fun isUsbDataConnected(context: Context): Boolean {
        return try {
            val intent = context.registerReceiver(
                null,
                IntentFilter("android.hardware.usb.action.USB_STATE")
            ) ?: return false

            val isConnected = intent.getBooleanExtra("connected", false)
            val isConfigured = intent.getBooleanExtra("configured", false)
            val isAdb = intent.getBooleanExtra("adb", false)

            isConnected && (isConfigured || isAdb)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Detects if USB Tethering (RNDIS/USB Ethernet bridge) is active.
     */
    fun isUsbTetheringActive(context: Context): Boolean {
        // 1. Check ConnectivityManager NetworkCapabilities for TRANSPORT_USB
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val activeNetwork = cm.activeNetwork
                val caps = cm.getNetworkCapabilities(activeNetwork)
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)) {
                    return true
                }
            }
        } catch (ignored: Exception) {}

        // 2. Fallback: Scan network interfaces AND kernel /proc/net/{route,dev} for rndis/usb adapters
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (intf in interfaces) {
                    if (intf.isUp && !intf.isLoopback) {
                        val name = intf.name.lowercase()
                        if (name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm")) {
                            return true
                        }
                    }
                }
            }
        } catch (ignored: Exception) {}

        val kernelNet = KernelProcInspector.inspectKernelNetworkSignals()
        return kernelNet.usbInterfaces.isNotEmpty()
    }
}