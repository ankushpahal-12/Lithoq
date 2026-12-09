package app.platform.client.core.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import app.platform.client.MainActivity
import app.platform.client.core.call.service.CallCoordinator
import app.platform.client.repository.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles background notification actions directly from the Android notification shade:
 * - Inline Reply (RemoteInput) -> encrypts & dispatches PQXDH / TreeKEM reply via MessageRepository
 * - Mark as Read -> zeroes unread counters in SQLCipher, sends read receipts, and dismisses alert
 */
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_INLINE_REPLY = "app.platform.client.ACTION_CHAT_INLINE_REPLY"
        const val ACTION_MARK_AS_READ = "app.platform.client.ACTION_CHAT_MARK_AS_READ"
        const val ACTION_CALL_ANSWER = "app.platform.client.ACTION_CALL_ANSWER"
        const val ACTION_CALL_DECLINE = "app.platform.client.ACTION_CALL_DECLINE"
        const val ACTION_CALL_HANGUP = "app.platform.client.ACTION_CALL_HANGUP"
        const val ACTION_CALL_RETURN = "app.platform.client.ACTION_CALL_RETURN"
        const val EXTRA_CONVERSATION_ID = "extra_conversation_id"
        const val EXTRA_PEER_ACCOUNT_ID = "extra_peer_account_id"
        const val EXTRA_DISPLAY_NAME = "extra_display_name"
        const val EXTRA_IS_GROUP = "extra_is_group"
        const val EXTRA_CALL_ID = SovereignNotificationChannels.EXTRA_CALL_ID
        const val KEY_TEXT_REPLY = "key_chat_inline_reply_text"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val action = intent.action ?: return

        if (action == ACTION_CALL_ANSWER || action == ACTION_CALL_DECLINE ||
            action == ACTION_CALL_HANGUP || action == ACTION_CALL_RETURN
        ) {
            handleCallAction(appContext, action, intent.getStringExtra(EXTRA_CALL_ID).orEmpty())
            return
        }

        val conversationId = intent.getStringExtra(EXTRA_CONVERSATION_ID)?.takeIf { it.isNotBlank() } ?: return
        val peerAccountId = intent.getStringExtra(EXTRA_PEER_ACCOUNT_ID)?.takeIf { it.isNotBlank() } ?: conversationId

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val repo = MessageRepository()
                when (action) {
                    ACTION_MARK_AS_READ -> {
                        repo.markConversationAsRead(appContext, conversationId, peerAccountId)
                        PushNotificationCoordinator.notifyConversationMarkedRead(conversationId)
                        SovereignNotificationChannels.cancelChatNotification(appContext, conversationId)
                    }

                    ACTION_INLINE_REPLY -> {
                        val replyText = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(KEY_TEXT_REPLY)
                            ?.toString()
                            ?.trim()
                            .orEmpty()
                        if (replyText.isNotEmpty()) {
                            val sendRes = repo.sendMessage(
                                context = appContext,
                                conversationId = conversationId,
                                peerAccountId = peerAccountId,
                                text = replyText
                            )
                            if (sendRes.isSuccess) {
                                repo.markConversationAsRead(appContext, conversationId, peerAccountId)
                                PushNotificationCoordinator.notifyConversationMarkedRead(conversationId)
                                SovereignNotificationChannels.onInlineReplyDispatched(appContext, conversationId)
                            } else {
                                // DB or key custody locked in background: dismiss spinner & open chat to unlock
                                SovereignNotificationChannels.cancelChatNotification(appContext, conversationId)
                                launchConversationForUnlock(appContext, conversationId)
                            }
                        } else {
                            SovereignNotificationChannels.cancelChatNotification(appContext, conversationId)
                        }
                    }
                }
            } catch (_: Throwable) {
                SovereignNotificationChannels.cancelChatNotification(appContext, conversationId)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun handleCallAction(appContext: Context, action: String, callId: String) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val coordinator = CallCoordinator.getInstance(appContext)
                when (action) {
                    ACTION_CALL_ANSWER -> {
                        val answered = coordinator.answerIncomingCallFromNotification(callId)
                        launchCallScreen(appContext, callId)
                        if (!answered) {
                            coordinator.restoreFromMinimized()
                        }
                    }

                    ACTION_CALL_DECLINE -> {
                        coordinator.declineIncomingCall(callId.ifBlank { null })
                    }

                    ACTION_CALL_HANGUP -> {
                        coordinator.endCall(reason = "Notification hang up")
                    }

                    ACTION_CALL_RETURN -> {
                        coordinator.restoreFromMinimized()
                        launchCallScreen(appContext, callId)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun launchCallScreen(context: Context, callId: String) {
        try {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(SovereignNotificationChannels.EXTRA_OPEN_ACTIVE_CALL, true)
                putExtra(SovereignNotificationChannels.EXTRA_CALL_ID, callId)
            }
            context.startActivity(openIntent)
        } catch (_: Exception) {
        }
    }

    private fun launchConversationForUnlock(context: Context, conversationId: String) {
        try {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(SovereignNotificationChannels.EXTRA_OPEN_CONVERSATION_ID, conversationId)
            }
            context.startActivity(openIntent)
        } catch (_: Exception) {
        }
    }
}
