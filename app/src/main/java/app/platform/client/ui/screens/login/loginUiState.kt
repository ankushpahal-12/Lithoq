package app.platform.client.ui.screens.login

import android.app.PendingIntent
import app.platform.client.core.network.api.ChatBackupStatusResponse

/**
 * Current visual step in the Single-Screen Progressive Login Flow.
 */
enum class LoginStep {
    IDENTIFIER_INPUT,
    PIN_INPUT,
    OTP_INPUT,
    CHAT_BACKUP_DECRYPT,
    SUCCESS
}

/**
 * Bottom-to-up sheet modal state types.
 * Strictly replaces all inline error banners.
 */
enum class LoginBottomSheetType {
    NONE,
    REQUIRED_FIELD_EMPTY,
    INVALID_FORMAT,
    ACCOUNT_NOT_FOUND,
    WRONG_PIN,
    PIN_LOCKOUT,
    WRONG_OTP,
    EXPIRED_OTP,
    PROCESSING,
    UI_TEST_CREDENTIALS
}

/**
 * Detected type of the user identifier.
 */
enum class IdentifierType {
    UNKNOWN,
    INDIAN_MOBILE,
    INTERNATIONAL_MOBILE,
    ACCOUNT_ID,
    EMAIL
}

/**
 * UI State for the single-screen progressive login flow.
 */
data class LoginUiState(
    val currentStep: LoginStep = LoginStep.IDENTIFIER_INPUT,
    val identifier: String = "",
    val detectedType: IdentifierType = IdentifierType.UNKNOWN,
    val isPinVisible: Boolean = false,
    val pin: String = "",
    val otpCode: String = "",
    val maskedContact: String = "",
    val challengeId: String = "",
    val loginToken: String = "",
    val magicLinkInput: String = "",
    val pendingAccountStatus: String? = null,
    val pinAttemptsRemaining: Int = 5,
    val otpCountdownSeconds: Int = 300,
    val isResendEnabled: Boolean = false,
    val pendingChatBackupStatus: ChatBackupStatusResponse? = null,
    val chatBackupPin: String = "",
    val isChatBackupPinVisible: Boolean = false,
    val pendingDriveConsentIntent: PendingIntent? = null,
    val pendingLocalRestorePicker: Boolean = false,
    val showSwitchDriveAccountButton: Boolean = false,
    val showWebDavRestoreInputs: Boolean = false,
    val webDavUrlInput: String = "",
    val webDavUsernameInput: String = "",
    val webDavPasswordInput: String = "",
    
    // Bottom-sheet dialog state (Strictly NO inline banners)
    val activeBottomSheet: LoginBottomSheetType = LoginBottomSheetType.NONE,
    val bottomSheetTitle: String = "",
    val bottomSheetDescription: String = "",
    val processingStep: Int = 1
)
