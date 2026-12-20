package app.platform.client.core.network.api

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*

/**
 * LITHOQ Sovereign Identity Retrofit REST API Contract.
 *
 * Directly interfaces with the Spring Boot identity-service backend:
 * 1. Account Lifecycle & Sovereign Triple-Lock Login
 * 2. Quantum Pre-Key Directory & Continuous Replenishment
 * 3. RFC 6962 Key Transparency Inclusion & Consistency Audits
 * 4. Micro Proof-of-Work (mPoW) Hashcash Anti-Spam Challenges
 * 5. 6-Digit PIN Zero-Knowledge Master Key Vault Escrow
 * 6. EC-OPRF Blind Address Book Contact Discovery
 */
interface IdentityApiService {

    // =========================================================================
    // 1. Account Registration & Sovereign Authentication
    // =========================================================================

    @POST("/api/v1/accounts/sna/initiate")
    suspend fun initiateSna(
        @Body request: InitiateSnaRequest,
        @Header("X-PoW-Challenge-Id") powChallengeId: String? = null,
        @Header("X-PoW-Nonce") powNonce: String? = null,
        @Header("X-Number-Change-Permit") numberChangePermit: String? = null
    ): Response<InitiateSnaResponse>

    @GET("/api/v1/accounts/sna/callback")
    suspend fun snaCallback(
        @Query("session") sessionId: String,
        @Query("sig") sig: String? = null
    ): Response<SnaCallbackResponse>

    @POST("/api/v1/accounts/sna/verify")
    suspend fun verifySna(
        @Body request: VerifySnaRequest,
        @Header("X-Number-Change-Permit") numberChangePermit: String? = null
    ): Response<VerifyOtpResponse>

    @GET("/api/v1/accounts/magic-verify")
    suspend fun magicVerify(
        @Query("token") token: String
    ): Response<VerifyOtpResponse>

    @POST("/api/v1/accounts/otp/send")
    suspend fun sendOtp(
        @Header("X-PoW-Challenge-Id") powChallengeId: String? = null,
        @Header("X-PoW-Nonce") powNonce: String? = null,
        @Body request: SendOtpRequest,
        @Header("X-Number-Change-Permit") numberChangePermit: String? = null
    ): Response<SendOtpResponse>

    @POST("/api/v1/accounts/otp/verify")
    suspend fun verifyOtp(
        @Body request: VerifyOtpRequest
    ): Response<VerifyOtpResponse>

    @GET("/api/v1/accounts/usernames/available")
    suspend fun checkUsernameAvailability(
        @Query("username") username: String
    ): Response<UsernameAvailabilityResponse>

    @POST("/api/v1/accounts/usernames/reserve")
    suspend fun reserveUsername(
        @Header("Authorization") authHeader: String,
        @Query("username") username: String
    ): Response<ReserveUsernameResponse>

    @GET("/api/v1/accounts/attestation/challenge")
    suspend fun getAttestationChallenge(
        @Header("Authorization") authHeader: String? = null
    ): Response<AttestationChallengeResponse>

    @POST("/api/v1/accounts")
    suspend fun createAccount(
        @Header("Authorization") authHeader: String? = null,
        @Header("DPoP") dpopHeader: String? = null,
        @Header("X-Attestation-Nonce") attestationNonceHeader: String? = null,
        @Header("X-Play-Integrity-Token") playIntegrityHeader: String? = null,
        @Header("X-PoW-Challenge-Id") powChallengeId: String? = null,
        @Header("X-PoW-Nonce") powNonce: String? = null,
        @Body request: CreateAccountRequest
    ): Response<AuthSessionResponse>

    @POST("/api/v1/auth/sovereign-challenge")
    suspend fun requestSovereignChallenge(
        @Body request: SovereignChallengeRequest,
        @Header("Authorization") authHeader: String? = null
    ): Response<SovereignChallengeResponse>

    @POST("/api/v1/auth/recovery/initiate")
    suspend fun initiateRecovery(
        @Header("X-PoW-Challenge-Id") powChallengeId: String? = null,
        @Header("X-PoW-Nonce") powNonce: String? = null,
        @Body request: RecoveryInitiateRequest
    ): Response<RecoveryInitiateResponse>

    @POST("/api/v1/auth/recovery/verify")
    suspend fun verifyRecovery(
        @Body request: RecoveryVerifyRequest
    ): Response<AuthSessionResponse>

    @POST("/api/v1/auth/recovery/sovereign")
    suspend fun authenticateSovereign(
        @Body request: SovereignRecoveryRequest
    ): Response<AuthSessionResponse>

    @POST("/api/v1/auth/refresh")
    suspend fun refreshSession(
        @Header("X-Platform") platform: String? = null,
        @Header("X-Device-Id") deviceId: String? = null,
        @Header("DPoP") dpopHeader: String? = null,
        @Body request: RefreshTokenRequest
    ): Response<AuthSessionResponse>

    @POST("/api/v1/auth/logout")
    suspend fun logout(
        @Body request: RefreshTokenRequest
    ): Response<Map<String, String>>

    @POST("/api/v1/auth/quick-reauth/enroll")
    suspend fun enrollQuickReauth(
        @Body request: QuickReauthEnrollRequest
    ): Response<Map<String, String>>

    @DELETE("/api/v1/auth/quick-reauth")
    suspend fun revokeQuickReauth(): Response<Map<String, String>>

    @POST("/api/v1/auth/quick-login")
    suspend fun quickLogin(
        @Body request: QuickLoginRequest
    ): Response<AuthSessionResponse>

    @GET("/api/v1/auth/sessions")
    suspend fun getLinkedDevices(
        @Header("Authorization") authHeader: String? = null
    ): Response<List<ActiveSessionResponse>>

    @DELETE("/api/v1/auth/sessions/{sessionId}")
    suspend fun revokeLinkedDevice(
        @Header("Authorization") authHeader: String? = null,
        @Path("sessionId") sessionId: String
    ): Response<Map<String, String>>

    @POST("/api/v1/auth/magic-login")
    suspend fun magicLogin(
        @Body body: Map<String, String>
    ): Response<VerifyLoginOtpResponse>

    @POST("/api/v1/auth/emergency-revoke")
    suspend fun emergencyRevoke(
        @Body body: Map<String, String>
    ): Response<EmergencyTokenActionResponse>

    @POST("/api/v1/auth/panic-lock/token")
    suspend fun emergencyPanicLockViaToken(
        @Body body: Map<String, String>
    ): Response<EmergencyTokenActionResponse>

    @POST("/api/v1/auth/panic-lock")
    suspend fun triggerPanicLock(
        @Header("Authorization") authHeader: String? = null,
        @Body body: PanicLockRequest? = null
    ): Response<Map<String, String>>

    @POST("/api/v1/auth/lockout-account")
    suspend fun emergencyLockoutAccount(
        @Body request: EmergencyLockoutRequest
    ): Response<EmergencyLockoutResponse>

    @POST("/api/v1/auth/remote-wipe")
    suspend fun executeRemoteWipe(
        @Header("Authorization") authHeader: String? = null,
        @Body request: RemoteWipeRequest
    ): Response<Map<String, String>>

    // Hardware & Carrier SIM Binding / Anti-SIM-Swap
    @GET("/api/v1/auth/sim-binding")
    suspend fun getSimBindingStatus(): Response<SimBindingStatusResponse>

    @POST("/api/v1/auth/sim-binding/verify")
    suspend fun verifySimBinding(
        @Body request: SimAttestationPayload
    ): Response<SimBindingStatusResponse>

