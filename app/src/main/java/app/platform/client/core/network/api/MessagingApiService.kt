package app.platform.client.core.network.api

import kotlinx.serialization.Serializable
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.*


interface MessagingApiService {

   
    // 1. Proof-of-Work Challenge (Anti-Spam / DDoS Prevention)
    
    @GET("/api/v1/messages/pow/challenge")
    suspend fun getPowChallenge(): Response<MessagingPowChallengeResponse>

   
    // 2. Anonymous Sealed-Sender 4KB Envelope Deposit
 

    @POST("/api/v1/messages/deposit")
    suspend fun depositEnvelope(
        @Header("X-PoW-Challenge-Id") challengeId: String? = null,
        @Header("X-PoW-Nonce") nonce: String? = null,
        @Body request: DepositEnvelopeRequest
    ): Response<DepositEnvelopeResponse>

    
    // 3. Blind Mailbox Rendezvous Polling
    
    @GET("/api/v1/messages/poll/{mailboxIdHex}")
    suspend fun pollMailbox(
        @Path("mailboxIdHex") mailboxIdHex: String
    ): Response<PollEnvelopeResponse>

 
    // 4. Pop-and-Shred Delivery Acknowledgment (Instant Server Zeroization)
    @POST("/api/v1/messages/ack/{frameId}")
    suspend fun acknowledgeDelivery(
        @Path("frameId") frameId: String
    ): Response<Map<String, String>>

    @POST("/api/v1/messages/ack/{frameId}")
    suspend fun popAndShredDeliveryAck(
        @Path("frameId") frameId: String
    ): Response<Map<String, String>>

    // 5. Sovereign Push Engine (Batch Blind Sync)
 
    @POST("/api/v1/messages/sync/batch")
    suspend fun batchSync(
        @Body request: BatchSyncRequest
    ): Response<BatchSyncResponse>

    @POST("/api/v1/messages/wakeup/subscribe")
    suspend fun subscribeMailboxWakeups(
        @Body request: WakeupSubscriptionRequest
    ): Response<WakeupSubscriptionResponse>


    // 6. Delivery Receipts & Plausible Deniability
 
    @POST("/api/v1/receipts")
    suspend fun submitDeliveryReceipt(
        @Body request: DeliveryReceiptRequest
    ): Response<DeliveryReceiptResponse>

    @GET("/api/v1/receipts/mac-keys/{mailboxHex}")
    suspend fun getDisclosedMacKeys(
        @Path("mailboxHex") mailboxHex: String
    ): Response<List<DisclosedMacKeyDto>>

    //now the Endpoints for the Media
    @POST("/api/v1/media/ticket/issue")
    suspend fun issueMediaTicket(
        @Body request: IssueMediaTicketRequest): Response<MediaTicketResponse>

    @GET("/api/v1/media/ticket/verify/{ticketId}")
    suspend fun verifyMediaTicket(
        @Path("ticketId") ticketId: String,
        @Query("token") token: String,
        @Query("isUpload") isUpload: Boolean = false
    ): Response<VerifyMediaTicketResponse>

    @POST("/api/v1/media/ticket/consume/{ticketId}")
    suspend fun consumeMediaTicket(
        @Path("ticketId") ticketId: String,
        @Query("downloadToken") downloadToken: String
    ): Response<Map<String, String>>

    @GET("/api/v1/onion/key")
    suspend fun getRelayNodePublicKey(): Response<SphinxNodeKeyResponse>

    @GET("/api/v1/onion/peers")
    suspend fun getRelayPeers(): Response<SphinxRelayPeersResponse>

    @POST("/api/v1/onion/relay")
    suspend fun relayOnionPacket(
    @Body request: SphinxRelayRequest
    ): Response<SphinxRelayExecutionResponse>

    @Streaming
    @POST("/api/v1/onion/file-tunnel")
    suspend fun relayFileTunnel(
        @Body tunnelPacket: RequestBody
    ): Response<ResponseBody>
}

// =============================================================================
// DTOs for Messaging Service
// =============================================================================

@Serializable
data class MessagingPowChallengeResponse(
    val challengeId: String,
    val challenge: String,
    val difficulty: Int,
    val requiredPrefix: String,
    val ttlSeconds: Long,
    val instructions: String? = null
)

@Serializable
data class DepositEnvelopeRequest(
    val blindedMailboxIdHex: String,
    val targetDeviceId: String,
    val encryptedFrameBase64: String,
    val frameSequence: Long,
    val deliveryCertificateBase64: String? = null
)

