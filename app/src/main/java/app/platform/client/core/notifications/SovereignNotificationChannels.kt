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

    const val EXTRA_OPEN_CONVERSATION_ID = "extra_open_conversation_id"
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

        val messageWakeupChannel = NotificationChannel(
            CHANNEL_MESSAGES_WAKEUP,
            "Encrypted Message Wakeups",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Zero-knowledge wakeup cues when new encrypted envelopes arrive."
            setShowBadge(true)
        }

        val chatMessagesChannel = NotificationChannel(
            CHANNEL_CHAT_MESSAGES,
            "Chat Notifications",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Interactive chat notifications with inline Reply and Mark as Read."
            enableVibration(true)
            setShowBadge(true)
        }

        val securityAlertsChannel = NotificationChannel(
            CHANNEL_SECURITY_ALERTS,
            "Sovereign Security & Session Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "High-priority notifications for session revocations and security notices."
            enableVibration(true)
            setShowBadge(true)
        }

        val silentSyncChannel = NotificationChannel(
            CHANNEL_SILENT_SYNC,
            "Key Maintenance & Stream Status",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Quiet operational indicators for prekey replenishment and sync."
            setShowBadge(false)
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
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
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

        manager.createNotificationChannel(messageWakeupChannel)
        manager.createNotificationChannel(chatMessagesChannel)
        manager.createNotificationChannel(securityAlertsChannel)
        manager.createNotificationChannel(silentSyncChannel)
        manager.createNotificationChannel(incomingCallChannel)
        manager.createNotificationChannel(ongoingCallChannel)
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

    fun buildCallNotification(context: Context, spec: CallNotificationUiSpec): Notification {
        val appContext = context.applicationContext
        ensureChannels(appContext)

        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        val blindCaller = prefs.blindWakeupPreviewOnly || prefs.hideMessageContent
        val displayTitle = if (blindCaller) {
            "Lithoq"
        } else {
            spec.peerDisplayName.ifBlank { "Lithoq Call" }
        }
        val mediaNoun = if (spec.isVideo) "video call" else "call"
        val statusText = when {
            spec.isIncomingRinging ->
                if (blindCaller) "Incoming $mediaNoun • End-to-end encrypted" else "Incoming $mediaNoun"
            spec.isOutgoingRinging -> "Ringing… • End-to-end encrypted"
            else -> "End-to-end encrypted • Tap to return to $mediaNoun"
        }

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
            .setVisibility(
                if (spec.isIncomingRinging && !blindCaller) {
                    NotificationCompat.VISIBILITY_PUBLIC
                } else {
                    NotificationCompat.VISIBILITY_PRIVATE
                }
            )
            .setPriority(
                if (spec.isIncomingRinging) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_LOW
            )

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
        forceHidePreview: Boolean = false
    ): Boolean {
        val appContext = context.applicationContext
        val prefs = NotificationPreferencesManager.getPreferences(appContext)
        if (!prefs.notificationsEnabled || !prefs.chatNotificationsEnabled || !prefs.messageWakeupsEnabled) {
            return false
        }
        if (prefs.isMutedNow()) {
            return false
        }
        val chatCfg = ChatNotificationSettingsManager.getConfig(appContext, conversationId)
        if (chatCfg.isEffectivelyMuted()) {
            return false
        }
        if (PushNotificationCoordinator.isConversationVisible(conversationId)) {
            return false
        }
        if (!hasPostNotificationsPermission(appContext)) {
            return false
        }

        ensureChannels(appContext)

        val hideSenderAndContent = prefs.blindWakeupPreviewOnly
        val snapchatHideContent = !hideSenderAndContent && (prefs.hideMessageContent || chatCfg.hideMessageContent || forceHidePreview)

        val friendlyBody = when {
            app.platform.client.core.network.api.SovereignChunkCrypto.isBurnedViewOnceText(messageText) ->
                "Opened attachment"
            app.platform.client.core.network.api.SovereignChunkCrypto.isViewOnceSealed(messageText) ->
                "View-once attachment"
            messageText.startsWith("[MEDIA:audio/", ignoreCase = true) -> "Voice note"
            messageText.startsWith("[MEDIA:", ignoreCase = true) -> "Attachment"
            else -> messageText.ifBlank { "New message" }
        }

        val resolvedConvTitle = when {
            hideSenderAndBodyTitle(hideSenderAndContent) -> "Lithoq"
            conversationTitle.isNotBlank() -> conversationTitle
            else -> senderDisplayName.ifBlank { "Chat" }
        }
        val resolvedSenderLabel = when {
            hideSenderAndContent -> "Lithoq"
            isGroup -> senderDisplayName.ifBlank { resolvedConvTitle }
            else -> resolvedConvTitle
        }
        val displayBody = when {
            hideSenderAndContent -> "New message"
            snapchatHideContent -> "New message"
            else -> friendlyBody
        }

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
        val builder = NotificationCompat.Builder(appContext, CHANNEL_CHAT_MESSAGES)
            .setSmallIcon(smallIcon)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setOnlyAlertOnce(false)
            .setSilent(!prefs.soundAndVibrationEnabled || !chatCfg.soundEnabled)
            .setContentIntent(contentPendingIntent)
            .addAction(replyAction)
            .addAction(markReadAction)

        if (hideSenderAndContent || snapchatHideContent) {
            // Snapchat-style / Private Mode: show notification without revealing message body text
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
        val hideBody = prefs.blindWakeupPreviewOnly || (!isSecurityAlert && prefs.hideMessageContent)
        val safeTitle = when {
            prefs.blindWakeupPreviewOnly && !isSecurityAlert -> "Lithoq"
            else -> title.ifBlank { "Lithoq" }
        }
        val safeBody = when {
            hideBody && !isSecurityAlert ->
                "New encrypted activity — tap to synchronize safely"
            prefs.blindWakeupPreviewOnly && isSecurityAlert ->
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
}
