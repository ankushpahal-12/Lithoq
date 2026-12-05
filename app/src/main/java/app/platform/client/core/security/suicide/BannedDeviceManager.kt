package app.platform.client.core.security.suicide

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Sovereign Reactive Hardware Tombstone & Ban Coordinator.
 *
 * Coordinates real-time device ban states between:
 * 1. HardwareTombstoneInterceptor (catches HTTP 403 HARDWARE_PERMANENTLY_REVOKED)
 * 2. Background Silicon SuicideWiper (immediate local zeroization of keys & databases)
 * 3. Full-screen BanDeviceModal in Compose UI
 */
object BannedDeviceManager {

    private val _isBanned = MutableStateFlow(false)
    val isBanned: StateFlow<Boolean> = _isBanned.asStateFlow()

    private val _banReason = MutableStateFlow<String?>(null)
    val banReason: StateFlow<String?> = _banReason.asStateFlow()

    /**
     * Executes local vault zeroization and transitions UI to full-screen tombstone modal.
     */
    fun markDeviceBanned(context: Context, reason: String = "HARDWARE_PERMANENTLY_REVOKED") {
        // 1. Shred database and KeyStore aliases from flash immediately
        SuicideWiper.wipeStorageWithoutExit(context.applicationContext)

        // 2. Publish state so UI displays full-screen BanDeviceModal
        _banReason.value = reason
        _isBanned.value = true
    }

    /**
     * Development simulation trigger to preview the full-screen UI without backend ban.
     */
    fun triggerSimulation(reason: String = "DEVELOPMENT_SIMULATION_BAN") {
        _banReason.value = reason
        _isBanned.value = true
    }

    /**
     * Resets development simulation.
     */
    fun resetSimulation() {
        _banReason.value = null
        _isBanned.value = false
    }
}
