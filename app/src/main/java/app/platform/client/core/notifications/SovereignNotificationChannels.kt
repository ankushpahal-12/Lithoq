package app.platform.client.core.notifications

import android.content.Context
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.app.Notification
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import app.platform.client.MainActivity
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.text.LithoqRichTextCodec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sovereign Android Notification Channels & Zero-Knowledge / WhatsApp-Style Tray Publisher.
 *
 * Design guarantees:
 * 1. Honors Master Notification toggle, Chat Notifications toggle, Snapchat-style Hide Content mode,
 *    Zero-Knowledge Blind Previews, and per-chat & global Mute schedules.
 * 2. Posts grouped per-conversation MessagingStyle notifications with direct Reply (RemoteInput)
 *    and Mark as Read actions.
 * 3. Safely guards API 33+ POST_NOTIFICATIONS runtime permission without SecurityExceptions.
 */
object SovereignNotificationChannels {

    const val CHANNEL_MESSAGES_WAKEUP = "lithoq_messages_wakeup"
    const val CHANNEL_CHAT_MESSAGES = "lithoq_chat_messages"
    const val CHANNEL_SECURITY_ALERTS = "lithoq_security_alerts"
    const val CHANNEL_SILENT_SYNC = "lithoq_silent_sync"
    const val CHANNEL_CALL_INCOMING = "lithoq_calls_incoming"
    const val CHANNEL_CALL_ONGOING = "lithoq_calls_ongoing"
    const val CHANNEL_MESSAGE_REMINDERS = "lithoq_message_reminders"
    const val CHANNEL_SCHEDULED_MESSAGES = "lithoq_scheduled_messages"

    const val EXTRA_OPEN_CONVERSATION_ID = "extra_open_conversation_id"
    const val EXTRA_FOCUS_MESSAGE_ID = "extra_focus_message_id"
    const val EXTRA_OPEN_ACTIVE_CALL = "extra_open_active_call"
    const val EXTRA_CALL_ID = "extra_call_id"
    const val NOTIFICATION_ID_ACTIVE_CALL = 24_804

    private const val MAX_THREAD_MESSAGES = 6
    private val notificationIdSeq = AtomicInteger(4000)

    private data class CachedBubbleLine(
        val senderName: String,
        val text: String,
        val timestampMs: Long
    )

    private val conversationThreadCache = ConcurrentHashMap<String, MutableList<CachedBubbleLine>>()

