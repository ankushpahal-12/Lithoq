package app.platform.client.core.security.privacy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.WeakHashMap

/**
 * Snapshot of Android's `android.hardware.usb.action.USB_STATE` hardware/function state.
 * Pure charging cables/PD bricks report `connected` with all data function flags `false`,
 * whereas host computers or forensic USB bridges report `configured` or active function flags.
 */
data class UsbBridgeSnapshot(
    val isConnected: Boolean = false,
    val isConfigured: Boolean = false,
    val isAdbFunctionActive: Boolean = false,
    val isMtpActive: Boolean = false,
    val isPtpActive: Boolean = false,
    val isRndisOrNcmActive: Boolean = false,
    val isAccessoryActive: Boolean = false
) {
    val hasHostDataFunctions: Boolean
        get() = isConfigured ||
            isAdbFunctionActive ||
            isMtpActive ||
            isPtpActive ||
            isRndisOrNcmActive ||
            isAccessoryActive

    val isActiveDataBridge: Boolean
        get() = isConnected && hasHostDataFunctions

    val activeModeLabel: String
        get() = when {
            isAdbFunctionActive -> "USB ADB Bridge"
            isRndisOrNcmActive -> "USB Network Bridge"
            isMtpActive -> "USB MTP File Transfer"
            isPtpActive -> "USB PTP Bridge"
            isAccessoryActive -> "USB Accessory Link"
            isConfigured -> "USB Host Data Link"
            else -> "USB Power Only"
        }
}

enum class UsbTransitionAction {
    NONE,
    ALERT_ONLY,
    AUTO_LOCK_AND_ALERT
}

/**
 * Pure JVM policy deciding when a live USB state change should auto-lock App Lock or alert
 * the user without triggering on pure power-only wall chargers or causing infinite unlock loops.
 */
object UsbBridgePolicy {

    fun shouldLockOrAlertOnTransition(
        previousActive: Boolean,
        currentActive: Boolean,
        appLockEnabled: Boolean,
        isUnlockedMainSession: Boolean,
        isDebugBypassActive: Boolean
    ): UsbTransitionAction {
        // Trigger strictly on a fresh rising edge (disconnected/charge-only -> host data bridge)
        if (previousActive || !currentActive) {
            return UsbTransitionAction.NONE
        }
        if (isDebugBypassActive || !isUnlockedMainSession) {
            return UsbTransitionAction.NONE
        }
        return if (appLockEnabled) {
            UsbTransitionAction.AUTO_LOCK_AND_ALERT
        } else {
            UsbTransitionAction.ALERT_ONLY
        }
    }
}

/**
 * Real-time `android.hardware.usb.action.USB_STATE` hardware port monitor.
 */
object UsbSecurityMonitor {

    const val ACTION_USB_STATE = "android.hardware.usb.action.USB_STATE"

    private val lock = Any()
    private val activeHosts = Collections.newSetFromMap(WeakHashMap<Any, Boolean>())
    private var receiver: BroadcastReceiver? = null
    private var registeredAppContext: Context? = null

    private val _snapshot = MutableStateFlow(UsbBridgeSnapshot())
    val snapshot: StateFlow<UsbBridgeSnapshot> = _snapshot.asStateFlow()

    private val _usbLockWarningBanner = MutableStateFlow<String?>(null)
    val usbLockWarningBanner: StateFlow<String?> = _usbLockWarningBanner.asStateFlow()

    fun parseUsbIntent(intent: Intent?): UsbBridgeSnapshot {
        if (intent == null) return UsbBridgeSnapshot()
        return UsbBridgeSnapshot(
            isConnected = intent.getBooleanExtra("connected", false),
            isConfigured = intent.getBooleanExtra("configured", false),
            isAdbFunctionActive = intent.getBooleanExtra("adb", false),
            isMtpActive = intent.getBooleanExtra("mtp", false),
            isPtpActive = intent.getBooleanExtra("ptp", false),
            isRndisOrNcmActive = intent.getBooleanExtra("rndis", false) ||
                intent.getBooleanExtra("ncm", false),
            isAccessoryActive = intent.getBooleanExtra("accessory", false)
        )
    }

    fun queryCurrentSnapshot(context: Context): UsbBridgeSnapshot {
        return try {
            val sticky = context.applicationContext.registerReceiver(
                null,
                IntentFilter(ACTION_USB_STATE)
            )
            parseUsbIntent(sticky)
        } catch (_: Throwable) {
            UsbBridgeSnapshot()
        }
    }

    fun refreshNow(context: Context): UsbBridgeSnapshot {
        val current = queryCurrentSnapshot(context)
        _snapshot.value = current
        if (!current.isActiveDataBridge) {
            _usbLockWarningBanner.value = null
        }
        return current
    }

    fun startMonitoring(context: Context, hostToken: Any = context) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            activeHosts.add(hostToken)
            if (receiver != null) {
                refreshNow(appCtx)
                return
            }
            val usbReceiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action != ACTION_USB_STATE) return
                    // Re-verify against OS sticky protected slot so non-system intents cannot spoof state
                    refreshNow(ctx?.applicationContext ?: appCtx)
                }
            }
            runCatching {
                ContextCompat.registerReceiver(
                    appCtx,
                    usbReceiver,
                    IntentFilter(ACTION_USB_STATE),
                    ContextCompat.RECEIVER_EXPORTED
                )
                receiver = usbReceiver
                registeredAppContext = appCtx
            }
            refreshNow(appCtx)
        }
    }

    fun stopMonitoring(context: Context, hostToken: Any = context) {
        synchronized(lock) {
            activeHosts.remove(hostToken)
            if (activeHosts.isNotEmpty()) return
            val currentReceiver = receiver ?: return
            val targetCtx = registeredAppContext ?: context.applicationContext
            runCatching { targetCtx.unregisterReceiver(currentReceiver) }
            receiver = null
            registeredAppContext = null
        }
    }

    fun markUsbAutoLockTriggered(modeLabel: String) {
        val clean = modeLabel.trim().ifBlank { "USB Host Data Link" }
        _usbLockWarningBanner.value = "$clean connected · App re-locked for hardware safety"
    }

    fun dismissUsbLockBanner() {
        _usbLockWarningBanner.value = null
    }
}
