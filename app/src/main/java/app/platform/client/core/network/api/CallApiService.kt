package app.platform.client.core.network.api

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.POST
import retrofit2.http.Query

/**
 * Retrofit contract for Sovereign Zero-Persistence Call Signaling Service (:8084).
 *
 * Dual-mode compatible:
 * - Use [NetworkModule.getCallApiService] for Option B (JWT+DPoP account fan-out).
 * - Use [NetworkModule.getAnonymousCallApiService] for Option A (blind voucher/PoW + X-Call-Capability).
 */
interface CallApiService {

    companion object {
        const val HEADER_BLIND_VOUCHER = "X-Blind-Voucher"
        const val HEADER_CALL_CAPABILITY = "X-Call-Capability"
        const val HEADER_CALLEE_PROOF = "X-Callee-Proof"
    }

    @GET("/api/v1/calls/capabilities")
    suspend fun getCapabilities(): Response<CallCapabilitiesResponse>

    @GET("/api/v1/calls/ice-servers")
    suspend fun getIceServers(
        @Query("includePublicStun") includePublicStun: Boolean? = null,
        @Header(HEADER_BLIND_VOUCHER) blindVoucher: String? = null
    ): Response<IceServerResponse>

    @POST("/api/v1/calls/initiate")
    suspend fun initiateCall(
        @Body request: InitiateCallRequest,
        @Header(HEADER_BLIND_VOUCHER) blindVoucher: String? = null
    ): Response<InitiateCallResponse>

    @POST("/api/v1/calls/{callId}/accept")
    suspend fun acceptCall(
        @Path("callId") callId: String,
        @Body request: CallActionRequest = CallActionRequest(),
        @Header(HEADER_CALLEE_PROOF) calleeProof: String? = null
    ): Response<CallActionResponse>

    @POST("/api/v1/calls/{callId}/cancel")
    suspend fun cancelCall(
        @Path("callId") callId: String,
        @Body request: CallActionRequest = CallActionRequest(),
        @Header(HEADER_CALL_CAPABILITY) callerCapabilityToken: String? = null
    ): Response<CallActionResponse>

    @POST("/api/v1/calls/{callId}/reject")
    suspend fun rejectCall(
        @Path("callId") callId: String,
        @Body request: CallActionRequest = CallActionRequest(),
        @Header(HEADER_CALLEE_PROOF) calleeProof: String? = null
    ): Response<CallActionResponse>

    @POST("/api/v1/calls/{callId}/hangup")
    suspend fun hangupCall(
        @Path("callId") callId: String,
        @Body request: CallActionRequest = CallActionRequest(),
        @Header(HEADER_CALL_CAPABILITY) callerCapabilityToken: String? = null,
        @Header(HEADER_CALLEE_PROOF) calleeProof: String? = null
    ): Response<CallActionResponse>

    @POST("/api/v1/calls/{callId}/join")
    suspend fun joinGroupCall(
        @Path("callId") callId: String,
        @Body request: CallActionRequest = CallActionRequest(),
        @Header(HEADER_CALLEE_PROOF) calleeProof: String? = null
    ): Response<GroupCallJoinResponse>

    @POST("/api/v1/calls/{callId}/leave")
    suspend fun leaveGroupCall(
        @Path("callId") callId: String,
        @Query("slot") slot: String? = null,
        @Query("endForAll") endForAll: Boolean = false,
        @Body request: CallActionRequest = CallActionRequest(),
        @Header(HEADER_CALL_CAPABILITY) callerCapabilityToken: String? = null,
        @Header(HEADER_CALLEE_PROOF) calleeProof: String? = null
    ): Response<GroupCallLeaveResponse>

    @POST("/api/v1/calls/{callId}/kick")
    suspend fun kickGroupParticipant(
        @Path("callId") callId: String,
        @Query("slot") targetSlot: String,
        @Body request: CallActionRequest = CallActionRequest(),
        @Header(HEADER_CALL_CAPABILITY) callerCapabilityToken: String? = null
    ): Response<GroupCallLeaveResponse>
}
