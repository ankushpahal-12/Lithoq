package app.platform.client.ui.screens.restore

/**
 * Simplified step progression for account restoration with zero dead ends.
 */
enum class RestoreStep {
    ACCOUNT_LOOKUP,
    WORDS_24,
    FALLBACK_OTP,
    PIN_CODE,
    RESTORING
}

/**
 * Recovery verification path selected by the user.
 */
enum class RecoveryPath {
    SOVEREIGN_WORDS,
    CLOUD_VAULT_FALLBACK
}

/**
 * Reactive UI state for Account Recovery (Phone / Account ID -> 24 Words or Verification Code -> PIN).
 */
data class RestoreUiState(
    val currentStep: RestoreStep = RestoreStep.ACCOUNT_LOOKUP,
    val recoveryPath: RecoveryPath = RecoveryPath.SOVEREIGN_WORDS,
    val isAccountIdMode: Boolean = false,
    val identifier: String = "",
    val words: List<String> = List(24) { "" },
    val pinCode: String = "",
    val isPinVisible: Boolean = false,
    val otpCode: String = "",
    val recoveryChallengeId: String = "",
    val recoveryMaskedTarget: String = "",
    val recoveryDeliveryChannel: String = "",
    val expectedPinLength: Int = 8,
    val hasBackupVault: Boolean = false,

    // OTP Resend & Rate-Limit Countdown State
    val resendCooldownSeconds: Int = 0,
    val resendsRemaining: Int = 5,
    val attemptsRemaining: Int = 7,
    val rateLimitLockSeconds: Int = 0,

    val isLoading: Boolean = false,
    val loadingTitle: String? = null,
    val loadingSubtitle: String? = null,

    // Field-level error messages
    val identifierError: String? = null,
    val wordsError: String? = null,
    val otpError: String? = null,
    val pinError: String? = null,
    val errorMessage: String? = null
) {
    val filledWordCount: Int
        get() = words.count { it.trim().isNotBlank() }

    val missingWordIndices: List<Int>
        get() = words.mapIndexedNotNull { index, word ->
            if (word.trim().isBlank()) index + 1 else null
        }

    val areAll24WordsFilled: Boolean
        get() = words.size == 24 && words.all { it.trim().isNotBlank() }

    val activeError: String?
        get() = identifierError ?: wordsError ?: otpError ?: pinError ?: errorMessage
}