    @POST("/api/v1/auth/sim-binding/rebind")
    suspend fun rebindSimBinding(
        @Body request: SimAttestationPayload
    ): Response<SimBindingStatusResponse>

    @PATCH("/api/v1/auth/sim-binding/policy")
    suspend fun updateSimBindingPolicy(
        @Body request: SimBindingPolicyRequest
    ): Response<SimBindingStatusResponse>

    // =========================================================================
    // 2. Quantum Pre-Key Directory Management
    // =========================================================================

    @POST("/api/v1/keys/init")
    suspend fun initializeDeviceKeys(
        @Body request: PrekeyInitRequest
    ): Response<Map<String, String>>

    @POST("/api/v1/keys/continuity-proof")
    suspend fun attachContinuityProof(
        @Header("X-Device-Id") deviceId: String? = null,
        @Body request: ContinuityProofRequest
    ): Response<Map<String, String>>

    @POST("/api/v1/keys/replenish")
    suspend fun replenishOneTimePrekeys(
        @Header("X-Device-Id") deviceId: String? = null,
        @Body request: PrekeyReplenishRequest
    ): Response<Map<String, String>>

    @PUT("/api/v1/keys/signed-prekey")
    suspend fun rotateSignedPrekey(
        @Header("X-Device-Id") deviceId: String? = null,
        @Body request: SignedPrekeyRotationRequest
    ): Response<Map<String, String>>

    @GET("/api/v1/keys/{recipient}/bundle")
    suspend fun getRecipientPrekeyBundles(
        @Path("recipient") recipient: String
    ): Response<RecipientPrekeyBundlesResponse>

    @GET("/api/v1/keys/status")
    suspend fun getPrekeyPoolStatus(
        @Header("X-Device-Id") deviceId: String? = null
    ): Response<PrekeyPoolStatusResponse>

    @GET("/api/v1/keys/{recipientIdentifier}/safety-number")
    suspend fun getSafetyNumber(
        @Header("X-Device-Id") deviceId: String? = null,
        @Path("recipientIdentifier") recipientIdentifier: String
    ): Response<SafetyNumberResponse>

    // =========================================================================
    // 3. Merkle Key Transparency Audits
    // =========================================================================

    @GET("/api/v1/keys/transparency/sth")
    suspend fun getLatestSignedTreeHead(): Response<SignedTreeHeadResponse>

    @GET("/api/v1/keys/transparency/inclusion-proof")
    suspend fun getInclusionProof(
        @Query("accountId") accountId: String,
        @Query("deviceId") deviceId: String? = null
    ): Response<MerkleInclusionProofResponse>

    @GET("/api/v1/keys/transparency/proof/{recipientIdentifier}")
    suspend fun getInclusionProofByRecipient(
        @Path("recipientIdentifier") recipientIdentifier: String
    ): Response<MerkleInclusionProofResponse>

    @POST("/api/v1/keys/transparency/publish")
    suspend fun publishTransparencyEpoch(): Response<ResponseBody>

    @POST("/api/v1/keys/transparency/witness")
    suspend fun registerTransparencyWitness(
        @Body request: WitnessSignatureRequest
    ): Response<SignedTreeHeadResponse>

    @GET("/api/v1/keys/transparency/consistency-proof")
    suspend fun getConsistencyProof(
        @Query("firstTreeSize") firstTreeSize: Long,
        @Query("secondTreeSize") secondTreeSize: Long
    ): Response<MerkleConsistencyProofResponse>

    @GET("/api/v1/keys/transparency/self-audit")
    suspend fun selfAudit(
        @Header("X-Device-Id") deviceId: String? = null
    ): Response<SelfAuditResponse>

    // =========================================================================
    // 4. Micro Proof-of-Work (mPoW) & Censorship-Resilient Bridge Manifests
    // =========================================================================

    @GET("/api/v1/accounts/pow/challenge")
    suspend fun requestRegistrationPowChallenge(
        @Query("difficulty") difficulty: Int = 4
    ): Response<PowChallengeResponse>

    @GET("/api/v1/auth/pow/challenge")
    suspend fun requestPowChallenge(
        @Query("difficulty") difficulty: Int = 4
    ): Response<PowChallengeResponse>

    @GET("/api/v1/transport/bridges")
    suspend fun getSignedTransportBridges(): Response<SignedBridgeManifestResponse>

    @GET("/.well-known/jwks.json")
    suspend fun getJwks(): Response<JwksResponse>

    @POST("/api/v1/auth/upload-voucher/blind")
    suspend fun requestBlindedUploadVoucher(
        @Body request: BlindedVoucherRequest
    ): Response<BlindedVoucherResponse>

    @GET("/api/v1/auth/sealed-sender/certificate")
    suspend fun getSealedSenderCertificate(
        @Query("identityKeyPublic") identityKeyPublicBase64: String? = null
    ): Response<SealedSenderCertificateResponse>

    // =========================================================================
    // 5. Sovereign Backup Key Vault Escrow
    // =========================================================================

    @GET("/api/v1/backup/vault/oprf-enclave-key")
    suspend fun getOprfEnclaveKey(): Response<BackupOprfEnclaveKeyResponse>

    @POST("/api/v1/backup/vault/oprf-evaluate")
    suspend fun evaluateBackupOprf(
        @Body request: BackupOprfEvaluateRequest
    ): Response<BackupOprfEvaluateResponse>

    @POST("/api/v1/backup/vault/register")
    suspend fun registerBackupVault(
        @Body request: RegisterBackupVaultRequest
    ): Response<BackupVaultStatusResponse>

    @POST("/api/v1/backup/vault/recover")
    suspend fun recoverBackupVault(
        @Body request: RecoverBackupVaultRequest
    ): Response<BackupKeyRecoveryResponse>

    @GET("/api/v1/backup/vault/status")
    suspend fun getBackupVaultStatus(): Response<BackupVaultStatusResponse>

    @DELETE("/api/v1/backup/vault")
    suspend fun shredBackupVault(
        @Query("reason") reason: String? = null
    ): Response<ShredBackupVaultResponse>

    // Encrypted Chat Backup + Duress PIN Custody
    @POST("/api/v1/backup/chats/upload")
    suspend fun uploadEncryptedChats(
        @Body request: UploadChatBackupRequest
    ): Response<ChatBackupStatusResponse>

    @GET("/api/v1/backup/chats/status")
    suspend fun getEncryptedChatsStatus(): Response<ChatBackupStatusResponse>

    @GET("/api/v1/backup/chats/manifest")
    suspend fun getEncryptedChatsManifest(): Response<ChatBackupManifestResponse>

    @POST("/api/v1/backup/chats/download")
    suspend fun downloadEncryptedChats(
        @Body request: DownloadChatBackupRequest
    ): Response<ChatBackupDownloadResponse>

    @POST("/api/v1/backup/chats/rotate-pin")
    suspend fun rotateEncryptedChatBackupPin(
        @Body request: RotateChatBackupPinRequest
    ): Response<ChatBackupStatusResponse>

    @DELETE("/api/v1/backup/chats")
    suspend fun shredEncryptedChats(
        @Query("reason") reason: String? = null
    ): Response<ShredBackupVaultResponse>

    @POST("/api/v1/backup/duress/configure")
    suspend fun configureDuressPin(
        @Body request: ConfigureDuressPinRequest
    ): Response<Map<String, String>>

    @DELETE("/api/v1/backup/duress")
    suspend fun clearDuressPin(): Response<Map<String, String>>

    @POST("/api/v1/auth/duress-trigger")
    suspend fun triggerDuressWipe(): Response<Map<String, String>>