    fun hasPostNotificationsPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true
        }
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return true
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return false
        return try {
            manager.canUseFullScreenIntent()
        } catch (_: Exception) {
            false
        }
    }

    fun launchFullScreenIntentSettings(context: Context): Boolean {
        val appContext = context.applicationContext
        val primaryIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                data = Uri.fromParts("package", appContext.packageName, null)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
        } else {
            null
        }
        if (primaryIntent != null) {
            try {
                appContext.startActivity(primaryIntent)
                return true
            } catch (_: Exception) {
            }
        }
        return try {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", appContext.packageName, null)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            appContext.startActivity(fallback)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        val appLockOnChannels = runCatching { DuressSecurityManager.isAppLockEnabled(context) }
            .getOrDefault(false)

        val messageWakeupChannel = NotificationChannel(
            CHANNEL_MESSAGES_WAKEUP,
            "Encrypted Message Wakeups",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Zero-knowledge wakeup cues when new encrypted envelopes arrive."
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val chatMessagesChannel = NotificationChannel(
            CHANNEL_CHAT_MESSAGES,
            "Chat Notifications",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Interactive chat notifications with inline Reply and Mark as Read."
            enableVibration(true)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val securityAlertsChannel = NotificationChannel(
            CHANNEL_SECURITY_ALERTS,
            "Sovereign Security & Session Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "High-priority notifications for session revocations and security notices."
            enableVibration(true)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val silentSyncChannel = NotificationChannel(
            CHANNEL_SILENT_SYNC,
            "Key Maintenance & Stream Status",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Quiet operational indicators for prekey replenishment and sync."
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val incomingCallRingtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtoneAudioAttributes = AudioAttributes.Builder()
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .build()

        val incomingCallChannel = NotificationChannel(
            CHANNEL_CALL_INCOMING,
            "Incoming Encrypted Calls",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Full-screen ringing notifications for incoming encrypted voice and video calls."
            enableVibration(true)
            setShowBadge(false)
            lockscreenVisibility = if (appLockOnChannels) {
                Notification.VISIBILITY_PRIVATE
            } else {
                Notification.VISIBILITY_PUBLIC
            }
            setSound(incomingCallRingtoneUri, ringtoneAudioAttributes)
        }

        val ongoingCallChannel = NotificationChannel(
            CHANNEL_CALL_ONGOING,
            "Ongoing Encrypted Calls",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Live status bar notification when an active call is minimized."
            enableVibration(false)
            setShowBadge(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val remindersChannel = NotificationChannel(
            CHANNEL_MESSAGE_REMINDERS,
            "Message Reminders",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Local on-device chat reminder alerts."
            enableVibration(true)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        val scheduledChannel = NotificationChannel(
            CHANNEL_SCHEDULED_MESSAGES,
            "Scheduled Messages",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Quiet confirmations and alerts for local encrypted scheduled sends."
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }

        manager.createNotificationChannel(messageWakeupChannel)
        manager.createNotificationChannel(chatMessagesChannel)
        manager.createNotificationChannel(securityAlertsChannel)
        manager.createNotificationChannel(silentSyncChannel)
        manager.createNotificationChannel(incomingCallChannel)
        manager.createNotificationChannel(ongoingCallChannel)
        manager.createNotificationChannel(remindersChannel)
        manager.createNotificationChannel(scheduledChannel)
    }

    data class CallNotificationUiSpec(
        val callId: String,
        val peerDisplayName: String,
        val isIncomingRinging: Boolean,
        val isOutgoingRinging: Boolean,
        val isVideo: Boolean,
        val connectedAtEpochMs: Long? = null,
        val fullScreenIntent: PendingIntent? = null,
        val returnToCallIntent: PendingIntent? = null
    )

    fun cancelActiveCallNotification(context: Context) {
        try {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(NOTIFICATION_ID_ACTIVE_CALL)
        } catch (_: Exception) {
        }
    }

    fun buildCallReturnPendingIntent(context: Context, callId: String): PendingIntent {
        val appContext = context.applicationContext
        val returnIntent = Intent(appContext, MainActivity::class.java).apply {
            action = NotificationActionReceiver.ACTION_CALL_RETURN
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_ACTIVE_CALL, true)
            putExtra(EXTRA_CALL_ID, callId)
        }
        return PendingIntent.getActivity(
            appContext,
            NOTIFICATION_ID_ACTIVE_CALL + 1,
            returnIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    data class CallNotificationCopy(
        val displayTitle: String,
        val statusText: String,
        val visibility: Int,
        val blindCaller: Boolean
    )

    fun resolveCallNotificationCopy(
        appLockEnabled: Boolean,
        blindWakeupPreviewOnly: Boolean,
        hideMessageContent: Boolean,
        isIncomingRinging: Boolean,
        isOutgoingRinging: Boolean,
        isVideo: Boolean,
        peerDisplayName: String
    ): CallNotificationCopy {
        val blindCaller = appLockEnabled || blindWakeupPreviewOnly || hideMessageContent
        val displayTitle = if (blindCaller) {
            "Lithoq"
        } else {
            peerDisplayName.ifBlank { "Lithoq Call" }
        }
        val mediaNoun = if (isVideo) "video call" else "call"
        val statusText = when {
            isIncomingRinging ->
                if (blindCaller) "Incoming $mediaNoun • End-to-end encrypted" else "Incoming $mediaNoun"
            isOutgoingRinging ->
                if (blindCaller) "Calling… • End-to-end encrypted" else "Ringing… • End-to-end encrypted"
            else -> "End-to-end encrypted • Tap to return to $mediaNoun"
        }
        val visibility = if (isIncomingRinging && !blindCaller) {
            NotificationCompat.VISIBILITY_PUBLIC
        } else {
            NotificationCompat.VISIBILITY_PRIVATE
        }
        return CallNotificationCopy(
            displayTitle = displayTitle,
            statusText = statusText,
            visibility = visibility,
            blindCaller = blindCaller
        )
    }

    fun buildCallNotification(context: Context, spec: CallNotificationUiSpec): Notification {
        val appContext = context.applicationContext
        ensureChannels(appContext)

        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        val appLockEnabled = runCatching { DuressSecurityManager.isAppLockEnabled(appContext) }
            .getOrDefault(false)
        val copy = resolveCallNotificationCopy(
            appLockEnabled = appLockEnabled,
            blindWakeupPreviewOnly = prefs.blindWakeupPreviewOnly,
            hideMessageContent = prefs.hideMessageContent,
            isIncomingRinging = spec.isIncomingRinging,
            isOutgoingRinging = spec.isOutgoingRinging,
            isVideo = spec.isVideo,
            peerDisplayName = spec.peerDisplayName
        )
        val displayTitle = copy.displayTitle
        val statusText = copy.statusText

        val callerPerson = Person.Builder()
            .setName(displayTitle)
            .setImportant(true)
            .build()

        val smallIcon = appContext.applicationInfo.icon
            .takeIf { it != 0 }
            ?: android.R.drawable.stat_sys_phone_call

        val returnPendingIntent = spec.returnToCallIntent ?: buildCallReturnPendingIntent(appContext, spec.callId)

        val declineIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_CALL_DECLINE
            putExtra(NotificationActionReceiver.EXTRA_CALL_ID, spec.callId)
        }
        val declinePendingIntent = PendingIntent.getBroadcast(
            appContext,
            NOTIFICATION_ID_ACTIVE_CALL + 2,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val answerIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_CALL_ANSWER
            putExtra(NotificationActionReceiver.EXTRA_CALL_ID, spec.callId)
        }
        val answerPendingIntent = PendingIntent.getBroadcast(
            appContext,
            NOTIFICATION_ID_ACTIVE_CALL + 3,
            answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val hangupIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_CALL_HANGUP
            putExtra(NotificationActionReceiver.EXTRA_CALL_ID, spec.callId)
        }
        val hangupPendingIntent = PendingIntent.getBroadcast(
            appContext,
            NOTIFICATION_ID_ACTIVE_CALL + 4,
            hangupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val channelId = if (spec.isIncomingRinging) CHANNEL_CALL_INCOMING else CHANNEL_CALL_ONGOING
        val callStyle = if (spec.isIncomingRinging) {
            NotificationCompat.CallStyle.forIncomingCall(callerPerson, declinePendingIntent, answerPendingIntent)
        } else {
            NotificationCompat.CallStyle.forOngoingCall(callerPerson, hangupPendingIntent)
        }.setIsVideo(spec.isVideo)

        val publicCallRedacted = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(smallIcon)
            .setContentTitle("Lithoq")
            .setContentText(
                if (spec.isIncomingRinging) "Incoming encrypted call" else "Encrypted call in progress"
            )
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(smallIcon)
            .setContentTitle(displayTitle)
            .setContentText(statusText)
            .setStyle(callStyle)
            .addPerson(callerPerson)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setOnlyAlertOnce(!spec.isIncomingRinging)
            .setAutoCancel(false)
            .setContentIntent(returnPendingIntent)
            .setVisibility(copy.visibility)
            .setPriority(
                if (spec.isIncomingRinging) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_LOW
            )
        if (copy.visibility == NotificationCompat.VISIBILITY_PRIVATE) {
            builder.setPublicVersion(publicCallRedacted)
        }

        if (spec.isIncomingRinging && spec.fullScreenIntent != null) {
            builder.setFullScreenIntent(spec.fullScreenIntent, true)
        }
        if (!spec.isIncomingRinging && !spec.isOutgoingRinging && spec.connectedAtEpochMs != null) {
            builder.setWhen(spec.connectedAtEpochMs)
            builder.setUsesChronometer(true)
            builder.setShowWhen(true)
        }
        return builder.build()
    }

    fun notificationIdForConversation(conversationId: String): Int {
        return 10_000 + (conversationId.hashCode() and 0x0FFFFFFF)
    }

    fun cancelChatNotification(context: Context, conversationId: String) {
        if (conversationId.isBlank()) return
        conversationThreadCache.remove(conversationId)
        try {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(notificationIdForConversation(conversationId))
        } catch (_: Exception) {
        }
    }

    fun onInlineReplyDispatched(context: Context, conversationId: String) {
        cancelChatNotification(context, conversationId)
    }

    internal fun shouldDeliverChatNotification(
        prefs: NotificationPreferences,
        chatCfg: ChatNotificationConfig,
        isGroup: Boolean,
        mentionsViewer: Boolean,
        isConversationVisible: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!prefs.notificationsEnabled || !prefs.chatNotificationsEnabled || !prefs.messageWakeupsEnabled) {
            return false
        }
        if (prefs.isMutedNow(nowMs)) {
            return false
        }
        val allowMentionMuteOverride = isGroup && mentionsViewer && chatCfg.notifyOnMentions
        if (chatCfg.isEffectivelyMuted(nowMs) && !allowMentionMuteOverride) {
            return false
        }
        if (isConversationVisible) {
            return false
        }
        return true
    }

    /**
     * Posts a WhatsApp-style interactive chat notification (with Reply & Mark as Read)
     * or a Snapchat-style notification (notification arrives without showing message text).
     */
    fun postChatMessageNotification(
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
    ): Boolean {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        val chatCfg = ChatNotificationSettingsManager.getConfig(appContext, conversationId)
        if (!shouldDeliverChatNotification(
                prefs = prefs,
                chatCfg = chatCfg,
                isGroup = isGroup,
                mentionsViewer = mentionsViewer,
                isConversationVisible = PushNotificationCoordinator.isConversationVisible(conversationId),
                nowMs = timestampMs
            )
        ) {
            return false
        }
        if (!hasPostNotificationsPermission(appContext)) {
            return false
        }

        ensureChannels(appContext)

        val appLockEnabled = DuressSecurityManager.isAppLockEnabled(appContext)
        val copy = resolveMessageNotificationCopy(
            blindWakeupPreviewOnly = prefs.blindWakeupPreviewOnly,
            globalHideContent = prefs.hideMessageContent,
            chatHideContent = chatCfg.hideMessageContent,
            forceHidePreview = forceHidePreview,
            appLockEnabled = appLockEnabled,
            conversationTitle = conversationTitle,
            senderDisplayName = senderDisplayName,
            isGroup = isGroup,
            messageText = messageText
        )
        val resolvedConvTitle = copy.conversationTitle
        val resolvedSenderLabel = copy.senderLabel
        val displayBody = copy.body

        val smallIcon = appContext.applicationInfo.icon
            .takeIf { it != 0 }
            ?: android.R.drawable.ic_dialog_email

        val notifId = notificationIdForConversation(conversationId)

        // Tap notification -> open MainActivity straight into this chat
        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_CONVERSATION_ID, conversationId)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            appContext,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action 1: Direct inline Reply (RemoteInput) - explicit Intent required for FLAG_MUTABLE on Android 14+
        val remoteInput = RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT_REPLY)
            .setLabel("Reply")
            .build()
        val replyIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_INLINE_REPLY
            putExtra(NotificationActionReceiver.EXTRA_CONVERSATION_ID, conversationId)
            putExtra(NotificationActionReceiver.EXTRA_PEER_ACCOUNT_ID, peerAccountId)
            putExtra(NotificationActionReceiver.EXTRA_DISPLAY_NAME, resolvedConvTitle)
            putExtra(NotificationActionReceiver.EXTRA_IS_GROUP, isGroup)
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            appContext,
            notifId + 1,
            replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val replyAction = NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Reply",
            replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .build()

        // Action 2: Mark as Read
        val markReadIntent = Intent(appContext, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_AS_READ
            putExtra(NotificationActionReceiver.EXTRA_CONVERSATION_ID, conversationId)
            putExtra(NotificationActionReceiver.EXTRA_PEER_ACCOUNT_ID, peerAccountId)
        }
        val markReadPendingIntent = PendingIntent.getBroadcast(
            appContext,
            notifId + 2,
            markReadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val markReadAction = NotificationCompat.Action.Builder(
            android.R.drawable.checkbox_on_background,
            "Mark as Read",
            markReadPendingIntent
        ).build()

        val selfPerson = Person.Builder().setName("You").build()
        val publicRedacted = NotificationCompat.Builder(appContext, CHANNEL_CHAT_MESSAGES)
            .setSmallIcon(smallIcon)
            .setContentTitle("Lithoq")
            .setContentText("New encrypted message")
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val builder = NotificationCompat.Builder(appContext, CHANNEL_CHAT_MESSAGES)
            .setSmallIcon(smallIcon)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setSilent(!prefs.soundAndVibrationEnabled || !chatCfg.soundEnabled)
            .setContentIntent(contentPendingIntent)

        if (copy.allowInlineActions) {
            builder
                .addAction(replyAction)
                .addAction(markReadAction)
        }

        if (copy.hidePreview) {
            // Snapchat-style / App-Lock Private Mode: show notification without revealing message body text
            conversationThreadCache.remove(conversationId)
            builder
                .setContentTitle(resolvedConvTitle)
                .setContentText(displayBody)
        } else {
            val history = conversationThreadCache.getOrPut(conversationId) { mutableListOf() }
            synchronized(history) {
                history.add(CachedBubbleLine(resolvedSenderLabel, displayBody, timestampMs))
                while (history.size > MAX_THREAD_MESSAGES) {
                    history.removeAt(0)
                }
                val style = NotificationCompat.MessagingStyle(selfPerson)
                    .setGroupConversation(isGroup)
                if (isGroup) {
                    style.setConversationTitle(resolvedConvTitle)
                }
                for (entry in history) {
                    val sender = Person.Builder().setName(entry.senderName).build()
                    style.addMessage(entry.text, entry.timestampMs, sender)
                }
                builder
                    .setContentTitle(resolvedConvTitle)
                    .setContentText(displayBody)
                    .setStyle(style)
            }
        }

        return try {
            NotificationManagerCompat.from(appContext).notify(notifId, builder.build())
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    data class MessageNotificationCopy(
        val conversationTitle: String,
        val senderLabel: String,
        val body: String,
        val hidePreview: Boolean,
        val redactSender: Boolean,
        val allowInlineActions: Boolean
    )

    fun resolveMessageNotificationCopy(
        blindWakeupPreviewOnly: Boolean,
        globalHideContent: Boolean,
        chatHideContent: Boolean,
        forceHidePreview: Boolean,
        appLockEnabled: Boolean,
        conversationTitle: String,
        senderDisplayName: String,
        isGroup: Boolean,
        messageText: String,
        mentionsViewer: Boolean = false
    ): MessageNotificationCopy {
        val redactSender = blindWakeupPreviewOnly || appLockEnabled
        val hidePreview = redactSender || globalHideContent || chatHideContent || forceHidePreview
        val allowInlineActions = !appLockEnabled && !blindWakeupPreviewOnly

        val friendlyBody = when {
            app.platform.client.core.network.api.SovereignChunkCrypto.isBurnedViewOnceText(messageText) ->
                "Opened attachment"
            app.platform.client.core.network.api.SovereignChunkCrypto.isViewOnceSealed(messageText) ->
                "View-once attachment"
            PollWireCodec.isPollMessage(messageText) ->
                PollWireCodec.plainSummary(messageText, forceConfidential = hidePreview)
            PollWireCodec.isPollControlPacket(messageText) -> "Poll update"
            messageText.startsWith("[MEDIA:audio/", ignoreCase = true) -> "Voice note"
            messageText.startsWith("[MEDIA:", ignoreCase = true) -> "Attachment"
            else -> LithoqRichTextCodec.plainText(messageText).ifBlank { "New message" }
        }

        val resolvedConvTitle = when {
            hideSenderAndBodyTitle(redactSender) -> "Lithoq"
            conversationTitle.isNotBlank() -> conversationTitle
            else -> senderDisplayName.ifBlank { "Chat" }
        }
        val resolvedSenderLabel = when {
            redactSender -> "Lithoq"
            isGroup -> senderDisplayName.ifBlank { resolvedConvTitle }
            else -> resolvedConvTitle
        }
        val displayBody = when {
            appLockEnabled || blindWakeupPreviewOnly -> "New encrypted message"
            hidePreview -> "New message"
            isGroup && mentionsViewer -> "Mentioned you • $friendlyBody"
            else -> friendlyBody
        }

        return MessageNotificationCopy(
            conversationTitle = resolvedConvTitle,
            senderLabel = resolvedSenderLabel,
            body = displayBody,
            hidePreview = hidePreview,
            redactSender = redactSender,
            allowInlineActions = allowInlineActions
        )
    }

    private fun hideSenderAndBodyTitle(hideSenderAndContent: Boolean): Boolean = hideSenderAndContent

    /**
     * Evaluates user toggle, mute schedule, and OS permissions before posting a notification.
     * Returns true if posted, false if suppressed or unpermitted.
     */
    fun postNotification(
        context: Context,
        title: String,
        message: String,
        isSecurityAlert: Boolean = false,
        ignoreMuteScheduleForTest: Boolean = false
    ): Boolean {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!prefs.notificationsEnabled) {
            return false
        }
        if (isSecurityAlert && !prefs.securityAlertsEnabled) {
            return false
        }
        if (!isSecurityAlert && !prefs.messageWakeupsEnabled) {
            return false
        }
        if (!ignoreMuteScheduleForTest && prefs.isMutedNow()) {
            return false
        }
        if (!hasPostNotificationsPermission(appContext)) {
            return false
        }

        ensureChannels(appContext)

        val channelId = if (isSecurityAlert) CHANNEL_SECURITY_ALERTS else CHANNEL_MESSAGES_WAKEUP
        val appLockEnabled = DuressSecurityManager.isAppLockEnabled(appContext)
        val redactSender = !isSecurityAlert && (prefs.blindWakeupPreviewOnly || appLockEnabled)
        val hideBody = redactSender || (!isSecurityAlert && prefs.hideMessageContent)
        val safeTitle = when {
            redactSender -> "Lithoq"
            else -> title.ifBlank { "Lithoq" }
        }
        val safeBody = when {
            appLockEnabled && !isSecurityAlert ->
                "New encrypted message"
            hideBody && !isSecurityAlert ->
                "New encrypted activity — tap to synchronize safely"
            (prefs.blindWakeupPreviewOnly || appLockEnabled) && isSecurityAlert ->
                "Sovereign security alert — open Lithoq to review"
            else -> message.ifBlank { "Open Lithoq for details" }
        }

        val smallIcon = appContext.applicationInfo.icon
            .takeIf { it != 0 }
            ?: android.R.drawable.ic_lock_idle_lock

        val launchIntent = appContext.packageManager
            .getLaunchIntentForPackage(appContext.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }

        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                appContext,
                if (isSecurityAlert) 101 else 102,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val publicRedacted = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(smallIcon)
            .setContentTitle("Lithoq")
            .setContentText(
                if (isSecurityAlert) "Sovereign security alert" else "New encrypted message"
            )
            .setCategory(if (isSecurityAlert) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val builder = NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(smallIcon)
            .setContentTitle(safeTitle)
            .setContentText(safeBody)
            .setStyle(NotificationCompat.BigTextStyle().bigText(safeBody))
            .setPriority(
                if (isSecurityAlert) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT
            )
            .setCategory(
                if (isSecurityAlert) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_MESSAGE
            )
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setSilent(!prefs.soundAndVibrationEnabled)

        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }

        return try {
            NotificationManagerCompat.from(appContext)
                .notify(notificationIdSeq.incrementAndGet(), builder.build())
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    data class ReminderNotificationCopy(
        val title: String,
        val body: String,
        val allowInlineActions: Boolean
    )

    fun resolveReminderNotificationCopy(
        appLockEnabled: Boolean,
        blindWakeupPreviewOnly: Boolean,
        globalHideContent: Boolean,
        isConfidential: Boolean,
        senderOrChatTitle: String,
        messageSnippet: String,
        scheduleSummary: String
    ): ReminderNotificationCopy {
        if (appLockEnabled || blindWakeupPreviewOnly) {
            return ReminderNotificationCopy(
                title = "Lithoq",
                body = "Scheduled chat reminder due \u2014 unlock Lithoq to view",
                allowInlineActions = false
            )
        }
        if (isConfidential) {
            return ReminderNotificationCopy(
                title = "Lithoq",
                body = "Confidential chat reminder",
                allowInlineActions = true
            )
        }
        val cleanPeer = senderOrChatTitle.trim().ifBlank { "Chat" }
        val cleanSnippet = messageSnippet.trim().ifBlank { "Message reminder" }
        val cleanSummary = scheduleSummary.trim()
        val bodyText = if (globalHideContent) {
            if (cleanSummary.isNotEmpty()) "Scheduled reminder ($cleanSummary)" else "Scheduled reminder"
        } else {
            if (cleanSummary.isNotEmpty()) "$cleanSnippet ($cleanSummary)" else cleanSnippet
        }
        return ReminderNotificationCopy(
            title = "Reminder \u00B7 $cleanPeer",
            body = bodyText,
            allowInlineActions = true
        )
    }

    private fun crcNotificationId(prefixMask: Int, rawId: String): Int {
        val crc = java.util.zip.CRC32()
        crc.update(rawId.toByteArray(Charsets.UTF_8))
        return prefixMask or (crc.value.toInt() and 0x0FFFFFFF)
    }

    fun reminderNotificationId(reminderId: String): Int =
        crcNotificationId(0x20000000, reminderId)

    fun isReminderNotificationId(notificationId: Int): Boolean =
        (notificationId and 0xF0000000.toInt()) == 0x20000000

    fun scheduledNotificationId(scheduleId: String): Int =
        crcNotificationId(0x30000000, scheduleId)

    fun isScheduledNotificationId(notificationId: Int): Boolean =
        (notificationId and 0xF0000000.toInt()) == 0x30000000

    fun cancelReminderNotification(context: Context, reminderId: String) {
        if (reminderId.isBlank()) return
        try {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(reminderNotificationId(reminderId))
        } catch (_: Exception) {
        }
    }

    fun cancelScheduledNotification(context: Context, scheduleId: String) {
        if (scheduleId.isBlank()) return
        try {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(scheduledNotificationId(scheduleId))
        } catch (_: Exception) {
        }
    }

    private fun cancelAllByMaskOrChannel(context: Context, maskPrefix: Int, channelId: String) {
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.activeNotifications.orEmpty().forEach { sbn ->
                    val matchesMask = (sbn.id and 0xF0000000.toInt()) == maskPrefix
                    val sameChannel = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        sbn.notification?.channelId == channelId
                    if (matchesMask || sameChannel) {
                        manager.cancel(sbn.tag, sbn.id)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun cancelAllReminderNotifications(context: Context) {
        cancelAllByMaskOrChannel(context, 0x20000000, CHANNEL_MESSAGE_REMINDERS)
    }

    fun cancelAllScheduledNotifications(context: Context) {
        cancelAllByMaskOrChannel(context, 0x30000000, CHANNEL_SCHEDULED_MESSAGES)
    }

    private fun canPostOnChannel(context: Context, channelId: String): Boolean {
        val appContext = context.applicationContext
        if (!hasPostNotificationsPermission(appContext)) return false
        val compat = NotificationManagerCompat.from(appContext)
        if (!compat.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false
            val channel = manager.getNotificationChannel(channelId)
            if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
                return false
            }
        }
        return true
    }

    fun canPostReminderNotifications(context: Context): Boolean =
        canPostOnChannel(context, CHANNEL_MESSAGE_REMINDERS)

    fun canPostScheduledNotifications(context: Context): Boolean =
        canPostOnChannel(context, CHANNEL_SCHEDULED_MESSAGES)

    fun shouldDeliverReminderNotification(
        prefs: NotificationPreferences,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = prefs.canDeliverReminder(nowMs)

    fun postMessageReminderNotification(
        context: Context,
        reminderId: String,
        conversationId: String,
        messageId: String,
        senderOrChatTitle: String,
        messageSnippet: String,
        scheduleSummary: String,
        isConfidential: Boolean
    ): Boolean {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!shouldDeliverReminderNotification(prefs) || !canPostReminderNotifications(appContext)) {
            return false
        }

        ensureChannels(appContext)

        val appLockEnabled = DuressSecurityManager.isAppLockEnabled(appContext)
        val copy = resolveReminderNotificationCopy(
            appLockEnabled = appLockEnabled,
            blindWakeupPreviewOnly = prefs.blindWakeupPreviewOnly,
            globalHideContent = prefs.hideMessageContent,
            isConfidential = isConfidential,
            senderOrChatTitle = senderOrChatTitle,
            messageSnippet = messageSnippet,
            scheduleSummary = scheduleSummary
        )

        val notifId = reminderNotificationId(reminderId)
        val smallIcon = appContext.applicationInfo.icon
            .takeIf { it != 0 }
            ?: android.R.drawable.ic_popup_reminder

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.parse("lithoq-reminder://open/$reminderId")
            putExtra(EXTRA_OPEN_CONVERSATION_ID, conversationId)
            putExtra(EXTRA_FOCUS_MESSAGE_ID, messageId)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            appContext,
            notifId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val publicRedacted = NotificationCompat.Builder(appContext, CHANNEL_MESSAGE_REMINDERS)
            .setSmallIcon(smallIcon)
            .setContentTitle("Lithoq")
            .setContentText("Scheduled chat reminder due")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val builder = NotificationCompat.Builder(appContext, CHANNEL_MESSAGE_REMINDERS)
            .setSmallIcon(smallIcon)
            .setContentTitle(copy.title)
            .setContentText(copy.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(copy.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setSilent(!prefs.soundAndVibrationEnabled)
            .setContentIntent(contentPendingIntent)

        if (copy.allowInlineActions) {
            fun actionIntent(action: String, slotOffset: Int): PendingIntent {
                val receiverIntent = Intent(
                    appContext,
                    app.platform.client.core.database.remainders.ReminderAlarmReceiver::class.java
                ).apply {
                    this.action = action
                    data = Uri.parse("lithoq-reminder://action/$action/$reminderId")
                    putExtra(
                        app.platform.client.core.database.remainders.ReminderAlarmReceiver.EXTRA_REMINDER_ID,
                        reminderId
                    )
                }
                return PendingIntent.getBroadcast(
                    appContext,
                    notifId + slotOffset,
                    receiverIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }

            builder.addAction(
                android.R.drawable.ic_menu_recent_history,
                "Snooze 10m",
                actionIntent(
                    app.platform.client.core.database.remainders.ReminderAlarmReceiver.ACTION_SNOOZE_10M,
                    1
                )
            )
            builder.addAction(
                android.R.drawable.ic_menu_recent_history,
                "Snooze 1h",
                actionIntent(
                    app.platform.client.core.database.remainders.ReminderAlarmReceiver.ACTION_SNOOZE_1H,
                    2
                )
            )
            builder.addAction(
                android.R.drawable.checkbox_on_background,
                "Mark done",
                actionIntent(
                    app.platform.client.core.database.remainders.ReminderAlarmReceiver.ACTION_MARK_DONE,
                    3
                )
            )
        }

        return try {
            NotificationManagerCompat.from(appContext).notify(notifId, builder.build())
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun postLockedVaultReminderFallbackNotification(
        context: Context,
        reminderId: String
    ): Boolean {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!shouldDeliverReminderNotification(prefs) || !canPostReminderNotifications(appContext)) {
            return false
        }
        ensureChannels(appContext)

        val notifId = reminderNotificationId(reminderId)
        val smallIcon = appContext.applicationInfo.icon
            .takeIf { it != 0 }
            ?: android.R.drawable.ic_popup_reminder
        val launchIntent = appContext.packageManager
            .getLaunchIntentForPackage(appContext.packageName)
            ?.apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                appContext,
                notifId,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val publicRedacted = NotificationCompat.Builder(appContext, CHANNEL_MESSAGE_REMINDERS)
            .setSmallIcon(smallIcon)
            .setContentTitle("Lithoq")
            .setContentText("Scheduled reminder due")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val builder = NotificationCompat.Builder(appContext, CHANNEL_MESSAGE_REMINDERS)
            .setSmallIcon(smallIcon)
            .setContentTitle("Lithoq")
            .setContentText("Scheduled reminder due \u2014 unlock Lithoq to view")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setSilent(!prefs.soundAndVibrationEnabled)
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }

        return try {
            NotificationManagerCompat.from(appContext).notify(notifId, builder.build())
            true
        } catch (_: Exception) {
            false
        }
    }

    enum class ScheduledNotificationEvent {
        SENT,
        REPLENISH_NEEDED,
        SKIPPED_GRACE,
        PAUSED_KEY_CHANGE,
        FAILED_UNAVAILABLE
    }

    fun resolveScheduledNotificationCopy(
        event: ScheduledNotificationEvent,
        appLockEnabled: Boolean,
        blindWakeupPreviewOnly: Boolean,
        globalHideContent: Boolean,
        isConfidential: Boolean,
        peerTitle: String,
        messageSnippet: String
    ): Pair<String, String> {
        val strictRedact = appLockEnabled || blindWakeupPreviewOnly || isConfidential
        if (strictRedact) {
            val title = "Lithoq"
            val body = when (event) {
                ScheduledNotificationEvent.SENT -> if (isConfidential) {
                    "Confidential scheduled message sent"
                } else {
                    "Scheduled message sent cleanly."
                }
                ScheduledNotificationEvent.REPLENISH_NEEDED ->
                    "Unlock Lithoq to keep your scheduled message active"
                ScheduledNotificationEvent.SKIPPED_GRACE -> if (isConfidential) {
                    "Confidential scheduled message skipped"
                } else {
                    "Scheduled message skipped — unlock Lithoq to view"
                }
                ScheduledNotificationEvent.PAUSED_KEY_CHANGE -> if (isConfidential) {
                    "Confidential scheduled message paused"
                } else {
                    "Scheduled message paused — unlock Lithoq to verify safety number"
                }
                ScheduledNotificationEvent.FAILED_UNAVAILABLE -> if (isConfidential) {
                    "Confidential scheduled message stopped"
                } else {
                    "Scheduled message could not be sent — unlock Lithoq to review"
                }
            }
            return title to body
        }

        val cleanPeer = peerTitle.trim().ifBlank { "Chat" }
        val cleanSnippet = LithoqRichTextCodec.plainText(messageSnippet).trim().replace('\n', ' ').take(120)
        return when (event) {
            ScheduledNotificationEvent.SENT -> {
                if (globalHideContent || cleanSnippet.isEmpty()) {
                    "Sent to $cleanPeer" to "Scheduled message delivered"
                } else {
                    "Sent to $cleanPeer" to cleanSnippet
                }
            }
            ScheduledNotificationEvent.REPLENISH_NEEDED ->
                "Lithoq" to "Unlock Lithoq to replenish future scheduled sends"
            ScheduledNotificationEvent.SKIPPED_GRACE ->
                "Scheduled message skipped" to "Offline past 1h send window for $cleanPeer"
            ScheduledNotificationEvent.PAUSED_KEY_CHANGE ->
                "Scheduled message paused" to "Safety number changed with $cleanPeer"
            ScheduledNotificationEvent.FAILED_UNAVAILABLE ->
                "Scheduled message failed" to "$cleanPeer is blocked or no longer reachable"
        }
    }

    fun postScheduledMessageNotification(
        context: Context,
        scheduleId: String,
        conversationId: String,
        event: ScheduledNotificationEvent,
        peerTitle: String = "",
        messageSnippet: String = "",
        isConfidential: Boolean = false
    ): Boolean {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!shouldDeliverReminderNotification(prefs) || !canPostScheduledNotifications(appContext)) {
            return false
        }
        ensureChannels(appContext)

        val appLockEnabled = DuressSecurityManager.isAppLockEnabled(appContext)
        val (title, body) = resolveScheduledNotificationCopy(
            event = event,
            appLockEnabled = appLockEnabled,
            blindWakeupPreviewOnly = prefs.blindWakeupPreviewOnly,
            globalHideContent = prefs.hideMessageContent,
            isConfidential = isConfidential,
            peerTitle = peerTitle,
            messageSnippet = messageSnippet
        )

        val allowDeepLink = !appLockEnabled &&
            !prefs.blindWakeupPreviewOnly &&
            !isConfidential &&
            conversationId.isNotBlank() &&
            event != ScheduledNotificationEvent.REPLENISH_NEEDED

        val notifId = scheduledNotificationId(
            if (event == ScheduledNotificationEvent.REPLENISH_NEEDED) "$scheduleId:replenish" else scheduleId
        )
        val smallIcon = appContext.applicationInfo.icon
            .takeIf { it != 0 }
            ?: android.R.drawable.ic_menu_send

        val contentIntent = if (allowDeepLink) {
            Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                data = Uri.parse("lithoq-scheduled://open/$scheduleId")
                putExtra(EXTRA_OPEN_CONVERSATION_ID, conversationId)
            }
        } else {
            appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }?.let { intent ->
            PendingIntent.getActivity(
                appContext,
                notifId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val publicRedacted = NotificationCompat.Builder(appContext, CHANNEL_SCHEDULED_MESSAGES)
            .setSmallIcon(smallIcon)
            .setContentTitle("Lithoq")
            .setContentText("Scheduled message update")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

        val builder = NotificationCompat.Builder(appContext, CHANNEL_SCHEDULED_MESSAGES)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicRedacted)
            .setAutoCancel(true)
            .setSilent(event == ScheduledNotificationEvent.SENT || !prefs.soundAndVibrationEnabled)

        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }

        return try {
            NotificationManagerCompat.from(appContext).notify(notifId, builder.build())
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }
}
