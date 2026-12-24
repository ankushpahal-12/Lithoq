package app.platform.client.core.notifications

import android.content.Context
import android.util.Log
import app.platform.client.core.call.service.BlindCallTokenManager
import app.platform.client.core.call.service.CallPrivacyPreferencesManager
import app.platform.client.core.crypto.prekey.PrekeyReplenishmentManager
import app.platform.client.core.diagnostics.GlobalFaultHandler
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.NotificationEventDto
import app.platform.client.core.network.api.RegisterPushTokenRequest
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.security.sim.SimBindingManager
import app.platform.client.core.security.suicide.SuicideWiper
import app.platform.client.core.session.HardRevokeCause
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.MessageRepository
import app.platform.client.repository.PrekeyRepository
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

data class SessionTerminationSignal(
    val reason: String,
    val wipedStorage: Boolean = false
)

/**
 * Sovereign Notification & Real-Time Wakeup Coordinator.
 *
 * Unifies:
 * - Android 8+ Notification Channels & Zero-Knowledge tray notifications
 * - Push token registration / deactivation (/api/v1/notifications/push-token)
 * - Persistent SSE Real-Time Notification Stream (/api/v1/notifications/stream)
 * - Timed/Indefinite Mute & Master On/Off preferences
 * - Reactive dispatch for SESSION_REVOKED, REMOTE_WIPE, PANIC_LOCK_WIPE, PREKEYS_LOW,
 *   SECURITY_ALERT, and encrypted message wakeups.
 */
object PushNotificationCoordinator {

