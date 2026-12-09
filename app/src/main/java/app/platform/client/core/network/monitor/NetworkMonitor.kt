package app.platform.client.core.network.monitor

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow


class NetworkMonitor(private val context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _status = MutableStateFlow(resolveCurrentStatus())
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _status.value = resolveNetworkStatus(network)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            _status.value = resolveNetworkStatus(network, capabilities)
        }

        override fun onLost(network: Network) {
            val active = connectivityManager.activeNetwork
            _status.value = if (active != null && active != network) {
                resolveNetworkStatus(active)
            } else {
                NetworkStatus.Lost
            }
        }

        override fun onUnavailable() {
            _status.value = NetworkStatus.Unavailable
        }
    }

    init {
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
        } catch (_: Throwable) {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching { connectivityManager.registerNetworkCallback(request, callback) }
        }
        _status.value = resolveCurrentStatus()
    }

    fun recheckNow(): NetworkStatus {
        val current = resolveCurrentStatus()
        _status.value = current
        return current
    }

    private fun resolveNetworkStatus(
        network: Network,
        capabilities: NetworkCapabilities? = null
    ): NetworkStatus {
        val caps = capabilities ?: connectivityManager.getNetworkCapabilities(network)
            ?: return NetworkStatus.Disconnected
        val isCaptive = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        if (isCaptive) return NetworkStatus.CaptivePortal
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        return NetworkStatus.Connected(
            isMetered = isMetered,
            hasInternet = hasInternet,
            isVpn = isVpn
        )
    }

    private fun resolveCurrentStatus(): NetworkStatus {
        val activeNetwork = connectivityManager.activeNetwork ?: return NetworkStatus.Unavailable
        return resolveNetworkStatus(activeNetwork)
    }

    fun isCurrentlyOnline(): Boolean {
        val active = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}