    // =========================================================================
    // 6. EC-OPRF Blind Contact Discovery (Threshold VOPRF + ML-KEM-1024 Envelope)
    // =========================================================================

    @GET("/api/v1/accounts/me/contacts/oprf-key")
    suspend fun getContactOprfKey(): Response<ContactOprfKeyResponse>

    @POST("/api/v1/accounts/me/contacts/oprf-evaluate")
    suspend fun evaluateOprfBatch(
        @Body request: OprfBatchEvaluateRequest
    ): Response<OprfBatchEvaluateResponse>

    @POST("/api/v1/accounts/me/contacts/discover")
    suspend fun discoverContacts(
        @Body request: ContactDiscoveryRequest
    ): Response<ContactDiscoveryResponse>

    // =========================================================================
    // 7. Account Profile & Lifecycle Management
    // =========================================================================

    @GET("/api/v1/accounts/me")
    suspend fun getProfile(
        @Header("Authorization") authHeader: String? = null
    ): Response<UserProfileResponse>

    @PATCH("/api/v1/accounts/me")
    suspend fun updateDisplayName(
        @Header("Authorization") authHeader: String? = null,
        @Body request: UpdateProfileRequest
    ): Response<UserProfileResponse>

    @PUT("/api/v1/accounts/me/avatar")
    suspend fun updateAvatarPointer(
        @Header("Authorization") authHeader: String? = null,
        @Body request: UpdateAvatarRequest
    ): Response<UserProfileResponse>

    @DELETE("/api/v1/accounts/me/avatar")
    suspend fun clearAvatarPointer(
        @Header("Authorization") authHeader: String? = null
    ): Response<UserProfileResponse>

    @GET("/api/v1/accounts/me/contacts/{targetAccountId}/avatar")
    suspend fun lookupContactAvatar(
        @Header("Authorization") authHeader: String? = null,
        @Path("targetAccountId") targetAccountId: String
    ): Response<AvatarLookupResponse>

    @GET("/api/v1/accounts/me/contacts/{targetIdentifier}/profile")
    suspend fun getPeerProfile(
        @Header("Authorization") authHeader: String? = null,
        @Path("targetIdentifier") targetIdentifier: String
    ): Response<PeerProfileResponse>

    @PUT("/api/v1/accounts/me/privacy/discovery")
    suspend fun updatePrivacyDiscovery(
        @Header("Authorization") authHeader: String? = null,
        @Body request: UpdatePrivacyDiscoveryRequest
    ): Response<UserProfileResponse>

    @POST("/api/v1/accounts/me/privacy/chat-pin")
    suspend fun setOrChangeChatPin(
        @Header("Authorization") authHeader: String? = null,
        @Body request: SetChatPinRequest
    ): Response<UserProfileResponse>

    @POST("/api/v1/accounts/me/privacy/qr-invite/reset")
    suspend fun resetQrInvite(
        @Header("Authorization") authHeader: String? = null,
        @Body request: ResetQrInviteRequest
    ): Response<UserProfileResponse>

    @GET("/api/v1/accounts/me/contacts/qr/{qrToken}/profile")
    suspend fun resolveQrInviteProfile(
        @Header("Authorization") authHeader: String? = null,
        @Path("qrToken") qrToken: String
    ): Response<PeerProfileResponse>

    @POST("/api/v1/accounts/me/contacts/authorize-pin")
    suspend fun authorizePeerWithChatPin(
        @Header("Authorization") authHeader: String? = null,
        @Body request: AuthorizeChatPinRequest
    ): Response<PeerProfileResponse>

    @GET("/api/v1/accounts/me/blocked")
    suspend fun getBlockedUsers(
        @Header("Authorization") authHeader: String? = null
    ): Response<List<BlockedUserResponse>>

    @PUT("/api/v1/accounts/me/blocked/{targetIdentifier}")
    suspend fun blockUser(
        @Header("Authorization") authHeader: String? = null,
        @Path("targetIdentifier") targetIdentifier: String
    ): Response<BlockedUserResponse>

    @DELETE("/api/v1/accounts/me/blocked/{targetIdentifier}")
    suspend fun unblockUser(
        @Header("Authorization") authHeader: String? = null,
        @Path("targetIdentifier") targetIdentifier: String
    ): Response<UnblockUserResponse>

    @POST("/api/v1/accounts/me/verify-pin")
    suspend fun verifySovereignPin(
        @Header("Authorization") authHeader: String? = null,
        @Body request: VerifySovereignPinRequest = VerifySovereignPinRequest()
    ): Response<VerifySovereignPinResponse>

    @POST("/api/v1/accounts/me/contact/verify-pin")
    suspend fun verifyPinForContactMigration(
        @Header("Authorization") authHeader: String? = null,
        @Body request: VerifyContactMigrationPinRequest
    ): Response<NumberChangePermitResponse>

    @POST("/api/v1/accounts/me/contact")
    suspend fun migrateContact(
        @Header("Authorization") authHeader: String? = null,
        @Body request: ChangeContactRequest
    ): Response<UserProfileResponse>

    @POST("/api/v1/accounts/me/recovery-email/send")
    suspend fun sendRecoveryEmailOtp(
        @Header("Authorization") authHeader: String? = null,
        @Body request: SendRecoveryEmailRequest
    ): Response<SendRecoveryEmailResponse>

    @POST("/api/v1/accounts/me/recovery-email/confirm")
    suspend fun confirmRecoveryEmail(
        @Header("Authorization") authHeader: String? = null,
        @Body request: ConfirmRecoveryEmailRequest
    ): Response<UserProfileResponse>

    @DELETE("/api/v1/accounts/me/recovery-email")
    suspend fun removeRecoveryEmail(
        @Header("Authorization") authHeader: String? = null
    ): Response<UserProfileResponse>

    @PATCH("/api/v1/accounts/me/watchdog-policy")
    suspend fun updateWatchdogPolicy(
        @Header("Authorization") authHeader: String? = null,
        @Body request: WatchdogPolicyRequest
    ): Response<WatchdogPolicyResponse>

    @DELETE("/api/v1/accounts/me")
    suspend fun deactivateAccount(
        @Header("Authorization") authHeader: String? = null
    ): Response<DeactivateAccountResponse>

    @POST("/api/v1/accounts/me/reactivate")
    suspend fun reactivateAccount(
        @Header("Authorization") authHeader: String? = null
    ): Response<UserProfileResponse>

    @POST("/api/v1/auth/otp/send")
    suspend fun sendLoginOtp(
        @Body body: Map<String, String>
    ): Response<SendLoginOtpResponse>

    @POST("/api/v1/auth/otp/verify")
    suspend fun verifyLoginOtp(
        @Body body: Map<String, String>
    ): Response<VerifyLoginOtpResponse>

    @POST("/api/v1/auth/sna/initiate")
    suspend fun initiateAuthSna(
        @Body body: Map<String, String>
    ): Response<InitiateSnaResponse>

    @GET("/api/v1/auth/sna/callback")
    suspend fun authSnaCallback(
        @Query("session") sessionId: String
    ): Response<SnaCallbackResponse>

    @POST("/api/v1/auth/sna/verify")
    suspend fun verifyAuthSna(
        @Body body: Map<String, String>
    ): Response<VerifyLoginOtpResponse>

    @POST("/api/v1/auth/login")
    suspend fun login(
        @Header("Authorization") authHeader: String? = null,
        @Header("X-Platform") platform: String? = null,
        @Header("X-Device-Id") deviceId: String? = null,
        @Header("DPoP") dpopHeader: String? = null,
        @Header("X-Sovereign-PIN") pinHeader: String? = null,
        @Body request: LoginRequest? = null
    ): Response<AuthSessionResponse>

