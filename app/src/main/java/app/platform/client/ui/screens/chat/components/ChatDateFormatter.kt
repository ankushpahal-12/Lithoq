package app.platform.client.ui.screens.chat.components

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * WhatsApp-style date and time formatting utilities for messages,
 * date separators, and conversation lists.
 */
object ChatDateFormatter {

    /**
     * Formats the sent/received timestamp shown inside individual message bubbles (e.g. "10:32 AM").
     */
    fun formatMessageTime(millis: Long): String {
        if (millis <= 0) return "Just now"
        val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
        return sdf.format(Date(millis))
    }

    /**
     * Formats the calendar date separator pill rendered between message clusters:
     * - "TODAY" if message was sent on the current calendar day
     * - "YESTERDAY" if message was sent on the previous calendar day
     * - "MMMM d, yyyy" (e.g. "November 21, 2026") if sent 2 or more days ago
     */
    fun formatDateSeparator(millis: Long): String {
        if (millis <= 0) return "TODAY"

        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply { timeInMillis = millis }

        val isSameYear = now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
        val isSameDay = isSameYear && now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)

        if (isSameDay) {
            return "TODAY"
        }

        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        val isYesterday = yesterday.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
                yesterday.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)

        if (isYesterday) {
            return "YESTERDAY"
        }

        // Two or more days ago -> display calendar date (e.g. "November 21, 2026")
        return SimpleDateFormat("MMMM d, yyyy", Locale.getDefault()).format(Date(millis))
    }

    /**
     * Formats the timestamp shown on the conversation list in the main Chats tab:
     * - "h:mm a" if last message was sent today
     * - "Yesterday" if last message was sent yesterday
     * - "dd/MM/yyyy" if last message was sent 2 or more days ago
     */
    fun formatConversationTime(millis: Long): String {
        if (millis <= 0) return ""

        val now = Calendar.getInstance()
        val target = Calendar.getInstance().apply { timeInMillis = millis }

        val isSameYear = now.get(Calendar.YEAR) == target.get(Calendar.YEAR)
        val isSameDay = isSameYear && now.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)

        if (isSameDay) {
            return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))
        }

        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        val isYesterday = yesterday.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
                yesterday.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)

        if (isYesterday) {
            return "Yesterday"
        }

        return SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(millis))
    }

    /**
     * Checks if two epoch millisecond timestamps fall on the same calendar day.
     */
    fun isSameDay(time1: Long, time2: Long): Boolean {
        if (time1 <= 0 || time2 <= 0) return true
        val cal1 = Calendar.getInstance().apply { timeInMillis = time1 }
        val cal2 = Calendar.getInstance().apply { timeInMillis = time2 }
        return cal1.get(Calendar.YEAR) == cal2.get(Calendar.YEAR) &&
                cal1.get(Calendar.DAY_OF_YEAR) == cal2.get(Calendar.DAY_OF_YEAR)
    }
}
