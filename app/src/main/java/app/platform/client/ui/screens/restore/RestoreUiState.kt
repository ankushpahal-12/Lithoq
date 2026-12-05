package app.platform.client.ui.screens.restore

/**
 * Step progression for sovereign account restoration.
 */
enum class RestoreStep {
    ACCOUNT_ID,
    VERIFY_CONTACT,
    WORDS_24,
    PIN_CODE,
    FALLBACK_OTP,
    RESTORING
}

/**
 * Identifies whether user is restoring via 24 words or fallback cloud vault.
 */
enum class RecoveryPath {
    SOVEREIGN_WORDS,
    CLOUD_VAULT_FALLBACK
}

/**
 * UI State for the Account Restore flow with bottom-up modal states and validation.
 */
data class RestoreUiState(
    val currentStep: RestoreStep = RestoreStep.ACCOUNT_ID,
    val recoveryPath: RecoveryPath = RecoveryPath.SOVEREIGN_WORDS,
    val accountId: String = "",
    val contactNumber: String = "",
    val words: List<String> = List(24) { "" },
    val pinCode: String = "",
    val otpCode: String = "",
    val recoveryChallengeId: String = "",
    val recoveryMaskedTarget: String = "",
    val recoveryDeliveryChannel: String = "",
    val expectedPinLength: Int = 8,
    val hasBackupVault: Boolean = false,
    val isLoading: Boolean = false,
    val loadingTitle: String? = null,
    val loadingSubtitle: String? = null,
    val isAccountIdVerified: Boolean = false,
    val isAccountIdNotFound: Boolean = false,
    // Field-level error messages
    val accountIdError: String? = null,
    val contactError: String? = null,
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

    val isPinComplete: Boolean
        get() = pinCode.length == expectedPinLength

    val isOtpComplete: Boolean
        get() = otpCode.length == 6

    val isAccountIdFilled: Boolean
        get() = accountId.trim().isNotBlank()

    val isContactFilled: Boolean
        get() = contactNumber.trim().isNotBlank()

    val activeError: String?
        get() = accountIdError ?: contactError ?: wordsError ?: otpError ?: pinError ?: errorMessage
}