    // =========================================================================
    // Notifications & Real-Time SSE Wakeup Channel
    // =========================================================================

    @POST("/api/v1/notifications/push-token")
    suspend fun registerPushToken(
        @Header("Authorization") authHeader: String? = null,
        @Body request: RegisterPushTokenRequest
    ): Response<PushTokenStatusResponse>

    @DELETE("/api/v1/notifications/push-token")
    suspend fun deactivatePushToken(
        @Header("Authorization") authHeader: String? = null,
        @Query("deviceId") deviceId: String
    ): Response<PushTokenStatusResponse>

    @Streaming
    @GET("/api/v1/notifications/stream")
    suspend fun streamNotifications(
        @Header("Authorization") authHeader: String? = null
    ): Response<ResponseBody>

    // =========================================================================
    // Companion Provisioning & Multi-Device Encrypted Sync
    // =========================================================================

    @POST("/api/v1/auth/companion/link/approve")
    suspend fun approveCompanionLink(
        @Header("Authorization") authHeader: String? = null,
        @Body request: ApproveCompanionLinkRequest
    ): Response<ApproveCompanionLinkResponse>

    @POST("/api/v1/auth/companion/link/complete")
    suspend fun completeCompanionLink(
        @Header("X-Platform") platform: String,
        @Header("X-Device-Id") deviceId: String,
        @Header("X-Device-Name") deviceName: String? = null,
        @Header("DPoP") dpopHeader: String? = null,
        @Body request: CompleteCompanionLinkRequest
    ): Response<CompanionLinkCompleteResponse>

    @POST("/api/v1/sync/push")
    suspend fun pushDeviceSyncEnvelope(
        @Header("Authorization") authHeader: String? = null,
        @Body request: DeviceSyncPushRequest
    ): Response<DeviceSyncEnvelopeResponse>

    @GET("/api/v1/sync/pull")
    suspend fun pullDeviceSyncEnvelopes(
        @Header("Authorization") authHeader: String? = null,
        @Query("afterSeq") afterSeq: Long = 0L
    ): Response<List<DeviceSyncEnvelopeResponse>>

    @POST("/api/v1/sync/ack")
    suspend fun ackDeviceSyncEnvelopes(
        @Header("Authorization") authHeader: String? = null,
        @Body request: DeviceSyncAckRequest
    ): Response<DeviceSyncAckResponse>
}

// =============================================================================
// Data Transfer Objects (DTOs)
// =============================================================================

@Serializable
data class InitiateSnaRequest(
    val contact: String
)

@Serializable
data class InitiateSnaResponse(
    val snaSessionId: String,
    val checkUrl: String,
    val expiresInSeconds: Long = 180,
    val message: String? = null
)

@Serializable
data class SnaCallbackResponse(
    val status: String = "",
    val message: String? = null
)

@Serializable
data class VerifySnaRequest(
    val snaSessionId: String
)

@Serializable
data class SendOtpRequest(
    val contact: String
)

@Serializable
data class SendOtpResponse(
    val challengeId: String,
    val contactType: String,
    val maskedContact: String,
    val expiresInSeconds: Long = 300,
    val cooldownSeconds: Int = 30,
    val resendsUsed: Int = 0,
    val resendsRemaining: Int = 5,
    val attemptsRemaining: Int = 7,
    val maxAttempts: Int = 7,
    val message: String? = null
)

@Serializable
data class VerifyOtpRequest(
    val challengeId: String? = null,
    val otp: String,
    val contact: String? = null
)

@Serializable
data class VerifyOtpResponse(
    val registrationToken: String,
    val attestationNonce: String? = null,
    val tokenType: String = "Bearer",
    val expiresInSeconds: Long = 600,
    val message: String? = null,
    val verifiedContact: String? = null
)

@Serializable
data class AttestationChallengeResponse(
    val attestationNonce: String,
    val expiresInSeconds: Long = 600,
    val message: String? = null
)

@Serializable
data class UsernameAvailabilityResponse(
    val username: String,
    val available: Boolean
)

@Serializable
data class ReserveUsernameResponse(
    val message: String,
    val username: String,
    val expiresInSeconds: Long = 600,
    val remainingSessionAttempts: Int? = null
)

@Serializable
data class CreateAccountRequest(
    val username: String,
    val displayName: String,
    val registrationToken: String? = null,
    val deviceName: String? = null,
    val deviceFingerprint: String? = null,
    val recoveryEmail: String? = null,
    val masterRecoveryPublicKey: String? = null,
    val identityKeyPublic: String? = null,
    val kyberIdentityKeyPublic: String? = null,
    val signedPrekeyId: Int? = null,
    val signedPrekeyPublic: String? = null,
    val signedPrekeySignature: String? = null,
    val kyberSignedPrekeyPublic: String? = null,
    val kyberSignedPrekeySignature: String? = null,
    val oneTimePrekeys: List<OneTimePrekeyEntry>? = null,
    val attestationCertificateChain: List<String>? = null,
    val attestationNonce: String? = null,
    val playIntegrityToken: String? = null,
    val organizationId: String? = null,
    val organizationInviteCode: String? = null,
    val pqcIdentityKeyPublic: String? = null,
    val signedPrekeyPqcSignature: String? = null,
    val kyberSignedPrekeyPqcSignature: String? = null,
    val simBinding: SimAttestationPayload? = null
)

@Serializable
data class OneTimePrekeyEntry(
    val keyId: Int,
    val oneTimePrekeyPublicBase64: String,
    val kyberOneTimePrekeyPublicBase64: String
)

@Serializable
data class RefreshTokenRequest(
    val refreshToken: String,
    val attestationNonce: String? = null,
    val attestationCertificateChain: List<String>? = null,
    val playIntegrityToken: String? = null,
    val rebootDetected: Boolean? = null,
    val revokeQuickReauth: Boolean? = null
)

@Serializable
data class AuthSessionResponse(
    val sessionId: String,
    val accountId: String,
    val username: String,
    val deviceType: String,
    val accessToken: String,
    val tokenType: String,
    val refreshToken: String,
    val expiresAt: String,
    val recoveryPin: String? = null,
    val sovereignPin: String? = null,
    val accountStatus: String? = null,
    val duressTriggered: Boolean = false
)

@Serializable
data class RecoveryInitiateRequest(
    val contact: String? = null,
    val phone: String? = null,
    val email: String? = null,
    val identifier: String? = null,
    val accountId: String? = null
)

@Serializable
data class RecoveryInitiateResponse(
    val challengeId: String = "",
    val maskedTarget: String? = null,
    val maskedRecoveryEmail: String? = null,
    val deliveryChannel: String? = null,
    val cooldownSeconds: Int = 30,
    val resendsUsed: Int = 0,
    val resendsRemaining: Int = 5,
    val attemptsRemaining: Int = 7,
    val maxAttempts: Int = 7,
    val message: String? = null
)

@Serializable
data class RecoveryVerifyRequest(
    val challengeId: String,
    val otp: String
)

@Serializable
data class SovereignChallengeRequest(
    val identifier: String
)

@Serializable
data class SovereignChallengeResponse(
    val challengeId: String,
    val challengeNonce: String,
    val expiresAt: String,
    val algorithm: String? = null,
    val accountId: String? = null
)

