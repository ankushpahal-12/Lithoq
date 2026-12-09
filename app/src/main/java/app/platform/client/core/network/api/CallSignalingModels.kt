package app.platform.client.core.network.api

import kotlinx.serialization.Serializable

/**
 * Dual-mode + Group SFU/TreeKEM call initiation payload matching call-service (:8084) InitiateCallRequest.java:
 * - Option A (Zero-Knowledge Blind Call Tokens): wakeupTokens ('wk_...') + optional calleeAuthDigest
 * - Option B (Authenticated Multi-Device Fan-Out): targetAccountId (JWT+DPoP callers only)
 * - Phase 2 Group SFU + TreeKEM: groupCall = true, groupId, participantAccountIds, maxParticipants
 */
@Serializable
data class InitiateCallRequest(
    val wakeupTokens: List<String>? = null,
    val targetAccountId: String? = null,
    val sealedInvite: String? = null,
    val calleeAuthDigest: String? = null,
    val video: Boolean = false,
    val callerDeviceId: String? = null,
    val groupCall: Boolean? = null,
    val groupId: String? = null,
    val participantAccountIds: List<String>? = null,
    val maxParticipants: Int? = null
)

@Serializable
data class InitiateCallResponse(
    val callId: String,
    val mode: String,
    val callerCapabilityToken: String? = null,
    val ringTtlSeconds: Long,
    val expiresAtEpochMs: Long,
    val participantSlot: String? = null,
    val treekemEpoch: Long = 0L,
    val mediaTopology: String = "P2P_SFRAME",
    val sfuUrl: String? = null,
    val sfuRoomToken: String? = null
)

@Serializable
data class GroupCallJoinResponse(
    val callId: String,
    val mode: String = "GROUP_SFU_TREEKEM",
    val participantSlot: String,
    val activeSlots: List<String> = emptyList(),
    val treekemEpoch: Long = 1L,
    val mediaTopology: String = "MESH_SFRAME_TREEKEM",
    val sfuUrl: String? = null,
    val sfuRoomToken: String? = null,
    val ringTtlSeconds: Long = 60L,
    val expiresAtEpochMs: Long = 0L
)

@Serializable
data class GroupCallLeaveResponse(
    val callId: String = "",
    val state: String = "",
    val nextEpoch: Long = 0L,
    val remainingSlots: List<String> = emptyList()
)

@Serializable
data class IceServerResponse(
    val iceServers: List<IceServerEntry> = emptyList(),
    val ttlSeconds: Long = 0L,
    val expiresAtEpochSeconds: Long = 0L,
    val defaultIceTransportPolicy: String = "RELAY",
    val publicStunIncluded: Boolean = false,
    val recommendation: String? = null
)

@Serializable
data class IceServerEntry(
    val urls: List<String> = emptyList(),
    val username: String = "",
    val credential: String = "",
    val serverType: String = "TURN_TLS"
)

@Serializable
data class CallActionRequest(
    val deviceId: String? = null,
    val reason: String? = null,
    val calleeProof: String? = null,
    val callerCapabilityToken: String? = null
)

@Serializable
data class CallActionResponse(
    val callId: String = "",
    val mode: String? = null,
    val state: String = ""
)

/**
 * Encrypted WebSocket signaling envelope matching (:8084) SignalingEnvelope.java.
 * Supports optional `targetSlot` (targeted TreeKEM welcome / per-peer signaling) and `epoch`.
 */
@Serializable
data class SignalingEnvelope(
    val callId: String,
    val messageType: String,
    val paddedCiphertextB64: String? = null,
    val sequence: Long = 0L,
    val senderSlot: String? = null,
    val reason: String? = null,
    val targetSlot: String? = null,
    val epoch: Long? = null
)

@Serializable
data class CallCapabilitiesResponse(
    val service: String = "call-service",
    val port: Int = 8084,
    val modes: List<String> = emptyList(),
    val pqxdhKeyAgreement: Boolean = true,
    val treekemGroupKeySchedule: Boolean = true,
    val sframeMediaEncryption: Boolean = true,
    val sfuEnabled: Boolean = false,
    val turnTlsConfigured: Boolean = false,
    val defaultIceTransportPolicy: String = "RELAY",
    val roomTtlSeconds: Long = 60L,
    val wsSignalingPath: String = "/ws/calls"
)
