package app.platform.client.ui.screens.emergency

/**
 * Bottom modal dialog states for the unauthenticated Emergency Lockout screen.
 */
sealed class BottomDialogType {
    data class Error(val title: String, val message: String) : BottomDialogType()
    data class Warning(val title: String, val message: String) : BottomDialogType()
    data class Success(val title: String, val message: String) : BottomDialogType()
}

/**
 * UI State for the Unauthenticated Emergency Lockout flow.
 * Uses registered Phone Number (or 14-char Account ID) + 8-digit Vault PIN.
 */
data class EmergencyPanicLockUiState(
    val identifier: String = "",
    val isAccountIdMode: Boolean = false,
    val pin: String = "",
    val isPinVisible: Boolean = false,
    val wipeAllDevices: Boolean = false,
    val isLoading: Boolean = false,
    val activeBottomDialog: BottomDialogType? = null,
    val isLockdownSuccess: Boolean = false
)
