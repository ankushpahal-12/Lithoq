package app.platform.client.ui.screens.chat.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import app.platform.client.repository.MessageRepository
import app.platform.client.ui.screens.chat.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Message Action Types supported in the long-press bottom sheet.
 */
enum class MessageActionType {
    REPLY,
    FORWARD,
    COPY,
    STAR,
    PIN,
    INFO,
    DELETE
}

/**
 * Controller and domain logic helper for message long-press actions.
 * Interacts directly with Android OS services (clipboard, share intents)
 * and SQLite/SQLCipher persistent database via MessageRepository.
 */
object MessageFunctions {

    /**
     * Copies message text directly to the system clipboard and notifies the user.
     */
    fun copyMessageText(context: Context, text: String, showToast: Boolean = true) {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = ClipData.newPlainText("Lithoq Message", text)
            clipboard?.setPrimaryClip(clip)
            if (showToast) {
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {}
    }

    /**
     * Forwards or shares message content to other applications or conversations.
     */
    fun forwardOrShareMessage(context: Context, text: String) {
        try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val shareIntent = Intent.createChooser(sendIntent, "Forward message via").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(shareIntent)
        } catch (_: Exception) {}
    }

    /**
     * Toggles the starred status of a message in local SQLCipher DB.
     */
    suspend fun toggleStar(
        context: Context,
        messageId: String,
        currentStarred: Boolean,
        repository: MessageRepository = MessageRepository()
    ): Boolean = withContext(Dispatchers.IO) {
        val newStarred = !currentStarred
        val success = repository.toggleStarMessage(context, messageId, newStarred)
        withContext(Dispatchers.Main) {
            val msg = if (newStarred) "Message starred" else "Message unstarred"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        success
    }

    /**
     * Toggles the pinned status of a message in local SQLCipher DB.
     * When pinned, any other message previously pinned in this conversation is automatically unpinned.
     */
    suspend fun togglePin(
        context: Context,
        conversationId: String,
        messageId: String,
        currentPinned: Boolean,
        repository: MessageRepository = MessageRepository()
    ): Boolean = withContext(Dispatchers.IO) {
        val newPinned = !currentPinned
        val success = repository.togglePinMessage(context, conversationId, messageId, newPinned)
        withContext(Dispatchers.Main) {
            val msg = if (newPinned) "Message pinned to chat" else "Message unpinned"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        success
    }

    /**
     * Deletes a message from local SQLCipher DB, and optionally notifies the network for pop-and-shred.
     */
    suspend fun deleteMessage(
        context: Context,
        conversationId: String,
        messageId: String,
        forEveryone: Boolean,
        repository: MessageRepository = MessageRepository()
    ): Boolean = withContext(Dispatchers.IO) {
        val success = repository.deleteMessage(context, conversationId, messageId, forEveryone)
        withContext(Dispatchers.Main) {
            val msg = if (forEveryone) "Deleted for everyone" else "Deleted for you"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
        success
    }

    /**
     * Fetches the currently pinned message for the given conversation.
     */
    suspend fun getPinnedMessage(
        context: Context,
        conversationId: String,
        repository: MessageRepository = MessageRepository()
    ): ChatMessage? = withContext(Dispatchers.IO) {
        repository.getPinnedMessage(context, conversationId)
    }
}