    private const val TAG = "PushNotifCoordinator"
    private val coordinatorScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob() + GlobalFaultHandler.coroutineExceptionHandler
    )
    private val isObservingSseEvents = AtomicBoolean(false)
    private var sseObserverJob: Job? = null

    @Volatile
    private var activeVisibleConversationId: String? = null

    private val _sessionTerminationSignals =
        MutableSharedFlow<SessionTerminationSignal>(extraBufferCapacity = 8)
    val sessionTerminationSignals: SharedFlow<SessionTerminationSignal> =
        _sessionTerminationSignals.asSharedFlow()

    private val _conversationReadEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val conversationReadEvents: SharedFlow<String> = _conversationReadEvents.asSharedFlow()

    private val _conversationMuteChangedEvents =
        MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 16)
    val conversationMuteChangedEvents: SharedFlow<Pair<String, Boolean>> =
        _conversationMuteChangedEvents.asSharedFlow()

    fun setActiveConversation(context: Context, conversationId: String?) {
        activeVisibleConversationId = conversationId?.takeIf { it.isNotBlank() }
        if (!conversationId.isNullOrBlank()) {
            SovereignNotificationChannels.cancelChatNotification(context.applicationContext, conversationId)
        }
    }

    fun isConversationVisible(conversationId: String?): Boolean {
        return !conversationId.isNullOrBlank() && activeVisibleConversationId == conversationId
    }

    fun notifyConversationMarkedRead(conversationId: String) {
        if (conversationId.isNotBlank()) {
            _conversationReadEvents.tryEmit(conversationId)
        }
    }

    fun notifyChatMuteChanged(conversationId: String, isMuted: Boolean) {
        if (conversationId.isNotBlank()) {
            _conversationMuteChangedEvents.tryEmit(conversationId to isMuted)
        }
    }

    fun onIncomingChatMessage(
        context: Context,
        conversationId: String,
        peerAccountId: String,
        senderDisplayName: String,
        conversationTitle: String,
        messageText: String,
        isGroup: Boolean,
        timestampMs: Long = System.currentTimeMillis(),
        forceHidePreview: Boolean = false,
        mentionsViewer: Boolean = false
    ) {
        val appContext = context.applicationContext
        val posted = SovereignNotificationChannels.postChatMessageNotification(
            context = appContext,
            conversationId = conversationId,
            peerAccountId = peerAccountId,
            senderDisplayName = senderDisplayName,
            conversationTitle = conversationTitle,
            messageText = messageText,
            isGroup = isGroup,
            timestampMs = timestampMs,
            forceHidePreview = forceHidePreview,
            mentionsViewer = mentionsViewer
        )
        if (posted) {
            val prefs = NotificationPreferencesManager.getPreferences(appContext)
            val chatCfg = ChatNotificationSettingsManager.getConfig(appContext, conversationId)
            val copy = SovereignNotificationChannels.resolveMessageNotificationCopy(
                blindWakeupPreviewOnly = prefs.blindWakeupPreviewOnly,
                globalHideContent = prefs.hideMessageContent,
                chatHideContent = chatCfg.hideMessageContent,
                forceHidePreview = forceHidePreview,
                appLockEnabled = app.platform.client.core.security.suicide.DuressSecurityManager.isAppLockEnabled(appContext),
                conversationTitle = conversationTitle,
                senderDisplayName = senderDisplayName,
                isGroup = isGroup,
                messageText = messageText,
                mentionsViewer = mentionsViewer
            )
            SseNotificationStreamClient.recordFeedEntry(
                NotificationFeedEntry(
                    eventType = "CHAT_MESSAGE",
                    title = copy.conversationTitle,
                    summary = if (copy.hidePreview) copy.body else copy.body.take(80),
                    suppressedByMuteOrOff = false
                )
            )
        }
    }

    fun initializeAndSync(context: Context) {
        val appContext = context.applicationContext
        SovereignNotificationChannels.ensureChannels(appContext)
        app.platform.client.repository.CallHistoryRepository.getInstance(appContext).bindToCoordinator()
        ensureSseEventObserver(appContext)

        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        val sessionManager = SessionManager.getInstance(appContext)
        if (!sessionManager.isLoggedIn()) {
            SseNotificationStreamClient.stop(pausedByUser = !prefs.notificationsEnabled)
            return
        }

        if (prefs.notificationsEnabled && prefs.realtimeSseEnabled) {
            SseNotificationStreamClient.start(appContext)
        } else {
            SseNotificationStreamClient.stop(pausedByUser = true)
        }

        coordinatorScope.launch {
            if (prefs.notificationsEnabled) {
                syncPushTokenWithBackend(appContext)
            }
        }
    }

    fun onSessionEstablished(context: Context) {
        initializeAndSync(context)
    }

    fun setNotificationsEnabled(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        val updated = NotificationPreferencesManager.setNotificationsEnabled(appContext, enabled)
        coordinatorScope.launch {
            if (enabled) {
                SovereignNotificationChannels.ensureChannels(appContext)
                if (updated.realtimeSseEnabled) {
                    SseNotificationStreamClient.start(appContext)
                }
                syncPushTokenWithBackend(appContext)
            } else {
                SseNotificationStreamClient.stop(pausedByUser = true)
                deactivatePushTokenWithBackend(appContext)
            }
        }
    }

    fun muteForHours(context: Context, hours: Int) {
        val appContext = context.applicationContext
        NotificationPreferencesManager.muteForHours(appContext, hours)
    }

    fun unmute(context: Context) {
        val appContext = context.applicationContext
        val updated = NotificationPreferencesManager.unmute(appContext)
        if (updated.notificationsEnabled && updated.realtimeSseEnabled) {
            SseNotificationStreamClient.start(appContext)
        }
    }

    fun ensureNotificationsActiveForReminder(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val appContext = context.applicationContext
        val before = NotificationPreferencesManager.getPreferences(appContext)
        val wasDisabled = !before.notificationsEnabled
        val changed = NotificationPreferencesManager.ensureActiveForReminder(appContext, nowMs)
        if (changed) {
            val after = NotificationPreferencesManager.getPreferences(appContext)
            coordinatorScope.launch {
                runCatching { SovereignNotificationChannels.ensureChannels(appContext) }
                if (after.notificationsEnabled && after.realtimeSseEnabled) {
                    runCatching { SseNotificationStreamClient.start(appContext) }
                }
                if (wasDisabled) {
                    runCatching { syncPushTokenWithBackend(appContext) }
                }
            }
        }
        return changed
    }

    fun updatePreferences(
        context: Context,
        transform: (NotificationPreferences) -> NotificationPreferences
    ): NotificationPreferences {
        val appContext = context.applicationContext
        val updated = NotificationPreferencesManager.update(appContext, transform)
        if (updated.notificationsEnabled && updated.realtimeSseEnabled) {
            SseNotificationStreamClient.start(appContext)
        } else {
            SseNotificationStreamClient.stop(pausedByUser = true)
        }
        return updated
    }

    suspend fun syncPushTokenWithBackend(
        context: Context,
        rotateWakeupToken: Boolean = false
    ): Boolean {
        val appContext = context.applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        if (!sessionManager.isLoggedIn()) return false

        if (isDemoSession(appContext)) {
            val demoToken = "lithoq-demo-sse:${sessionManager.getDeviceId()}"
            NotificationPreferencesManager.recordPushTokenSynced(appContext, demoToken)
            return true
        }

        val deviceId = sessionManager.getDeviceId()
        val resolvedToken = resolveFcmTokenOrSovereignFallback(appContext, deviceId)
        return registerResolvedPushToken(appContext, sessionManager, resolvedToken, rotateWakeupToken)
    }

    fun onFcmTokenRefreshed(context: Context, newToken: String) {
        val trimmed = newToken.trim()
        if (trimmed.isEmpty()) return
        val appContext = context.applicationContext
        coordinatorScope.launch {
            val sessionManager = SessionManager.getInstance(appContext)
            if (!sessionManager.isLoggedIn() || isDemoSession(appContext)) {
                return@launch
            }
            registerResolvedPushToken(appContext, sessionManager, trimmed, rotateWakeupToken = false)
        }
    }

    private suspend fun registerResolvedPushToken(
        appContext: Context,
        sessionManager: SessionManager,
        pushToken: String,
        rotateWakeupToken: Boolean = false
    ): Boolean {
        val deviceId = sessionManager.getDeviceId()
        val result = NetworkModule.execute(appContext) { api ->
            api.registerPushToken(
                request = RegisterPushTokenRequest(
                    deviceId = deviceId,
                    platform = "ANDROID",
                    pushToken = pushToken,
                    rotateWakeupToken = if (rotateWakeupToken) true else null
                )
            )
        }
        return when (result) {
            is NetworkResult.Success -> {
                val wakeupToken = result.data.wakeupToken.takeIf { it.isNotBlank() }
                NotificationPreferencesManager.recordPushTokenSynced(appContext, pushToken, wakeupToken)
                CallPrivacyPreferencesManager.recordOwnCallWakeupToken(appContext, wakeupToken)
                syncMailboxWakeups(appContext, wakeupToken)
                coordinatorScope.launch {
                    BlindCallTokenManager.broadcastOwnCallWakeupTokenIfNeeded(
                        context = appContext,
                        explicitWakeupToken = wakeupToken,
                        force = rotateWakeupToken
                    )
                }
                true
            }
            is NetworkResult.Failure -> {
                Log.w(TAG, "Push token registration deferred: ${result.message}")
                false
            }
        }
    }

    suspend fun syncMailboxWakeups(
        context: Context,
        explicitWakeupToken: String? = null
    ): Boolean {
        val appContext = context.applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        if (!sessionManager.isLoggedIn() || isDemoSession(appContext)) {
            return false
        }
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!prefs.notificationsEnabled) {
            return false
        }
        val wakeupToken = explicitWakeupToken?.takeIf { it.isNotBlank() }
            ?: prefs.wakeupAliasToken?.takeIf { it.isNotBlank() }
            ?: return false
        return try {
            MessageRepository().syncMailboxWakeups(appContext, wakeupToken)
        } catch (t: Throwable) {
            Log.d(TAG, "Mailbox wakeup subscription deferred: ${t.message}")
            false
        }
    }

    fun refreshMailboxWakeupsAsync(context: Context) {
        val appContext = context.applicationContext
        coordinatorScope.launch {
            syncMailboxWakeups(appContext)
        }
    }

    suspend fun deactivatePushTokenWithBackend(context: Context) {
        val appContext = context.applicationContext
        val sessionManager = SessionManager.getInstance(appContext)
        if (!sessionManager.isLoggedIn()) {
            NotificationPreferencesManager.clearPushTokenRegistration(appContext)
            return
        }
        if (isDemoSession(appContext)) {
            NotificationPreferencesManager.clearPushTokenRegistration(appContext)
            return
        }
        val deviceId = sessionManager.getDeviceId()
        try {
            NetworkModule.execute(appContext) { api ->
                api.deactivatePushToken(deviceId = deviceId)
            }
        } catch (_: Throwable) {
        } finally {
            NotificationPreferencesManager.clearPushTokenRegistration(appContext)
            CallPrivacyPreferencesManager.clearSessionTokenState(appContext)
        }
    }

    /**
     * Stops SSE streaming and unregisters the active device push token while the JWT is still valid.
     * Call BEFORE clearing SessionManager during explicit logout.
     */
    suspend fun onLogout(context: Context) {
        val appContext = context.applicationContext
        SseNotificationStreamClient.stop(pausedByUser = false)
        deactivatePushTokenWithBackend(appContext)
    }

    fun reconnectRealtimeStream(context: Context) {
        val appContext = context.applicationContext
        ensureSseEventObserver(appContext)
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!prefs.notificationsEnabled) {
            return
        }
        SseNotificationStreamClient.restart(appContext)
        coordinatorScope.launch {
            syncPushTokenWithBackend(appContext)
        }
    }

    fun triggerTestNotification(context: Context): String {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!prefs.notificationsEnabled) {
            return "Turn notifications ON to test tray alerts."
        }
        if (!SovereignNotificationChannels.hasPostNotificationsPermission(appContext)) {
            return "Android OS notification permission is not granted yet."
        }
        val posted = SovereignNotificationChannels.postNotification(
            context = appContext,
            title = "Lithoq Sovereign Channel Verified",
            message = if (prefs.blindWakeupPreviewOnly) {
                "Zero-knowledge wakeup notifications are active on this device."
            } else {
                "Real-time SSE & local notification channels verified."
            },
            isSecurityAlert = true,
            ignoreMuteScheduleForTest = true
        )
        return if (posted) {
            SseNotificationStreamClient.recordFeedEntry(
                NotificationFeedEntry(
                    eventType = "LOCAL_TEST",
                    title = "Notification Channel Verified",
                    summary = "Test alert dispatched safely via SovereignNotificationChannels."
                )
            )
            if (prefs.isMutedNow()) {
                "Test alert sent (mute schedule remains active: ${prefs.formatRemainingMute()})."
            } else {
                "Test alert dispatched."
            }
        } else {
            "Notification could not be posted."
        }
    }

    private fun ensureSseEventObserver(context: Context) {
        if (!isObservingSseEvents.compareAndSet(false, true)) {
            if (sseObserverJob?.isActive == true) return
        }
        val appContext = context.applicationContext
        sseObserverJob = coordinatorScope.launch {
            SseNotificationStreamClient.events.collect { event ->
                handleIncomingEvent(appContext, event)
            }
        }
    }

    suspend fun handleRemoteFcmWakeup(context: Context, data: Map<String, String>) {
        val appContext = context.applicationContext
        SovereignNotificationChannels.ensureChannels(appContext)
        app.platform.client.repository.CallHistoryRepository.getInstance(appContext).bindToCoordinator()

        val sessionManager = SessionManager.getInstance(appContext)
        val rawEventType = data["eventType"]?.trim().orEmpty()
        val eventType = if (rawEventType.isNotEmpty()) rawEventType else "MAILBOX_WAKEUP"
        val normalizedEventType = eventType.uppercase()
        val isSecurityCommand = normalizedEventType in setOf(
            "SESSION_REVOKED",
            "REMOTE_WIPE",
            "PANIC_LOCK_WIPE",
            "SECURITY_ALERT",
            "PREKEYS_LOW",
            "LOW_PREKEYS"
        )
        if (isDemoSession(appContext)) {
            return
        }
        if (!sessionManager.isLoggedIn()) {
            if (sessionManager.isLoggedOutBySimViolation() &&
                normalizedEventType !in setOf("PREKEYS_LOW", "LOW_PREKEYS", "DEVICE_SYNC_AVAILABLE")
            ) {
                SovereignNotificationChannels.postNotification(
                    context = appContext,
                    title = "Lithoq",
                    message = "SIM removed — sign in to view messages",
                    isSecurityAlert = true
                )
            }
            return
        }
        if (!isSecurityCommand && (SimBindingManager.isSessionHardLocked(appContext) ||
                SimBindingManager.isSimMissingOrMismatched(appContext))
        ) {
            Log.w(TAG, "Masking background FCM wakeup because bound SIM is missing or mismatched.")
            SovereignNotificationChannels.postNotification(
                context = appContext,
                title = "Lithoq",
                message = "SIM removed — sign in to view messages",
                isSecurityAlert = true
            )
            return
        }

        val event = NotificationEventDto(
            eventType = eventType,
            accountId = data["accountId"]?.takeIf { it.isNotBlank() },
            targetSessionId = data["targetSessionId"]?.takeIf { it.isNotBlank() },
            title = data["title"]?.takeIf { it.isNotBlank() },
            message = data["message"]?.takeIf { it.isNotBlank() },
            timestamp = data["timestamp"]?.takeIf { it.isNotBlank() },
            status = data["status"]?.takeIf { it.isNotBlank() },
            callId = data["callId"]?.takeIf { it.isNotBlank() },
            sealedInvite = data["sealedInvite"]?.takeIf { it.isNotBlank() },
            mode = data["mode"]?.takeIf { it.isNotBlank() },
            isVideo = data["isVideo"]?.takeIf { it.isNotBlank() },
            reason = data["reason"]?.takeIf { it.isNotBlank() },
            calleeProof = data["calleeProof"]?.takeIf { it.isNotBlank() },
            wakeupToken = data["wakeupToken"]?.takeIf { it.isNotBlank() },
            groupId = data["groupId"]?.takeIf { it.isNotBlank() }
        )
        handleIncomingEvent(appContext, event)
    }

    suspend fun handleIncomingEvent(context: Context, event: NotificationEventDto) {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        val sessionManager = SessionManager.getInstance(appContext)
        val eventType = event.eventType.uppercase()
        val suppressed = !prefs.notificationsEnabled || prefs.isMutedNow()

        when (eventType) {
            "CONNECTED" -> {
                SseNotificationStreamClient.recordFeedEntry(
                    NotificationFeedEntry(
                        eventType = "CONNECTED",
                        title = "Real-Time Stream Ready",
                        summary = event.message ?: "SSE channel established",
                        suppressedByMuteOrOff = false
                    )
                )
            }

            "SESSION_REVOKED" -> {
                val currentSessionId = sessionManager.getSessionId()
                val matchesThisDevice = event.targetSessionId.isNullOrBlank() ||
                    event.targetSessionId.equals(currentSessionId, ignoreCase = true)

                val summaryText = event.message ?: "Device session was revoked from a linked device."
                SseNotificationStreamClient.recordFeedEntry(
                    NotificationFeedEntry(
                        eventType = "SESSION_REVOKED",
                        title = event.title ?: "Session Revoked",
                        summary = summaryText,
                        suppressedByMuteOrOff = suppressed
                    )
                )

                if (matchesThisDevice) {
                    SovereignNotificationChannels.postNotification(
                        context = appContext,
                        title = event.title ?: "Session Revoked",
                        message = summaryText,
                        isSecurityAlert = true
                    )
                    SseNotificationStreamClient.stop(pausedByUser = false)
                    PrekeyRepository.clearWatermarks(appContext)
                    PrekeyReplenishmentManager.onSessionCleared(appContext)
                    sessionManager.clearSessionDueToExpiration(
                        reason = summaryText,
                        isSimViolation = false,
                        cause = HardRevokeCause.REMOTE_REVOCATION,
                        titleOverride = event.title ?: "Device Session Revoked",
                        showNoticeDialog = true
                    )
                    _sessionTerminationSignals.tryEmit(
                        SessionTerminationSignal(
                            reason = summaryText,
                            wipedStorage = false
                        )
                    )
                }
            }

            "REMOTE_WIPE", "PANIC_LOCK_WIPE" -> {
                val currentSessionId = sessionManager.getSessionId()
                val matchesTargetSession = eventType == "PANIC_LOCK_WIPE" ||
                    event.targetSessionId.isNullOrBlank() ||
                    currentSessionId.isNullOrBlank() ||
                    event.targetSessionId.equals(currentSessionId, ignoreCase = true)
                if (!matchesTargetSession) {
                    return
                }
                val summaryText = event.message ?: "Emergency remote wipe / panic lockdown executed."
                SseNotificationStreamClient.recordFeedEntry(
                    NotificationFeedEntry(
                        eventType = eventType,
                        title = event.title ?: "Emergency Lockdown",
                        summary = summaryText,
                        suppressedByMuteOrOff = suppressed
                    )
                )
                SovereignNotificationChannels.postNotification(
                    context = appContext,
                    title = event.title ?: "Emergency Lockdown Executed",
                    message = summaryText,
                    isSecurityAlert = true
                )
                SseNotificationStreamClient.stop(pausedByUser = false)
                SuicideWiper.wipeStorageWithoutExit(appContext)
                PrekeyRepository.clearWatermarks(appContext)
                PrekeyReplenishmentManager.onSessionCleared(appContext)
                sessionManager.clearSessionDueToExpiration(
                    reason = summaryText,
                    isSimViolation = false,
                    cause = if (eventType == "PANIC_LOCK_WIPE") {
                        HardRevokeCause.PANIC_LOCK
                    } else {
                        HardRevokeCause.REMOTE_REVOCATION
                    },
                    titleOverride = event.title ?: "Emergency Wipe Executed",
                    showNoticeDialog = true
                )
                _sessionTerminationSignals.tryEmit(
                    SessionTerminationSignal(
                        reason = summaryText,
                        wipedStorage = true
                    )
                )
            }

            "PREKEYS_LOW", "LOW_PREKEYS" -> {
                // Silent background key pool replenishment — never exposed in Notification UI
                PrekeyReplenishmentManager.onLowPrekeysAlertReceived(appContext)
            }

            "DEVICE_SYNC_AVAILABLE" -> {
                // Silent zero-knowledge multi-device delta pull
                coordinatorScope.launch {
                    try {
                        app.platform.client.core.sync.CompanionDeviceSyncManager.pullAndMergeEncryptedEnvelopes(
                            appContext
                        )
                    } catch (_: Exception) {
                        // Safe no-op; next pull retry will catch up without data loss.
                    }
                }
            }

            "CALL_INCOMING", "CALL_CANCEL", "CALL_REJECT", "ACCEPTED_ELSEWHERE", "CALL_ENDED" -> {
                dispatchCallWakeupEvent(appContext, eventType, event)
            }

            "SECURITY_ALERT" -> {
                val alertTitle = event.title ?: "Sovereign Security Alert"
                val alertMsg = event.message ?: "Security state changed on your account."
                SseNotificationStreamClient.recordFeedEntry(
                    NotificationFeedEntry(
                        eventType = "SECURITY_ALERT",
                        title = alertTitle,
                        summary = alertMsg,
                        suppressedByMuteOrOff = suppressed
                    )
                )
                SovereignNotificationChannels.postNotification(
                    context = appContext,
                    title = alertTitle,
                    message = alertMsg,
                    isSecurityAlert = true
                )
            }

            "ERROR" -> {
                SseNotificationStreamClient.recordFeedEntry(
                    NotificationFeedEntry(
                        eventType = "ERROR",
                        title = event.title ?: "Notification Stream Notice",
                        summary = event.message ?: "Server stream reported an error",
                        suppressedByMuteOrOff = true
                    )
                )
            }

            else -> {
                val msgTitle = event.title ?: "Lithoq"
                val msgBody = event.message ?: "New encrypted activity available"
                SseNotificationStreamClient.recordFeedEntry(
                    NotificationFeedEntry(
                        eventType = eventType.ifBlank { "WAKEUP" },
                        title = msgTitle,
                        summary = msgBody,
                        suppressedByMuteOrOff = suppressed
                    )
                )
                val synced = try {
                    MessageRepository().executeBatchSync(appContext)
                } catch (_: Exception) {
                    emptyList()
                }
                val hasExplicitAlertText = !event.title.isNullOrBlank() || !event.message.isNullOrBlank()
                val isSilentWakeupPing = eventType in setOf("MAILBOX_WAKEUP", "SILENT_SYNC")
                if (synced.isEmpty() && (hasExplicitAlertText || !isSilentWakeupPing)) {
                    SovereignNotificationChannels.postNotification(
                        context = appContext,
                        title = msgTitle,
                        message = msgBody,
                        isSecurityAlert = false
                    )
                }
            }
        }
    }

    private fun dispatchCallWakeupEvent(
        context: Context,
        normalizedEventType: String,
        event: NotificationEventDto
    ) {
        val callId = event.callId?.takeIf { it.isNotBlank() } ?: return
        val coordinator = app.platform.client.core.call.service.CallCoordinator.getInstance(context)

        if (normalizedEventType == "CALL_INCOMING") {
            val mode = when {
                event.mode.equals("BLIND_WAKEUP", ignoreCase = true) ->
                    app.platform.client.core.call.service.CallMode.BLIND_WAKEUP
                event.mode.equals("GROUP_SFU_TREEKEM", ignoreCase = true) ->
                    app.platform.client.core.call.service.CallMode.GROUP_SFU_TREEKEM
                else -> app.platform.client.core.call.service.CallMode.ACCOUNT_FANOUT
            }

            var resolvedPeerAccountId = event.accountId
            var resolvedCandidateName = event.title
            var resolvedCalleeProof = event.calleeProof
            var resolvedIsVideo = event.isVideo.equals("true", ignoreCase = true)
            var resolvedGroupId = event.groupId
            var deferredBlindUnlock = false

            if (mode == app.platform.client.core.call.service.CallMode.BLIND_WAKEUP) {
                val resolution = BlindCallTokenManager.resolveIncomingBlindInvite(context, event.sealedInvite)
                when {
                    resolution.lockedUntilUnlock -> {
                        deferredBlindUnlock = true
                        resolvedPeerAccountId = null
                        resolvedCandidateName = null
                        resolvedCalleeProof = null
                    }
                    resolution.verifiedInvite != null -> {
                        val verified = resolution.verifiedInvite
                        resolvedPeerAccountId = verified.callerAccountId
                        resolvedCandidateName = verified.callerDisplayName
                        resolvedCalleeProof = verified.calleeProof
                        resolvedIsVideo = verified.isVideo || resolvedIsVideo
                    }
                    else -> {
                        Log.w(TAG, "Suppressed unverified or invalid BLIND_WAKEUP call invite ($callId).")
                        return
                    }
                }
            } else if (mode == app.platform.client.core.call.service.CallMode.GROUP_SFU_TREEKEM) {
                val groupRes = app.platform.client.core.call.crypto.GroupCallTreeKemCoordinator
                    .verifyCompactGroupInvite(context, event.sealedInvite)
                when {
                    groupRes.lockedUntilUnlock -> {
                        deferredBlindUnlock = true
                        resolvedCandidateName = resolvedCandidateName ?: "Encrypted Group Call"
                    }
                    groupRes.invite != null -> {
                        val inv = groupRes.invite
                        if (!event.groupId.isNullOrBlank() && inv.groupId != event.groupId) {
                            Log.w(TAG, "Suppressed GROUP_SFU_TREEKEM invite with mismatched groupId ($callId).")
                            return
                        }
                        resolvedGroupId = inv.groupId
                        resolvedPeerAccountId = inv.hostAccountId
                        resolvedCandidateName = inv.groupTitle.ifBlank { resolvedCandidateName }
                        resolvedIsVideo = inv.isVideo || resolvedIsVideo
                    }
                    else -> {
                        Log.w(TAG, "Suppressed unverified or invalid GROUP_SFU_TREEKEM call invite ($callId).")
                        return
                    }
                }
            }

            val securityVerdict = app.platform.client.core.call.service.IncomingCallSecurityGuard
                .evaluateCallSecurity(
                    context = context,
                    peerAccountId = resolvedPeerAccountId,
                    candidateDisplayName = resolvedCandidateName
                )

            val peerName = when (securityVerdict) {
                is app.platform.client.core.call.service.IncomingCallSecurityVerdict.BlockedCaller,
                app.platform.client.core.call.service.IncomingCallSecurityVerdict.HardLockedOrSessionMissing -> {
                    Log.w(TAG, "Suppressed incoming call wakeup from blocked or locked caller.")
                    return
                }

                is app.platform.client.core.call.service.IncomingCallSecurityVerdict.KtEquivocationBlocked -> {
                    val alertTitle = "Call Blocked — Key Transparency Alert"
                    val alertMsg = "An incoming call was blocked because a Key Transparency conflict was detected."
                    SseNotificationStreamClient.recordFeedEntry(
                        NotificationFeedEntry(
                            eventType = "SECURITY_ALERT",
                            title = alertTitle,
                            summary = securityVerdict.alertMessage,
                            suppressedByMuteOrOff = false
                        )
                    )
                    SovereignNotificationChannels.postNotification(
                        context = context,
                        title = alertTitle,
                        message = alertMsg,
                        isSecurityAlert = true
                    )
                    return
                }

                is app.platform.client.core.call.service.IncomingCallSecurityVerdict.UnverifiedKeyChangeBlocked -> {
                    val alertTitle = "Call Held — Security Code Changed"
                    val alertMsg = "Incoming call from ${securityVerdict.peerName} was held. Open chat to verify safety number."
                    SseNotificationStreamClient.recordFeedEntry(
                        NotificationFeedEntry(
                            eventType = "SECURITY_ALERT",
                            title = alertTitle,
                            summary = alertMsg,
                            suppressedByMuteOrOff = false
                        )
                    )
                    SovereignNotificationChannels.postNotification(
                        context = context,
                        title = alertTitle,
                        message = alertMsg,
                        isSecurityAlert = true
                    )
                    return
                }

                is app.platform.client.core.call.service.IncomingCallSecurityVerdict.Allowed -> {
                    if (deferredBlindUnlock || securityVerdict.deferredUntilUnlock) {
                        "Lithoq"
                    } else {
                        securityVerdict.resolvedDisplayName?.takeIf { it.isNotBlank() } ?: "Lithoq Call"
                    }
                }
            }

            coordinator.onIncomingCallSignal(
                app.platform.client.core.call.service.IncomingCallSignal(
                    callId = callId,
                    mode = mode,
                    isVideo = resolvedIsVideo,
                    peerDisplayName = peerName,
                    peerAccountId = resolvedPeerAccountId,
                    sealedInvite = event.sealedInvite,
                    calleeProof = resolvedCalleeProof,
                    wakeupToken = event.wakeupToken,
                    groupId = resolvedGroupId
                )
            )
        } else {
            coordinator.onCallLifecycleSignal(normalizedEventType, callId, event.reason)
        }
    }

    private fun isDemoSession(context: Context): Boolean {
        val sm = SessionManager.getInstance(context)
        return NetworkEnvironmentConfig.isDebugBuild &&
            (sm.getAccountId() == "TEST-8842-DEM9" || sm.getAccessToken()?.startsWith("test_") == true)
    }

    /**
     * Obtains an FCM registration token if Firebase Messaging is configured in this build,
     * falling back cleanly to a sovereign SSE device-channel wakeup identifier otherwise.
     */
    private suspend fun resolveFcmTokenOrSovereignFallback(
        context: Context,
        deviceId: String
    ): String {
        val fcmToken = withTimeoutOrNull(4_000L) {
            try {
                val appContext = context.applicationContext
                val firebaseReady = FirebaseApp.getApps(appContext).isNotEmpty() ||
                    FirebaseApp.initializeApp(appContext) != null
                if (!firebaseReady) {
                    return@withTimeoutOrNull null
                }
                suspendCancellableCoroutine<String?> { cont ->
                    FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                        val resolved = if (task.isSuccessful) task.result else null
                        if (cont.isActive) {
                            cont.resume(resolved)
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.d(TAG, "FCM token resolution fell back to SSE token: ${t.message}")
                null
            }
        }
        return fcmToken?.takeIf { it.isNotBlank() } ?: "lithoq-sse-v1:$deviceId"
    }
}