@Serializable
data class DepositEnvelopeResponse(
    val status: String,
    val frameId: String,
    val expiresAt: String? = null,
    val message: String
)

@Serializable
data class PollEnvelopeResponse(
    val blindedMailboxIdHex: String,
    val totalFrames: Int,
    val frames: List<TransitFrameDto> = emptyList()
)

@Serializable
data class TransitFrameDto(
    val frameId: String,
    val frameSequence: Long,
    val encryptedFrameBase64: String,
    val expiresAt: String? = null,
    val createdAt: String? = null
)

@Serializable
data class BatchSyncRequest(
    val blindedMailboxHashes: List<String>
)

@Serializable
data class BatchSyncResponse(
    val timestamp: Long = 0L,
    val totalMailboxesQueried: Int,
    val activeMailboxesCount: Int,
    val mailboxStatuses: Map<String, MailboxSyncStatus> = emptyMap()
)

@Serializable
data class WakeupSubscriptionRequest(
    val wakeupToken: String,
    val blindedMailboxHashes: List<String>
)

@Serializable
data class WakeupSubscriptionResponse(
    val status: String = "",
    val subscribedCount: Int = 0,
    val ttlSeconds: Long = 0L
)

@Serializable
data class MailboxSyncStatus(
    val hasPendingFrames: Boolean,
    val pendingCount: Int,
    val frameIds: List<String> = emptyList()
)

@Serializable
data class DeliveryReceiptRequest(
    val frameId: String,
    val sequenceNumber: Long,
    val status: String, // "SENT", "ROUTED", "DELIVERED", "READ"
    val recipientDeviceId: String? = null,
    val originalSenderDeviceId: String? = null,
    val blindedMailboxIdHex: String? = null,
    val disclosedMacKeyBase64: String? = null
)

@Serializable
data class DeliveryReceiptResponse(
    val status: String,
    val frameId: String,
    val receiptStatus: String,
    val forwardedToSender: Boolean,
    val processedAt: String? = null
)

@Serializable
data class DisclosedMacKeyDto(
    val sequenceNumber: Long,
    val disclosedMacKeyBase64: String,
    val disclosedAt: String? = null
)
@Serializable
data class IssueMediaTicketRequest(
    val blindedCiphertextHashHex: String,
    val fileSizeBytes: Long,
    val mimeType: String,
    val ttlMinutes: Int = 15
)
@Serializable
data class MediaTicketResponse(
    val ticketId: String,
    val blindedCiphertextHashHex: String,
    val uploadToken: String,
    val downloadToken: String,
    val mediaRelayUploadUrl: String,
    val mediaRelayDownloadUrl: String,
    val maxSizeBytes: Long,
    val expiresAt: String? = null,
    val status: String
)

@Serializable
data class VerifyMediaTicketResponse(
    val ticketId: String,
    val blindedCiphertextHashHex: String? = null,
    val maxSizeBytes: Long = 0,
    val mimeType: String? = null,
    val expiresAt: String? = null,
    val isValid: Boolean = false,
    val isConsumed: Boolean = false,
    val message: String? = null
)

// =============================================================================
// Sphinx Multi-Hop Onion Relay DTOs
// =============================================================================

@Serializable
data class SphinxNodeKeyResponse(
    val algorithm: String = "X25519",
    val relayPublicKey: String,
    val relayAddressHex: String = "",
    val packetSize: String = "4096"
)

@Serializable
data class SphinxRelayRequest(
    val onionPacket: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as SphinxRelayRequest
        return onionPacket.contentEquals(other.onionPacket)
    }

    override fun hashCode(): Int = onionPacket.contentHashCode()
}

@Serializable
data class SphinxRelayExecutionResponse(
    val action: String,
    val targetAddressHex: String,
    val payloadBytesLength: Int,
    val delayMillis: Short = 0,
    val status: String
)

@Serializable
data class SphinxRelayPeerDescriptor(
    val relayAddressHex: String = "",
    val relayPublicKey: String
)

@Serializable
data class SphinxRelayPeersResponse(
    val self: SphinxRelayPeerDescriptor? = null,
    val peers: List<SphinxRelayPeerDescriptor> = emptyList(),
    val fileTunnelEnabled: Boolean = false,
    val maxTunnelBytes: Int = 1_048_576
)