@Serializable
data class SovereignRecoveryRequest(
    val identifier: String,
    val recoveryPin: String,
    val challengeId: String,
    val pqcSignature: String,
    val challengeNonce: String? = null,
    val newPhoneNumber: String? = null,
    val newEmail: String? = null,
    val deviceName: String? = null,
    val deviceFingerprint: String? = null,
    val newDeviceIdentityKeyPublic: String? = null,
    val newDeviceKyberIdentityKeyPublic: String? = null,
    val newDeviceSignedPrekeyPublic: String? = null,
    val newDeviceSignedPrekeySignature: String? = null,
    val newDeviceSignedPrekeyId: Long? = null,
    val newDeviceKyberSignedPrekeyPublic: String? = null,
    val newDeviceKyberSignedPrekeySignature: String? = null,
    val newDeviceOneTimePrekeys: List<OneTimePrekeyEntry>? = null,
    val hardwareAttestationStatement: String? = null,
    val newDeviceContinuitySignature: String? = null,
    val newDevicePqcIdentityKeyPublic: String? = null,
    val newDeviceSignedPrekeyPqcSignature: String? = null,
    val newDeviceKyberSignedPrekeyPqcSignature: String? = null,
    val simBinding: SimAttestationPayload? = null,
    val playIntegrityToken: String? = null
)

@Serializable
data class ContinuityProofRequest(
    val deviceId: String? = null,
    val identityKeyPublicBase64: String,
    val kyberIdentityKeyPublicBase64: String,
    val continuitySignatureBase64: String,
    val pqcIdentityKeyPublicBase64: String? = null
)

@Serializable
data class PrekeyInitRequest(
    val identityKeyPublicBase64: String,
    val kyberIdentityKeyPublicBase64: String,
    val signedPrekeyId: Int,
    val signedPrekeyPublicBase64: String,
    val signedPrekeySignatureBase64: String,
    val kyberSignedPrekeyPublicBase64: String,
    val kyberSignedPrekeySignatureBase64: String? = null,
    val oneTimePrekeys: List<OneTimePrekeyEntry>,
    val continuitySignatureBase64: String? = null,
    val pqcIdentityKeyPublicBase64: String? = null,
    val signedPrekeyPqcSignatureBase64: String? = null,
    val kyberSignedPrekeyPqcSignatureBase64: String? = null
)

@Serializable
data class PrekeyReplenishRequest(
    val oneTimePrekeys: List<OneTimePrekeyEntry>
)

@Serializable
data class SignedPrekeyRotationRequest(
    val signedPrekeyId: Int,
    val signedPrekeyPublicBase64: String,
    val signatureBase64: String,
    val kyberSignedPrekeyPublicBase64: String,
    val kyberSignatureBase64: String? = null,
    val signedPrekeyPqcSignatureBase64: String? = null,
    val kyberSignedPrekeyPqcSignatureBase64: String? = null,
    val attestationCertificateChain: List<String>? = null,
    val attestationNonce: String? = null,
    val playIntegrityToken: String? = null
)

@Serializable
data class RecipientPrekeyBundlesResponse(
    val recipientAccountId: String,
    val recipientUsername: String? = null,
    val deviceBundles: List<DevicePrekeyBundleResponse> = emptyList(),
    val masterRecoveryPublicKeyBase64: String? = null
)

@Serializable
data class DevicePrekeyBundleResponse(
    val deviceId: String,
    val identityKeyPublicBase64: String,
    val kyberIdentityKeyPublicBase64: String,
    val signedPrekeyId: Int,
    val signedPrekeyPublicBase64: String,
    val signedPrekeySignatureBase64: String,
    val kyberSignedPrekeyPublicBase64: String,
    val kyberSignedPrekeySignatureBase64: String? = null,
    val oneTimePrekeyId: Int? = null,
    val oneTimePrekeyPublicBase64: String? = null,
    val kyberOneTimePrekeyPublicBase64: String? = null,
    val continuitySignatureBase64: String? = null,
    val pqcIdentityKeyPublicBase64: String? = null,
    val signedPrekeyPqcSignatureBase64: String? = null,
    val kyberSignedPrekeyPqcSignatureBase64: String? = null
)

@Serializable
data class PrekeyPoolStatusResponse(
    val deviceId: String,
    val unconsumedOneTimePrekeys: Long = 0,
    val replenishmentRequired: Boolean = false,
    val minimumRecommendedThreshold: Int = 15
)

@Serializable
data class SafetyNumberResponse(
    val myAccountId: String,
    val theirAccountId: String,
    val safetyNumber: String,
    val fingerprintHex: String,
    val qrCodePayload: String
)

@Serializable
data class MerkleInclusionProofResponse(
    val accountId: String,
    val deviceId: String? = null,
    val leafIndex: Long = 0,
    val leafHashBase64: String? = null,
    val auditPath: List<AuditStepResponse> = emptyList(),
    val signedTreeHead: SignedTreeHeadResponse? = null
)

@Serializable
data class SignedTreeHeadResponse(
    val epochId: Long = 0,
    val treeSize: Long = 0,
    val rootHashBase64: String = "",
    val signatureRsaBase64: String? = null,
    val signaturePqcBase64: String? = null,
    val witnessSignaturesJson: String? = null,
    val timestamp: String? = null
)

@Serializable
data class AuditStepResponse(
    val siblingHashBase64: String,
    val isRightChild: Boolean
)

