package app.platform.client.core.call.service

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import java.util.concurrent.ConcurrentHashMap

/**
 * Android Self-Managed [ConnectionService] for Telecom integration.
 *
 * Bridges Lithoq encrypted calls with:
 * - Cellular GSM calls (automatic hold/unhold coordination when native carrier calls arrive)
 * - Bluetooth / Android Auto / vehicle head units
 * - Native system call logs / DND / ringtone arbitration (zero OS call log pollution: self-managed)
 */
class LithoqConnectionService : ConnectionService() {

    companion object {
        private const val PHONE_ACCOUNT_ID = "lithoq_e2ee_self_managed_account"
        private const val EXTRA_CALL_ID = "lithoq_extra_call_id"
        private const val EXTRA_DISPLAY_NAME = "lithoq_extra_display_name"
        private const val EXTRA_IS_VIDEO = "lithoq_extra_is_video"

        private val activeConnections = ConcurrentHashMap<String, LithoqCallConnection>()

        fun getPhoneAccountHandle(context: Context): PhoneAccountHandle {
            val appContext = context.applicationContext
            return PhoneAccountHandle(
                ComponentName(appContext, LithoqConnectionService::class.java),
                PHONE_ACCOUNT_ID
            )
        }

        fun ensurePhoneAccountRegistered(context: Context): Boolean {
            val appContext = context.applicationContext
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                ?: return false
            return try {
                val handle = getPhoneAccountHandle(appContext)
                val capabilities = PhoneAccount.CAPABILITY_SELF_MANAGED or
                    PhoneAccount.CAPABILITY_SUPPORTS_VIDEO_CALLING
                val account = PhoneAccount.builder(handle, "Lithoq")
                    .setCapabilities(capabilities)
                    .addSupportedUriScheme("lithoq")
                    .setShortDescription("Lithoq Encrypted Calls")
                    .build()
                telecom.registerPhoneAccount(account)
                true
            } catch (_: Exception) {
                false
            }
        }

        fun reportOutgoingCall(
            context: Context,
            callId: String,
            displayName: String,
            isVideo: Boolean
        ) {
            val appContext = context.applicationContext
            if (!ensurePhoneAccountRegistered(appContext)) return
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return
            try {
                val handle = getPhoneAccountHandle(appContext)
                val extras = Bundle().apply {
                    putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle)
                    putInt(
                        TelecomManager.EXTRA_START_CALL_WITH_VIDEO_STATE,
                        if (isVideo) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY
                    )
                    putString(EXTRA_CALL_ID, callId)
                    putString(EXTRA_DISPLAY_NAME, displayName)
                    putBoolean(EXTRA_IS_VIDEO, isVideo)
                }
                val address = Uri.fromParts("lithoq", callId, null)
                telecom.placeCall(address, extras)
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }

        fun reportIncomingCall(
            context: Context,
            callId: String,
            displayName: String,
            isVideo: Boolean
        ) {
            val appContext = context.applicationContext
            if (!ensurePhoneAccountRegistered(appContext)) return
            val telecom = appContext.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return
            try {
                val handle = getPhoneAccountHandle(appContext)
                val extras = Bundle().apply {
                    putParcelable(
                        TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                        Uri.fromParts("lithoq", callId, null)
                    )
                    putInt(
                        TelecomManager.EXTRA_INCOMING_VIDEO_STATE,
                        if (isVideo) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY
                    )
                    putString(EXTRA_CALL_ID, callId)
                    putString(EXTRA_DISPLAY_NAME, displayName)
                    putBoolean(EXTRA_IS_VIDEO, isVideo)
                }
                telecom.addNewIncomingCall(handle, extras)
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }

        fun markDialing(callId: String) {
            activeConnections[callId]?.setDialing()
        }

        fun markActive(callId: String) {
            activeConnections[callId]?.setActive()
        }

        fun markEnded(callId: String, disconnectCauseCode: Int = DisconnectCause.LOCAL) {
            val conn = activeConnections.remove(callId) ?: return
            try {
                conn.setDisconnected(DisconnectCause(disconnectCauseCode))
                conn.destroy()
            } catch (_: Exception) {
            }
        }
    }

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val extras = request?.extras ?: Bundle.EMPTY
        val callId = extras.getString(EXTRA_CALL_ID)
            ?: request?.address?.schemeSpecificPart
            ?: "unknown"
        val displayName = extras.getString(EXTRA_DISPLAY_NAME).orEmpty().ifBlank { "Lithoq Call" }
        val isVideo = extras.getBoolean(EXTRA_IS_VIDEO, false)

        return createManagedConnection(callId, displayName, isVideo).apply {
            setInitializing()
            setRinging()
        }
    }

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val extras = request?.extras ?: Bundle.EMPTY
        val callId = extras.getString(EXTRA_CALL_ID)
            ?: request?.address?.schemeSpecificPart
            ?: "unknown"
        val displayName = extras.getString(EXTRA_DISPLAY_NAME).orEmpty().ifBlank { "Lithoq Call" }
        val isVideo = extras.getBoolean(EXTRA_IS_VIDEO, false)

