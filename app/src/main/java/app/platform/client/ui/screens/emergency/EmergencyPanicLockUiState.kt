package app.platform.client.ui.screens.emergency

/**
 * Bottom to Up Dialog Type hierarchy for the Emergency Panic Lock screen.
 * All alerts, error states, and confirmation flows slide up from the bottom.
 */
sealed class BottomDialogType {
    data class Error(val title: String, val message: String) : BottomDialogType()
    data class Warning(val title: String, val message: String) : BottomDialogType()
    data class Success(val title: String, val message: String) : BottomDialogType()
}

/**
 * UI State for the Unauthenticated Emergency Panic Lock screen.
 *
 * Designed for 100% unauthenticated emergency defense directly from the Welcome Screen:
 * - Sovereign Account ID (14-char Crockford Base32 format)
 * - Registered Username (@username)
 * - 8-digit Sovereign PIN
 * - Nuclear Hardware Zeroization toggle (wipeAllDevices)
 */
data class EmergencyPanicLockUiState(
    val accountId: String = "",
    val username: String = "",
    val pin: String = "",
    val isPinVisible: Boolean = false,
    val wipeAllDevices: Boolean = false,
    val securityLinkInput: String = "",
    val isLoading: Boolean = false,
    val activeBottomDialog: BottomDialogType? = null,
    val isLockdownSuccess: Boolean = false
)