@Serializable
data class MerkleConsistencyProofResponse(
    val firstTreeSize: Long,
    val secondTreeSize: Long,
    val firstRootHashBase64: String,
    val secondRootHashBase64: String,
    val consistencyPath: List<String>
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SelfAuditResponse(
    val accountId: String,
    val deviceId: String,
    @JsonNames("isCompliant", "verified", "compliant")
    val verified: Boolean = false,
    @JsonNames("lastEpochId", "epochId")
    val epochId: Long = 0,
    val leafIndex: Long = 0,
    val leafHashBase64: String? = null,
    val treeSize: Long = 0,
    val inclusionProof: MerkleInclusionProofResponse? = null
) {
    val resolvedTreeSize: Long
        get() = inclusionProof?.signedTreeHead?.treeSize ?: treeSize
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class PowChallengeResponse(
    val challengeId: String,
    val challenge: String,
    val difficulty: Int = 4,
    @JsonNames("prefix")
    val requiredPrefix: String = "",
    @JsonNames("ttlSeconds")
    val expiresInSeconds: Long = 120,
    @JsonNames("instruction")
    val message: String? = null
) {
    val prefix: String
        get() = requiredPrefix.ifBlank { "0".repeat(difficulty.coerceIn(1, 8)) }
}

@Serializable
data class BackupOprfEnclaveKeyResponse(
    val keyId: String = "",
    val algorithm: String = "ML-KEM-1024",
    val publicKeyBase64: String = "",
    val issuedAt: String = "",
    val expiresAt: String = "",
    val signatureBase64: String = ""
)

@Serializable
data class BackupOprfEvaluateRequest(
    val scope: String? = null,
    val purpose: String? = null,
    val blindedPointBase64: String? = null,
    val duressBlindedPointBase64: String? = null,
    val pqcEnvelopeVersion: Int? = null,
    val serverKeyId: String? = null,
    val kemCiphertextBase64: String? = null,
    val encryptedRequestBase64: String? = null
)

@Serializable
data class BackupOprfEvaluateResponse(
    val oprfVersion: Int = 2,
    val enclaveMode: String = "LOCAL_HSM_ENCLAVE",
    val evaluatedPointBase64: String = "",
    val duressEvaluatedPointBase64: String? = null,
    val challengeId: String? = null,
    val registrationScalarTicket: String? = null,
    val remainingAttempts: Int = 10,
    val maxAttempts: Int = 10,
    val message: String = "",
    val pqcEnvelopeVersion: Int = 0,
    val serverKeyId: String? = null,
    val encryptedResponseBase64: String? = null
)

@Serializable
data class RegisterBackupVaultRequest(
    val pin: String? = null,
    val wrappedBackupKeyBase64: String,
    val backupSaltBase64: String,
    val vaultAuthProofBase64: String? = null,
    val registrationScalarTicket: String? = null
)

@Serializable
data class RecoverBackupVaultRequest(
    val pin: String? = null,
    val challengeId: String? = null,
    val vaultAuthProofBase64: String? = null,
    val duressAuthProofBase64: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class BackupVaultStatusResponse(
    @JsonNames("isVaultArmed", "vaultArmed", "configured")
    val configured: Boolean = false,
    val failedAttempts: Int = 0,
    val remainingAttempts: Int = 10,
    val maxAttempts: Int = 10,
    @JsonNames("isShredded", "shredded")
    val shredded: Boolean = false,
    val shredReason: String? = null,
    val lastAttemptAt: String? = null,
    val oprfVersion: Int = 1,
    val enclaveMode: String = "LEGACY"
)

@Serializable
data class ShredBackupVaultResponse(
    val status: String? = null,
    val message: String? = null
)

@Serializable
data class BackupKeyRecoveryResponse(
    val status: String,
    val wrappedBackupKeyBase64: String? = null,
    val backupSaltBase64: String? = null,
    val remainingAttempts: Int,
    val message: String
)

@Serializable
data class UploadChatBackupRequest(
    val pin: String? = null,
    val encryptedChatBlobBase64: String? = null,
    val chatSaltBase64: String,
    val wrappedChatKeyBase64: String,
    val blobSha256: String? = null,
    val conversationCount: Int,
    val messageCount: Int,
    val vaultAuthProofBase64: String? = null,
    val registrationScalarTicket: String? = null,
    val kemCiphertextBase64: String? = null,
    val formatVersion: Int? = null,
    val targetBackupVersion: Long? = null,
    val epochNonceBase64: String? = null,
    val blobSha3512: String? = null,
    val manifestMldsaSigBase64: String? = null,
    val signerDeviceId: String? = null,
    val manifestTimestampMs: Long? = null,
    val storageProvider: String? = null,
    val externalFileRef: String? = null,
    val encryptedSizeBytes: Long? = null,
    val maskedDriveEmail: String? = null
)

@Serializable
data class DownloadChatBackupRequest(
    val pin: String? = null,
    val challengeId: String? = null,
    val vaultAuthProofBase64: String? = null,
    val duressAuthProofBase64: String? = null
)

@Serializable
data class RotateChatBackupPinRequest(
    val currentPin: String? = null,
    val currentChallengeId: String? = null,
    val currentVaultAuthProofBase64: String? = null,
    val duressAuthProofBase64: String? = null,
    val newPin: String? = null,
    val newChatSaltBase64: String,
    val newWrappedChatKeyBase64: String,
    val newVaultAuthProofBase64: String? = null,
    val newRegistrationScalarTicket: String? = null,
    val newKemCiphertextBase64: String? = null
)

@Serializable
data class ChatBackupStatusResponse(
    val configured: Boolean = false,
    val conversationCount: Int = 0,
    val messageCount: Int = 0,
    val sizeBytes: Long = 0L,
    val backupVersion: Long = 0L,
    val failedAttempts: Int = 0,
    val remainingAttempts: Int = 10,
    val maxAttempts: Int = 10,
    val shredded: Boolean = false,
    val shredReason: String? = null,
    val duressConfigured: Boolean = false,
    val updatedAt: String? = null,
    val oprfVersion: Int = 1,
    val enclaveMode: String = "LEGACY",
    val pqKemProtected: Boolean = false,
    val pqKeyVersion: Int = 0,
    val formatVersion: Int = 2,
    val lqb3EpochProtected: Boolean = false,
    val manifestMldsaSigned: Boolean = false,
    val signerDeviceId: String? = null,
    val storageProvider: String = "POSTGRES_INLINE",
    val externalFileRef: String? = null,
    val maskedDriveEmail: String? = null
)

@Serializable
data class ChatBackupManifestResponse(
    val configured: Boolean = false,
    val shredded: Boolean = false,
    val storageProvider: String = "POSTGRES_INLINE",
    val externalFileRef: String? = null,
    val encryptedSizeBytes: Long = 0L,
    val formatVersion: Int = 0,
    val backupVersion: Long = 0L,
    val epochNonceBase64: String? = null,
    val blobSha3512: String? = null,
    val conversationCount: Int = 0,
    val messageCount: Int = 0,
    val manifestMldsaSigBase64: String? = null,
    val signerDeviceId: String? = null,
    val signerPqcIdentityKeyPublicBase64: String? = null,
    val signerContinuitySignatureBase64: String? = null,
    val signerIdentityKeyPublicBase64: String? = null,
    val signerKyberIdentityKeyPublicBase64: String? = null,
    val manifestTimestampMs: Long? = null,
    val duressConfigured: Boolean = false,
    val remainingAttempts: Int = 10,
    val maxAttempts: Int = 10,
    val maskedDriveEmail: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ChatBackupDownloadResponse(
    val status: String = "",
    @JsonNames("decoy", "isDecoy")
    val isDecoy: Boolean = false,
    val encryptedChatBlobBase64: String = "",
    val chatSaltBase64: String = "",
    val wrappedChatKeyBase64: String = "",
    val blobSha256: String = "",
    val conversationCount: Int = 0,
    val messageCount: Int = 0,
    val remainingAttempts: Int = 10,
    val message: String = "",
    val kemCiphertextBase64: String? = null,
    val pqKeyVersion: Int = 0,
    val formatVersion: Int = 2,
    val backupVersion: Long = 1L,
    val epochNonceBase64: String? = null,
    val blobSha3512: String? = null,
    val manifestMldsaSigBase64: String? = null,
    val signerDeviceId: String? = null,
    val signerPqcIdentityKeyPublicBase64: String? = null,
    val signerContinuitySignatureBase64: String? = null,
    val signerIdentityKeyPublicBase64: String? = null,
    val signerKyberIdentityKeyPublicBase64: String? = null,
    val manifestTimestampMs: Long? = null,
    val storageProvider: String = "POSTGRES_INLINE",
    val externalFileRef: String? = null,
    val encryptedSizeBytes: Long = 0L,
    val maskedDriveEmail: String? = null
)

@Serializable
data class ConfigureDuressPinRequest(
    val duressPin: String? = null,
    val currentSovereignPin: String? = null,
    val duressAuthProofBase64: String? = null,
    val registrationScalarTicket: String? = null
)

@Serializable
data class ContactOprfKeyResponse(
    val keyId: String,
    val kemAlgorithm: String,
    val publicKeyBase64: String,
    val kemPublicKeyBase64: String? = null,
    val contactOprfVersion: Int = 2,
    val contactOprfPublicKeyBase64: String,
    val enclaveMode: String? = null,
    val requirePqcEnvelope: Boolean = false,
    val issuedAt: String,
    val expiresAt: String,
    val manifestSignature: String,
    val kemManifestSignature: String? = null
)

@Serializable
data class OprfBatchEvaluateRequest(
    val blindedPoints: List<String>? = null,
    val oprfVersion: Int? = null,
    val pqcEnvelopeVersion: Int? = null,
    val serverKeyId: String? = null,
    val kemCiphertextBase64: String? = null,
    val encryptedRequestBase64: String? = null
)

@Serializable
data class OprfBatchEvaluateResponse(
    val oprfVersion: Int? = null,
    val enclaveMode: String? = null,
    val contactOprfPublicKeyBase64: String? = null,
    val evaluatedPoints: List<String> = emptyList(),
    val dleqProofCBase64: String? = null,
    val dleqProofSBase64: String? = null,
    val pqcEnvelopeVersion: Int? = null,
    val serverKeyId: String? = null,
    val encryptedResponseBase64: String? = null,
    val message: String? = null
)

@Serializable
data class ContactDiscoveryRequest(
    val lookupHashes: List<String>
)

@Serializable
data class DiscoveredUserDto(
    val accountId: String,
    val username: String,
    val displayName: String
)

@Serializable
data class ContactDiscoveryResponse(
    val matchCount: Int = 0,
    val users: List<DiscoveredUserDto> = emptyList()
)

@Serializable
data class ActiveSessionResponse(
    val sessionId: String,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val deviceType: String? = null,
    val platform: String? = null,
    val ipAddress: String? = null,
    val userAgent: String? = null,
    val lastActiveAt: String? = null,
    val createdAt: String? = null,
    val expiresAt: String? = null,
    val dpopBound: Boolean = false,
    val hardwareBound: Boolean = false,
    val isCurrent: Boolean = false,
    val absoluteExpiresAt: String? = null,
    val lastAttestedAt: String? = null,
    val lastCountryCode: String? = null,
    val riskAlertReason: String? = null,
    val riskAlertAt: String? = null
)

@Serializable
data class PanicLockRequest(
    val identifier: String? = null,
    val recoveryPin: String? = null,
    val reason: String = "USER_INITIATED_PANIC_LOCK",
    val challengeId: String? = null,
    val pqcSignature: String? = null,
    val playIntegrityToken: String? = null
)

@Serializable
data class EmergencyLockoutRequest(
    val identifier: String,
    val accountId: String? = null,
    val username: String? = null,
    val pin: String,
    val wipeAllDevices: Boolean = false,
    val playIntegrityToken: String? = null
)

@Serializable
data class EmergencyLockoutResponse(
    val status: String? = null,
    val accountId: String? = null,
    val username: String? = null,
    val isPanicLocked: Boolean = false,
    val wipeAllDevices: Boolean = false,
    val wipedDevicesCount: Int = 0,
    val message: String? = null,
    val unlockInstructions: String? = null
)

@Serializable
data class RemoteWipeRequest(
    val identifier: String? = null,
    val recoveryPin: String? = null,
    val targetDeviceId: String? = null,
    val reason: String = "USER_INITIATED_EMERGENCY_WIPE",
    val challengeId: String? = null,
    val pqcSignature: String? = null,
    val playIntegrityToken: String? = null
)
@Serializable
data class UserProfileResponse(
    val accountId: String,
    val username: String,
    val displayName: String,
    val status: String,
    val contactType: String? = null,
    val maskedContact: String? = null,
    val maskedRecoveryEmail: String? = null,
    val createdAt: String? = null,
    val deadManInactivityHours: Int? = 168,
    val avatarBlobId: String? = null,
    val avatarVersion: Long = 0L,
    val avatarVisibility: String = "CONTACTS_ONLY",
    val simBindingAction: String? = null,
    val phoneDiscoveryEnabled: Boolean = false,
    val chatPinSet: Boolean = false,
    val chatPinRequired: Boolean = true,
    val qrInviteToken: String? = null,
    val qrAutoExpireHours: Int = 0,
    val qrExpiresAt: String? = null
)

@Serializable
data class UpdatePrivacyDiscoveryRequest(
    val phoneDiscoveryEnabled: Boolean? = null,
    val chatPinRequired: Boolean? = null
)

@Serializable
data class SetChatPinRequest(
    val oldPin: String? = null,
    val newPin: String
)

@Serializable
data class ResetQrInviteRequest(
    val resetToken: Boolean? = true,
    val autoExpireHours: Int? = null
)

@Serializable
data class AuthorizeChatPinRequest(
    val targetIdentifier: String? = null,
    val qrToken: String? = null,
    val pin: String? = null
)

@Serializable
data class UpdateAvatarRequest(
    val avatarBlobId: String? = null,
    val avatarVersion: Long,
    val avatarVisibility: String
)

@Serializable
data class AvatarLookupResponse(
    val accountId: String,
    val avatarBlobId: String? = null,
    val avatarVersion: Long = 0L,
    val avatarVisibility: String = "CONTACTS_ONLY",
    val avatarUpdatedAt: String? = null
)

@Serializable
data class PeerProfileResponse(
    val accountId: String,
    val username: String,
    val displayName: String,
    val status: String,
    val isBlocked: Boolean = false,
    val avatarBlobId: String? = null,
    val avatarVersion: Long = 0L,
    val avatarVisibility: String = "CONTACTS_ONLY",
    val avatarUpdatedAt: String? = null,
    val pinRequired: Boolean = false,
    val pinNotConfigured: Boolean = false,
    val isAuthorized: Boolean = true,
    val pinAttemptsRemaining: Int? = null,
    val pinCooldownSeconds: Long? = null
)

@Serializable
data class BlockedUserResponse(
    val accountId: String,
    val username: String,
    val displayName: String,
    val blockedAt: String
)

@Serializable
data class UnblockUserResponse(
    val status: String,
    val accountId: String
)

@Serializable
data class UpdateProfileRequest(
    val displayName: String
)

@Serializable
data class SendRecoveryEmailRequest(
    val email: String
)

@Serializable
data class SendRecoveryEmailResponse(
    val challengeId: String,
    val message: String
)

@Serializable
data class ConfirmRecoveryEmailRequest(
    val challengeId: String,
    val otp: String
)

@Serializable
data class VerifySovereignPinRequest(
    val recoveryPin: String? = null
)

@Serializable
data class VerifySovereignPinResponse(
    val verified: Boolean = false,
    val hasRecoveryPin: Boolean = true
)

@Serializable
data class VerifyContactMigrationPinRequest(
    val recoveryPin: String
)

@Serializable
data class NumberChangePermitResponse(
    val permitToken: String = "",
    val expiresInSeconds: Long = 600L,
    val maskedCurrentNumber: String? = null
)

@Serializable
data class ChangeContactRequest(
    val verificationToken: String,
    val permitToken: String? = null,
    val simBinding: SimAttestationPayload? = null
)

@Serializable
data class WatchdogPolicyRequest(
    val deadManInactivityHours: Int
)

@Serializable
data class WatchdogPolicyResponse(
    val status: String? = null,
    val deadManInactivityHours: Int? = null,
    val message: String? = null
)

@Serializable
data class DeactivateAccountResponse(
    val status: String? = null,
    val message: String? = null,
    val purgeScheduledAt: String? = null
)

@Serializable
data class SendLoginOtpResponse(
    val challengeId: String? = null,
    val contactType: String? = null,
    val maskedContact: String? = null,
    val expiresInSeconds: Int? = 300,
    val accountStatus: String? = null,
    val message: String? = null,
    val error: String? = null
)

@Serializable
data class VerifyLoginOtpResponse(
    val status: String? = null,
    val message: String? = null,
    val loginToken: String? = null,
    val tokenType: String? = "Bearer",
    val expiresInSeconds: Int? = 600,
    val error: String? = null
)

@Serializable
data class EmergencyTokenActionResponse(
    val status: String = "",
    val message: String = "",
    val unlockInstructions: String? = null
)

@Serializable
data class LoginRequest(
    val loginToken: String? = null,
    val token: String? = null,
    val phoneNumber: String? = null,
    val contact: String? = null,
    val code: String? = null,
    val otp: String? = null,
    val recoveryPin: String? = null,
    val pin: String? = null,
    val simBinding: SimAttestationPayload? = null,
    val attestationCertificateChain: List<String>? = null,
    val attestationNonce: String? = null,
    val playIntegrityToken: String? = null
)

@Serializable
data class SignedBridgeManifestResponse(
    val manifestVersion: Int = 1,
    val issuedAt: String = "",
    val expiresAt: String = "",
    val originHost: String = "",
    val frontingHosts: List<String> = emptyList(),
    val bridgeUrls: List<String> = emptyList(),
    val dohEndpoints: List<String> = emptyList(),
    val spkiPins: List<String> = emptyList(),
    val signatureBase64: String = ""
)

@Serializable
data class JwkKeyEntry(
    val kty: String = "",
    val crv: String? = null,
    val use: String? = null,
    val alg: String? = null,
    val kid: String? = null,
    val n: String? = null,
    val e: String? = null,
    val x: String? = null
)

@Serializable
data class JwksResponse(
    val keys: List<JwkKeyEntry> = emptyList()
)

@Serializable
data class RegisterPushTokenRequest(
    val deviceId: String,
    val platform: String = "ANDROID",
    val pushToken: String,
    val rotateWakeupToken: Boolean? = null
)

@Serializable
data class PushTokenStatusResponse(
    val status: String = "",
    val message: String = "",
    val wakeupToken: String = ""
)

@Serializable
data class NotificationEventDto(
    val eventType: String = "",
    val accountId: String? = null,
    val targetSessionId: String? = null,
    val title: String? = null,
    val message: String? = null,
    val timestamp: String? = null,
    val status: String? = null,
    val callId: String? = null,
    val sealedInvite: String? = null,
    val mode: String? = null,
    val isVideo: String? = null,
    val reason: String? = null,
    val calleeProof: String? = null,
    val wakeupToken: String? = null,
    val groupId: String? = null
)

@Serializable
data class BlindedVoucherRequest(
    val blindedMessage: String
)

@Serializable
data class BlindedVoucherResponse(
    val blindedSignature: String,
    val keyId: String = "",
    val maxBytes: Long = 104_857_600L,
    val maxChunks: Int = 200
)

@Serializable
data class SealedSenderCertificateResponse(
    val certificateVersion: Int = 1,
    val senderAccountId: String = "",
    val senderDeviceId: String = "",
    val senderIdentityKeyBase64: String = "",
    val issuedAt: String = "",
    val expiresAt: String = "",
    val keyId: String = "",
    val signatureBase64: String = "",
    val certificateTokenBase64: String = ""
)

@Serializable
data class WitnessSignatureRequest(
    val epochId: Long,
    val witnessId: String,
    val signatureBase64: String
)

@Serializable
data class SimAttestationPayload(
    val simFingerprintHash: String? = null,
    val carrierSignatureHash: String? = null,
    val carrierMccMnc: String? = null,
    val carrierName: String? = null,
    val countryIso: String? = null,
    val slotCount: Int? = null,
    val isEsim: Boolean? = null,
    val simState: String? = null,
    val simPresent: Boolean? = null,
    val recoveryPin: String? = null,
    val strictSwapLock: Boolean? = null,
    val msisdnHash: String? = null,
    val slotFingerprintHashes: List<String> = emptyList(),
    val slotMsisdnHashes: List<String> = emptyList()
)

@Serializable
data class SimBindingPolicyRequest(
    val strictSwapLock: Boolean
)

@Serializable
data class SimSecurityEventResponse(
    val eventType: String = "",
    val deviceId: String? = null,
    val expectedHashPrefix: String? = null,
    val observedHashPrefix: String? = null,
    val carrierMccMnc: String? = null,
    val carrierName: String? = null,
    val details: String? = null,
    val createdAt: String? = null
)

@Serializable
data class SimBindingStatusResponse(
    val status: String = "UNBOUND",
    val isBound: Boolean = false,
    val strictSwapLock: Boolean = true,
    val boundDeviceId: String? = null,
    val boundHashPrefix: String? = null,
    val carrierMccMnc: String? = null,
    val carrierName: String? = null,
    val countryIso: String? = null,
    val slotCount: Int = 0,
    val isEsim: Boolean = false,
    val boundAt: String? = null,
    val lastVerifiedAt: String? = null,
    val swapDetectedAt: String? = null,
    val swapDetectedDeviceId: String? = null,
    val swapDetectedMccMnc: String? = null,
    val recentEvents: List<SimSecurityEventResponse> = emptyList()
)

@Serializable
data class ApproveCompanionLinkRequest(
    val linkId: String,
    val challengeHashBase64: String,
    val companionDeviceId: String,
    val companionPlatform: String,
    val companionDeviceName: String? = null,
    val wrappedProvisioningBundleBase64: String,
    val companionSigKeyHashBase64: String? = null,
    val primaryEd25519PublicKeyBase64: String? = null,
    val primaryMldsaPublicKeyBase64: String? = null
)

@Serializable
data class ApproveCompanionLinkResponse(
    val status: String = "",
    val linkId: String = "",
    val companionDeviceId: String = "",
    val companionPlatform: String = "",
    val expiresAt: String? = null
)

@Serializable
data class CompleteCompanionLinkRequest(
    val linkId: String,
    val pairingSecretBase64: String,
    val companionEd25519PublicKeyBase64: String? = null,
    val companionMldsaPublicKeyBase64: String? = null
)

@Serializable
data class CompanionLinkCompleteResponse(
    val session: AuthSessionResponse,
    val wrappedProvisioningBundleBase64: String,
    val approvedByDeviceId: String = "",
    val approvedAt: String? = null,
    val primaryEd25519PublicKeyBase64: String? = null,
    val primaryMldsaPublicKeyBase64: String? = null
)

@Serializable
data class DeviceSyncPushRequest(
    val targetDeviceId: String? = null,
    val envelopeType: String,
    val syncEpoch: Long,
    val encryptedPayloadBase64: String,
    val formatVersion: Int? = null,
    val payloadSha3512: String? = null
)

@Serializable
data class DeviceSyncEnvelopeResponse(
    val envelopeId: String,
    val senderDeviceId: String,
    val targetDeviceId: String? = null,
    val envelopeType: String,
    val syncEpoch: Long,
    val serverSeq: Long = 0L,
    val encryptedPayloadBase64: String,
    val payloadSha256: String = "",
    val createdAt: String? = null,
    val expiresAt: String? = null,
    val formatVersion: Int = 1,
    val payloadSha3512: String? = null,
    val signatureVerified: Boolean = false,
    val senderDeviceRole: String? = null,
    val senderEd25519PublicKeyBase64: String? = null,
    val senderMldsaPublicKeyBase64: String? = null
)

@Serializable
data class DeviceSyncAckRequest(
    val envelopeIds: List<String>
)

@Serializable
data class DeviceSyncAckResponse(
    val status: String = "",
    val deletedCount: Int = 0
)

@Serializable
data class QuickReauthEnrollRequest(
    val pqcPublicKeyBase64: String
)

@Serializable
data class QuickLoginRequest(
    val identifier: String,
    val challengeId: String,
    val pqcSignature: String,
    val challengeNonce: String? = null,
    val hardwareAttestationStatement: String? = null,
    val attestationCertificateChain: List<String>? = null,
    val playIntegrityToken: String? = null,
    val simBinding: SimAttestationPayload? = null
)