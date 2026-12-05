package app.platform.client.core.network.monitor

sealed interface NetworkStatus {
    data class Connected(
        val isMetered: Boolean,
        val hasInternet: Boolean,
        val isVpn: Boolean
    ) : NetworkStatus
    object Disconnected : NetworkStatus
    object Lost : NetworkStatus
    object CaptivePortal : NetworkStatus
    object Unavailable : NetworkStatus
}

val NetworkStatus.isOffline: Boolean
    get() = this is NetworkStatus.Disconnected ||
        this is NetworkStatus.Lost ||
        this is NetworkStatus.Unavailable ||
        this is NetworkStatus.CaptivePortal
