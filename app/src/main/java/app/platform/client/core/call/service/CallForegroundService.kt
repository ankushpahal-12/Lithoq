package app.platform.client.core.call.service

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import app.platform.client.MainActivity
import app.platform.client.core.notifications.NotificationActionReceiver
import app.platform.client.core.notifications.SovereignNotificationChannels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service hosting ringing and ongoing active/minimized encrypted calls.
 *
 * Security & Android 14+ FGS type compliance:
 * - Starts with [ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL] during incoming/outgoing ring.
 * - Promotes to microphone (and camera when enabled) only after the user answers and runtime
 *   permissions are confirmed, avoiding Android 14/15/16 SecurityExceptions.
 * - Keeps an ongoing low-noise chronometer notification when the call UI is minimized so tapping
 *   returns directly to [ActiveCallScreen].
 */
class CallForegroundService : Service() {

    companion object {
        private const val ACTION_SYNC_CALL_STATE = "app.platform.client.call.SYNC_FOREGROUND"
        private const val ACTION_STOP_CALL_SERVICE = "app.platform.client.call.STOP_FOREGROUND"

        private const val INCOMING_ACTIVITY_CLASS = "app.platform.client.ui.screens.call.IncomingCallActivity"

        fun startOrUpdate(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, CallForegroundService::class.java).apply {
                action = ACTION_SYNC_CALL_STATE
            }
            try {
                ContextCompat.startForegroundService(appContext, intent)
            } catch (_: Exception) {
                try {
                    appContext.startService(intent)
                } catch (_: Exception) {
                }
            }
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            try {
                appContext.stopService(Intent(appContext, CallForegroundService::class.java))
            } catch (_: Exception) {
            }
            SovereignNotificationChannels.cancelActiveCallNotification(appContext)
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        observeCallSessionState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val state = CallCoordinator.getInstance(applicationContext).sessionState.value
        val shouldStop = intent?.action == ACTION_STOP_CALL_SERVICE ||
            state.phase == CallPhase.IDLE ||
            state.phase == CallPhase.ENDED

        // Android 12+ requires startForeground() even if shutting down immediately after startForegroundService().
        publishForegroundNotification(state)

        if (shouldStop) {
            observerJob?.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            SovereignNotificationChannels.cancelActiveCallNotification(applicationContext)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        observeCallSessionState()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        observerJob?.cancel()
        serviceScope.cancel()
        SovereignNotificationChannels.cancelActiveCallNotification(applicationContext)
        super.onDestroy()
    }

    private fun observeCallSessionState() {
        if (observerJob?.isActive == true) return
        val coordinator = CallCoordinator.getInstance(applicationContext)
        observerJob = serviceScope.launch {
            coordinator.sessionState
                .map { state ->
                    ForegroundRenderSnapshot(
                        callId = state.callId,
                        phase = state.phase,
                        peerDisplayName = state.peerDisplayName,
                        isVideo = state.isVideo,
                        isLocalVideoEnabled = state.isLocalVideoEnabled,
                        connectedAtEpochMs = state.connectedAtEpochMs,
                        isMinimized = state.isMinimized
                    )
                }
                .distinctUntilChanged()
                .collect {
                    val fullState = coordinator.sessionState.value
                    if (fullState.phase == CallPhase.IDLE || fullState.phase == CallPhase.ENDED) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        SovereignNotificationChannels.cancelActiveCallNotification(applicationContext)
                        stopSelf()
                    } else {
                        publishForegroundNotification(fullState)
                    }
                }
        }
    }

    private fun publishForegroundNotification(state: CallSessionState) {
        val notification = buildNotificationForState(state)
        val fgTypes = resolveForegroundServiceTypes(state)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(SovereignNotificationChannels.NOTIFICATION_ID_ACTIVE_CALL, notification, fgTypes)
            } else {
                startForeground(SovereignNotificationChannels.NOTIFICATION_ID_ACTIVE_CALL, notification)
            }
        } catch (_: SecurityException) {
            // Fallback strictly to phoneCall FGS type if camera/mic runtime check changed asynchronously.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        SovereignNotificationChannels.NOTIFICATION_ID_ACTIVE_CALL,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                    )
                } else {
                    startForeground(SovereignNotificationChannels.NOTIFICATION_ID_ACTIVE_CALL, notification)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun buildNotificationForState(state: CallSessionState): Notification {
        val callId = state.callId.ifBlank { "pending" }
        val isIncomingRinging = state.phase == CallPhase.INCOMING_RINGING
        val isOutgoingRinging = state.phase == CallPhase.OUTGOING_RINGING

        val fullScreenPendingIntent = if (isIncomingRinging) {
            buildIncomingFullScreenPendingIntent(callId)
        } else {
            null
        }
        val returnPendingIntent = SovereignNotificationChannels.buildCallReturnPendingIntent(applicationContext, callId)

        return SovereignNotificationChannels.buildCallNotification(
            context = applicationContext,
            spec = SovereignNotificationChannels.CallNotificationUiSpec(
                callId = callId,
                peerDisplayName = state.peerDisplayName,
                isIncomingRinging = isIncomingRinging,
                isOutgoingRinging = isOutgoingRinging,
                isVideo = state.isVideo,
                connectedAtEpochMs = state.connectedAtEpochMs,
                fullScreenIntent = fullScreenPendingIntent,
                returnToCallIntent = returnPendingIntent
            )
        )
    }

    private fun buildIncomingFullScreenPendingIntent(callId: String): PendingIntent {
        val targetActivityClass: Class<*> = try {
            val loaded = Class.forName(INCOMING_ACTIVITY_CLASS)
            if (Activity::class.java.isAssignableFrom(loaded)) loaded else MainActivity::class.java
        } catch (_: ClassNotFoundException) {
            MainActivity::class.java
        }

        val fullScreenIntent = Intent(applicationContext, targetActivityClass).apply {
            action = NotificationActionReceiver.ACTION_CALL_RETURN
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION
            putExtra(SovereignNotificationChannels.EXTRA_OPEN_ACTIVE_CALL, true)
            putExtra(SovereignNotificationChannels.EXTRA_CALL_ID, callId)
        }
        return PendingIntent.getActivity(
            applicationContext,
            SovereignNotificationChannels.NOTIFICATION_ID_ACTIVE_CALL + 10,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun resolveForegroundServiceTypes(state: CallSessionState): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return 0
        }
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        val mediaStarted = state.phase == CallPhase.CONNECTING ||
            state.phase == CallPhase.ACTIVE ||
            state.phase == CallPhase.RECONNECTING ||
            (state.phase == CallPhase.OUTGOING_RINGING && state.direction == CallDirection.OUTGOING)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mediaStarted) {
            val hasMic = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            val hasCamera = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (hasCamera && state.isVideo && state.isLocalVideoEnabled) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
        }
        return types
    }

    private data class ForegroundRenderSnapshot(
        val callId: String,
        val phase: CallPhase,
        val peerDisplayName: String,
        val isVideo: Boolean,
        val isLocalVideoEnabled: Boolean,
        val connectedAtEpochMs: Long?,
        val isMinimized: Boolean
    )
}
