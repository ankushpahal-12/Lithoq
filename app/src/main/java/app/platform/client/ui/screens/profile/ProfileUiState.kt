package app.platform.client.ui.screens.profile

import app.platform.client.ui.screens.chat.components.FileTransferUiError

enum class ContactMigrationStep {
    PIN_VERIFY,
    NEW_NUMBER_INPUT,
    OTP_VERIFY
}

/**
 * Immutable UI State for the real Sovereign Profile Tab.
 * Zero hardcoded mock user strings; populated directly from SQLCipher + SessionManager + /api/v1/accounts/me.
 */
data class ProfileUiState(
    val accountId: String = "",
    val username: String = "",
    val displayName: String = "",
    val contactNumber: String = "Not configured",
    val contactType: String? = null,
    val emailId: String = "Not configured",
    val accountStatus: String = "ACTIVE",
    val createdAtDisplay: String? = null,
    val isDemoMode: Boolean = false,
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,

    // Circular Avatar & Phase-2 Privacy State (U2 — no cover banner)
    val avatarLocalPath: String? = null,
    val avatarVisibility: String = "CONTACTS_ONLY",
    val avatarRotateDays: Int = 0,
    val isDuressHidden: Boolean = false,
    val privacyShieldMode: Boolean = false,
    val showAvatarSourceSheet: Boolean = false,
    val showAvatarPreviewSheet: Boolean = false,
    val pendingAvatarCleanBytes: ByteArray? = null,
    val pendingAvatarMimeType: String = "image/jpeg",
    val isUploadingAvatar: Boolean = false,
    val avatarUiError: FileTransferUiError? = null,

    // Edit Display Name modal
    val isEditNameDialogOpen: Boolean = false,
    val tempDisplayName: String = "",

    // Identity QR sheet
    val showQrSheet: Boolean = false,

    // Recovery Email modal
    val showRecoveryEmailDialog: Boolean = false,
    val recoveryEmailOtpSent: Boolean = false,
    val recoveryEmailChallengeId: String? = null,
    val tempEmailInput: String = "",
    val tempOtpInput: String = "",

    // PIN-Gated Mobile Number Change & Auto SIM-Bind flow (POST /api/v1/accounts/me/contact)
    val showContactMigrationSheet: Boolean = false,
    val contactMigrationStep: ContactMigrationStep = ContactMigrationStep.PIN_VERIFY,
    val tempMigrationPinInput: String = "",
    val isMigrationPinVisible: Boolean = false,
    val contactMigrationPermitToken: String? = null,
    val contactMigrationChallengeId: String? = null,
    val contactMigrationMaskedTarget: String = "",
    val tempNewContactInput: String = "",
    val tempContactOtpInput: String = "",
    val contactMigrationError: String? = null,
    val isContactMigrating: Boolean = false,

    // Private No-Number Chatting (@username & QR + 4-digit Chat PIN)
    val phoneDiscoveryEnabled: Boolean = false,
    val chatPinSet: Boolean = false,
    val chatPinRequired: Boolean = true,
    val qrInviteToken: String? = null,
    val qrAutoExpireHours: Int = 0,
    val qrExpiresAt: String? = null,
    val localChatPinPreview: String? = null,
    val showChatPinSheet: Boolean = false,
    val isSavingChatPin: Boolean = false,
    val chatPinError: String? = null,
    val chatPinResetToStep1Signal: Int = 0,
    val isUpdatingDiscovery: Boolean = false,
    val isResettingQr: Boolean = false,

    val feedbackMessage: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProfileUiState) return false
        return accountId == other.accountId &&
            username == other.username &&
            displayName == other.displayName &&
            contactNumber == other.contactNumber &&
            contactType == other.contactType &&
            emailId == other.emailId &&
            accountStatus == other.accountStatus &&
            createdAtDisplay == other.createdAtDisplay &&
            isDemoMode == other.isDemoMode &&
            isLoading == other.isLoading &&
            isSaving == other.isSaving &&
            avatarLocalPath == other.avatarLocalPath &&
            avatarVisibility == other.avatarVisibility &&
            avatarRotateDays == other.avatarRotateDays &&
            isDuressHidden == other.isDuressHidden &&
            privacyShieldMode == other.privacyShieldMode &&
            showAvatarSourceSheet == other.showAvatarSourceSheet &&
            showAvatarPreviewSheet == other.showAvatarPreviewSheet &&
            ((pendingAvatarCleanBytes == null && other.pendingAvatarCleanBytes == null) ||
                (pendingAvatarCleanBytes != null && other.pendingAvatarCleanBytes != null &&
                    pendingAvatarCleanBytes.contentEquals(other.pendingAvatarCleanBytes))) &&
            pendingAvatarMimeType == other.pendingAvatarMimeType &&
            isUploadingAvatar == other.isUploadingAvatar &&
            avatarUiError == other.avatarUiError &&
            isEditNameDialogOpen == other.isEditNameDialogOpen &&
            tempDisplayName == other.tempDisplayName &&
            showQrSheet == other.showQrSheet &&
            showRecoveryEmailDialog == other.showRecoveryEmailDialog &&
            recoveryEmailOtpSent == other.recoveryEmailOtpSent &&
            recoveryEmailChallengeId == other.recoveryEmailChallengeId &&
            tempEmailInput == other.tempEmailInput &&
            tempOtpInput == other.tempOtpInput &&
            showContactMigrationSheet == other.showContactMigrationSheet &&
            contactMigrationStep == other.contactMigrationStep &&
            tempMigrationPinInput == other.tempMigrationPinInput &&
            isMigrationPinVisible == other.isMigrationPinVisible &&
            contactMigrationPermitToken == other.contactMigrationPermitToken &&
            contactMigrationChallengeId == other.contactMigrationChallengeId &&
            contactMigrationMaskedTarget == other.contactMigrationMaskedTarget &&
            tempNewContactInput == other.tempNewContactInput &&
            tempContactOtpInput == other.tempContactOtpInput &&
            contactMigrationError == other.contactMigrationError &&
            isContactMigrating == other.isContactMigrating &&
            phoneDiscoveryEnabled == other.phoneDiscoveryEnabled &&
            chatPinSet == other.chatPinSet &&
            chatPinRequired == other.chatPinRequired &&
            qrInviteToken == other.qrInviteToken &&
            qrAutoExpireHours == other.qrAutoExpireHours &&
            qrExpiresAt == other.qrExpiresAt &&
            localChatPinPreview == other.localChatPinPreview &&
            showChatPinSheet == other.showChatPinSheet &&
            isSavingChatPin == other.isSavingChatPin &&
            chatPinError == other.chatPinError &&
            chatPinResetToStep1Signal == other.chatPinResetToStep1Signal &&
            isUpdatingDiscovery == other.isUpdatingDiscovery &&
            isResettingQr == other.isResettingQr &&
            feedbackMessage == other.feedbackMessage
    }

    override fun hashCode(): Int {
        var result = accountId.hashCode()
        result = 31 * result + (avatarLocalPath?.hashCode() ?: 0)
        result = 31 * result + avatarVisibility.hashCode()
        result = 31 * result + avatarRotateDays
        result = 31 * result + (pendingAvatarCleanBytes?.contentHashCode() ?: 0)
        result = 31 * result + isUploadingAvatar.hashCode()
        result = 31 * result + (avatarUiError?.hashCode() ?: 0)
        result = 31 * result + phoneDiscoveryEnabled.hashCode()
        result = 31 * result + chatPinSet.hashCode()
        result = 31 * result + chatPinRequired.hashCode()
        result = 31 * result + (qrInviteToken?.hashCode() ?: 0)
        result = 31 * result + qrAutoExpireHours
        result = 31 * result + (feedbackMessage?.hashCode() ?: 0)
        return result
    }
}
