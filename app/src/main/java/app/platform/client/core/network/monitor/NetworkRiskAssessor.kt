package app.platform.client.core.network.monitor

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.platform.client.core.network.transport.CensorshipResilientTransportManager
import app.platform.client.core.network.transport.TransportMode
import app.platform.client.core.security.tamper.KernelProcInspector
import app.platform.client.core.security.tamper.TamperDetector
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import java.security.KeyStore

enum class RiskLevel {
    LOW,       // Standard direct connection or legitimate privacy VPN
    ELEVATED,  // Proxy, MITM CA, USB tethering, kernel VPN mismatch, or hook telemetry detected
    BLOCKED    // Captive portal splash or offline
}

data class NetworkRiskReport(
    val riskLevel: RiskLevel,
    val isVpnActive: Boolean,
    val isProxyConfigured: Boolean,
    val isCaptivePortal: Boolean,
    val hasUserInstalledCaCert: Boolean = false,
    val isUsbTetheringActive: Boolean = false,
    val hasKernelNetworkMismatch: Boolean = false,
    val isRuntimeTampered: Boolean = false,
    val riskSignals: List<String> = emptyList()
) {
    fun toRiskHeaderValue(): String {
        return buildString {
            append("risk=").append(riskLevel.name)
            append(";vpn=").append(if (isVpnActive) 1 else 0)
            append(";proxy=").append(if (isProxyConfigured) 1 else 0)
            append(";mitm_ca=").append(if (hasUserInstalledCaCert) 1 else 0)
            append(";usb=").append(if (isUsbTetheringActive) 1 else 0)
            append(";hook=").append(if (isRuntimeTampered || hasKernelNetworkMismatch) 1 else 0)
        }
    }
}

/**
 * Assesses runtime network risk by cross-verifying Android Java networking APIs against
 * kernel `/proc/net/{route,dev,tcp}` tables, JVM/ProxySelector routes, AndroidCAStore
 * user-installed MITM CA certificates, and [TamperDetector] native/ART hook telemetry.
 */
class NetworkRiskAssessor(private val context: Context) {

    fun assess(): NetworkRiskReport {
        val cm = try {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        } catch (_: Throwable) {
            null
        }
        val activeNetwork = try {
            cm?.activeNetwork
        } catch (_: Throwable) {
            null
        }
        val caps = try {
            activeNetwork?.let { cm?.getNetworkCapabilities(it) }
        } catch (_: Throwable) {
            null
        }

        val javaVpn = try {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ?: false
        } catch (_: Throwable) {
            false
        }
        val isCaptive = try {
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) ?: false
        } catch (_: Throwable) {
            false
        }
        val javaUsb = try {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_USB) ?: false
        } catch (_: Throwable) {
            false
        }

        val allowedTorPorts = resolveAllowedTorPorts()
        val kernelNet = KernelProcInspector.inspectKernelNetworkSignals(allowedTorPorts)

        val kernelVpn = kernelNet.vpnInterfaces.isNotEmpty()
        val isVpn = javaVpn || kernelVpn
        val isUsbTether = javaUsb || kernelNet.usbInterfaces.isNotEmpty()

        // Cross-check if kernel routing exposes a VPN tunnel while Java ConnectivityManager denies it
        val hasKernelMismatch = kernelVpn && !javaVpn

        val hasJvmOrSystemProxy = hasConfiguredExternalProxy() || hasConnectivityDefaultProxy(cm)
        val hasLocalMitmListener = kernelNet.localMitmProxyPorts.isNotEmpty()
        val isProxy = hasJvmOrSystemProxy || hasLocalMitmListener

        val userCaInstalled = hasUserInstalledCaCertificate()
        val integrity = TamperDetector.evaluateIntegrity()
        val runtimeTampered = !integrity.isClean && !TamperDetector.isDebugBypassEnabled

        val signals = mutableListOf<String>()
        if (isCaptive) signals.add("captive-portal")
        if (isProxy) signals.add("proxy-or-mitm-listener")
        if (userCaInstalled) signals.add("user-ca-cert")
        if (isUsbTether) signals.add("usb-tethering")
        if (hasKernelMismatch) signals.add("kernel-vpn-hook-mismatch")
        if (kernelNet.adbForwardPorts.isNotEmpty()) signals.add("adb-tcp-listener")
        if (runtimeTampered) signals.add("tamper-signal")

        val risk = when {
            isCaptive -> RiskLevel.BLOCKED
            isProxy || userCaInstalled || isUsbTether || hasKernelMismatch || runtimeTampered ||
                kernelNet.adbForwardPorts.isNotEmpty() -> RiskLevel.ELEVATED
            else -> RiskLevel.LOW
        }

        return NetworkRiskReport(
            riskLevel = risk,
            isVpnActive = isVpn,
            isProxyConfigured = isProxy,
            isCaptivePortal = isCaptive,
            hasUserInstalledCaCert = userCaInstalled,
            isUsbTetheringActive = isUsbTether,
            hasKernelNetworkMismatch = hasKernelMismatch,
            isRuntimeTampered = runtimeTampered,
            riskSignals = signals
        )
    }

    private fun resolveAllowedTorPorts(): Set<Int> {
        val cfg = try {
            CensorshipResilientTransportManager.getConfig()
        } catch (_: Throwable) {
            return setOf(9050, 47351)
        }
        return if (cfg.mode == TransportMode.TOR_ORBOT_SOCKS || cfg.mode == TransportMode.OBFS4_BRIDGE) {
            setOf(9050, 47351, cfg.socksProxyPort)
        } else {
            emptySet()
        }
    }

    private fun hasConnectivityDefaultProxy(cm: ConnectivityManager?): Boolean {
        return try {
            val defaultProxy = cm?.defaultProxy
            defaultProxy != null && !defaultProxy.host.isNullOrBlank()
        } catch (_: Throwable) {
            false
        }
    }

    private fun hasConfiguredExternalProxy(): Boolean {
        val propKeys = arrayOf("http.proxyHost", "https.proxyHost", "socksProxyHost")
        for (key in propKeys) {
            if (!System.getProperty(key).isNullOrBlank()) {
                return true
            }
        }
        return try {
            val selected = ProxySelector.getDefault()?.select(URI.create("https://api.lithoq.org"))
            selected?.any { it.type() != Proxy.Type.DIRECT } == true
        } catch (_: Throwable) {
            false
        }
    }

    internal fun hasUserInstalledCaCertificate(): Boolean {
        return try {
            val ks = KeyStore.getInstance("AndroidCAStore")
            ks.load(null, null)
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                if (alias.startsWith("user:", ignoreCase = true)) {
                    return true
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }
}