        return createManagedConnection(callId, displayName, isVideo).apply {
            setDialing()
        }
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        val callId = request?.extras?.getString(EXTRA_CALL_ID) ?: return
        CallCoordinator.getInstance(applicationContext).onTelecomUiFallbackRequired(callId)
    }

    override fun onCreateOutgoingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        // CallCoordinator continues cleanly with CallForegroundService + WebRTC audio focus.
    }

    private fun createManagedConnection(
        callId: String,
        displayName: String,
        isVideo: Boolean
    ): LithoqCallConnection {
        val connection = LithoqCallConnection(applicationContext, callId, isVideo).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                connectionProperties = Connection.PROPERTY_SELF_MANAGED
            }
            audioModeIsVoip = true
            connectionCapabilities =
                Connection.CAPABILITY_HOLD or Connection.CAPABILITY_SUPPORT_HOLD or Connection.CAPABILITY_MUTE
            setAddress(Uri.fromParts("lithoq", callId, null), TelecomManager.PRESENTATION_ALLOWED)
            setCallerDisplayName(displayName, TelecomManager.PRESENTATION_ALLOWED)
        }
        activeConnections[callId] = connection
        return connection
    }

    private class LithoqCallConnection(
        private val appContext: Context,
        private val callId: String,
        private val isVideoCall: Boolean
    ) : Connection() {

        override fun onShowIncomingCallUi() {
            CallCoordinator.getInstance(appContext).onTelecomShowIncomingUi(callId)
        }

        override fun onAnswer() {
            onAnswer(if (isVideoCall) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY)
        }

        override fun onAnswer(videoState: Int) {
            val answerWithVideo = VideoProfile.isVideo(videoState)
            CallCoordinator.getInstance(appContext).onTelecomAnswer(callId, answerWithVideo)
            setActive()
        }

        override fun onReject() {
            activeConnections.remove(callId)
            setDisconnected(DisconnectCause(DisconnectCause.REJECTED))
            destroy()
            CallCoordinator.getInstance(appContext).onTelecomReject(callId)
        }

        override fun onDisconnect() {
            activeConnections.remove(callId)
            setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
            destroy()
            CallCoordinator.getInstance(appContext).onTelecomDisconnect(callId, "Disconnected")
        }

        override fun onAbort() {
            activeConnections.remove(callId)
            setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
            destroy()
            CallCoordinator.getInstance(appContext).onTelecomDisconnect(callId, "Aborted")
        }

        override fun onHold() {
            setOnHold()
            CallCoordinator.getInstance(appContext).onTelecomHoldChanged(callId, onHold = true)
        }

        override fun onUnhold() {
            setActive()
            CallCoordinator.getInstance(appContext).onTelecomHoldChanged(callId, onHold = false)
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onCallAudioStateChanged(state: CallAudioState?) {
            if (state != null) {
                CallCoordinator.getInstance(appContext).onTelecomAudioStateChanged(callId, state)
            }
        }
    }
}
