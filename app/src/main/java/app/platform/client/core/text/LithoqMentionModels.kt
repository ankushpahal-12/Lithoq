package app.platform.client.core.text

import androidx.compose.runtime.Immutable

/**
 * Target classification for E2EE @mentions inside group chats.
 */
enum class MentionTargetType(val wireCode: String) {
    USER("U"),
    OWNER("O"),
    ADMINS("A"),
    EVERYONE("E");

    companion object {
        fun fromWireCode(code: String?): MentionTargetType? {
            return entries.firstOrNull { it.wireCode.equals(code?.trim(), ignoreCase = true) }
        }
    }
}

/**
 * Structured E2EE mention span riding out-of-band in [[LQRT:2|...]] envelopes.
 */
@Immutable
data class LithoqMentionSpan(
    val start: Int,
    val end: Int,
    val targetType: MentionTargetType,
    val targetAccountId: String = "",
    val targetUsername: String = ""
)

/**
 * Autocomplete item displayed in the floating @ mention strip above the composer.
 */
@Immutable
data class MentionSuggestion(
    val id: String,
    val insertToken: String,
    val displayTitle: String,
    val subtitle: String,
    val targetType: MentionTargetType,
    val targetAccountId: String = "",
    val targetUsername: String = "",
    val roleLabel: String = "",
    val initials: String = "",
    val avatarBgColor: Long = 0xFFE6F4F8,
    val avatarTextColor: Long = 0xFF1E758C
)

/**
 * Active @token match detected at the current composer cursor position.
 */
@Immutable
data class MentionQueryMatch(
    val atIndex: Int,
    val replaceEnd: Int,
    val query: String
)

/**
 * Pure JVM helper for @query cursor detection and E2EE mention viewer targeting.
 */
object LithoqMentionMatcher {

    fun detectActiveMentionQuery(text: String, cursorIndex: Int): MentionQueryMatch? {
        if (text.isEmpty()) return null
        val safeCursor = cursorIndex.coerceIn(0, text.length)
        if (safeCursor == 0) return null

        var i = safeCursor - 1
        while (i >= 0) {
            val ch = text[i]
            if (ch == '@') {
                // Only treat '@' as a mention trigger if preceded by start-of-string or a non-identifier boundary
                // (prevents triggering inside email addresses like alex@example or john.doe@example).
                val validBoundary = if (i == 0) {
                    true
                } else {
                    val prev = text[i - 1]
                    !prev.isLetterOrDigit() && prev != '_' && prev != '.'
                }
                if (!validBoundary) return null

                val query = text.substring(i + 1, safeCursor)
                if (!isValidHandleChars(query)) return null

                var end = safeCursor
                while (end < text.length && isValidHandleChar(text[end])) {
                    end++
                }
                return MentionQueryMatch(
                    atIndex = i,
                    replaceEnd = end,
                    query = query
                )
            }
            if (!isValidHandleChar(ch)) {
                return null
            }
            i--
        }
        return null
    }

    fun doesMentionTargetViewer(
        mentions: List<LithoqMentionSpan>,
        viewerAccountId: String?,
        viewerUsername: String?,
        viewerGroupRole: String?,
        isGroup: Boolean,
        isOutgoing: Boolean
    ): Boolean {
        if (!isGroup || isOutgoing || mentions.isEmpty()) return false
        val cleanId = viewerAccountId?.trim()?.uppercase().orEmpty()
        val cleanHandle = viewerUsername?.trim()?.removePrefix("@")?.lowercase().orEmpty()
        val cleanRole = viewerGroupRole?.trim()?.uppercase().orEmpty()

        return mentions.any { mention ->
            when (mention.targetType) {
                MentionTargetType.EVERYONE -> true
                MentionTargetType.OWNER -> cleanRole == "OWNER"
                MentionTargetType.ADMINS -> cleanRole == "OWNER" || cleanRole == "ADMIN"
                MentionTargetType.USER -> {
                    val targetId = mention.targetAccountId.trim().uppercase()
                    val targetUser = mention.targetUsername.trim().removePrefix("@").lowercase()
                    (targetId.isNotBlank() && cleanId.isNotBlank() && targetId == cleanId) ||
                        (targetUser.isNotBlank() && cleanHandle.isNotBlank() && targetUser == cleanHandle)
                }
            }
        }
    }

    /**
     * Evaluates whether an encoded persisted message body targets the local viewer, avoiding
     * rich-text decoding and group role queries when unnecessary (1:1, outgoing, poll, blocked).
     */
    fun evaluateRawContentTargetsViewer(
        rawContent: String,
        viewerAccountId: String?,
        viewerUsername: String?,
        isGroup: Boolean,
        isOutgoing: Boolean,
        isPollPacket: Boolean = false,
        isBlockedSender: Boolean = false,
        resolveViewerGroupRole: () -> String?
    ): Boolean {
        if (!isGroup || isOutgoing || isPollPacket || isBlockedSender || rawContent.isBlank()) return false
        val mentions = LithoqRichTextCodec.decode(rawContent).mentions
        if (mentions.isEmpty()) return false
        val needsRole = mentions.any {
            it.targetType == MentionTargetType.OWNER || it.targetType == MentionTargetType.ADMINS
        }
        val viewerRole = if (needsRole) resolveViewerGroupRole() else null
        return doesMentionTargetViewer(
            mentions = mentions,
            viewerAccountId = viewerAccountId,
            viewerUsername = viewerUsername,
            viewerGroupRole = viewerRole,
            isGroup = true,
            isOutgoing = false
        )
    }

    private fun isValidHandleChars(s: String): Boolean = s.all { isValidHandleChar(it) }

    private fun isValidHandleChar(ch: Char): Boolean {
        return ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_'
    }
}
