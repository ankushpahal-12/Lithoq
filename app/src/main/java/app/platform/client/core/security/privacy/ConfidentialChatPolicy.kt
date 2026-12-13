package app.platform.client.core.security.privacy

/**
 * Shared E2EE wire codec and WhatsApp-style user copy for Per-Chat Confidentiality Lock.
 *
 * Supports:
 * 1. Encrypted policy control packets synced over 1:1 Double Ratchet or Group TreeKEM channels.
 * 2. Immutable per-message confidential tags so previously locked messages remain protected
 *    even after a chat's confidential toggle is turned off for future messages.
 */
object ConfidentialChatPolicy {

    private const val CONTROL_PREFIX = "__LITHOQ_CTL_CONFIDENTIAL_V1__:"
    private const val MESSAGE_TAG_PREFIX = "__LITHOQ_MSG_CONF_V1__:"

    data class ConfidentialPolicyControl(
        val enabled: Boolean,
        val updatedAt: Long
    )

    data class UnwrappedInboundPayload(
        val cleanContent: String,
        val isTaggedConfidential: Boolean,
        val policyControl: ConfidentialPolicyControl?
    )

    fun encodePolicyControl(
        enabled: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    ): String {
        val flag = if (enabled) "1" else "0"
        return "$CONTROL_PREFIX$flag:$updatedAt"
    }

    fun wrapOutboundContent(
        plainContent: String,
        isConfidentialThread: Boolean
    ): String {
        if (!isConfidentialThread) return plainContent
        if (plainContent.startsWith(CONTROL_PREFIX) || plainContent.startsWith(MESSAGE_TAG_PREFIX)) {
            return plainContent
        }
        return MESSAGE_TAG_PREFIX + plainContent
    }

    fun unwrapInboundContent(rawPlaintext: String): UnwrappedInboundPayload {
        if (rawPlaintext.startsWith(CONTROL_PREFIX)) {
            val remainder = rawPlaintext.removePrefix(CONTROL_PREFIX)
            val parts = remainder.split(":", limit = 2)
            val enabled = parts.getOrNull(0) == "1"
            val updatedAt = parts.getOrNull(1)?.toLongOrNull() ?: System.currentTimeMillis()
            return UnwrappedInboundPayload(
                cleanContent = "",
                isTaggedConfidential = false,
                policyControl = ConfidentialPolicyControl(enabled = enabled, updatedAt = updatedAt)
            )
        }
        if (rawPlaintext.startsWith(MESSAGE_TAG_PREFIX)) {
            return UnwrappedInboundPayload(
                cleanContent = rawPlaintext.removePrefix(MESSAGE_TAG_PREFIX),
                isTaggedConfidential = true,
                policyControl = null
            )
        }
        return UnwrappedInboundPayload(
            cleanContent = rawPlaintext,
            isTaggedConfidential = false,
            policyControl = null
        )
    }

    fun isProtected(conversationIsConfidential: Boolean, messageIsConfidential: Boolean): Boolean {
        return conversationIsConfidential || messageIsConfidential
    }

    /**
     * Authorizes Confidential Chat policy mutations strictly for verified group OWNER or ADMIN members.
     * Fails closed when the group roster is empty or the sender is absent from the roster.
     */
    fun canSenderManageGroupPolicy(
        rosterRolesByAccountId: Map<String, String>,
        senderAccountId: String
    ): Boolean {
        if (rosterRolesByAccountId.isEmpty() || senderAccountId.isBlank()) return false
        val role = rosterRolesByAccountId.entries
            .firstOrNull { it.key.equals(senderAccountId.trim(), ignoreCase = true) }
            ?.value
            ?: return false
        return role.equals("OWNER", ignoreCase = true) || role.equals("ADMIN", ignoreCase = true)
    }

    fun formatSystemNotice(
        isEnabled: Boolean,
        isFromSelf: Boolean,
        actorLabel: String = ""
    ): String {
        val cleanActor = actorLabel.trim().ifBlank { "This contact" }
        return when {
            isEnabled && isFromSelf ->
                "You turned on Confidential chat. New messages can't be copied, forwarded, or saved."
            isEnabled ->
                "$cleanActor turned on Confidential chat. New messages can't be copied, forwarded, or saved."
            isFromSelf ->
                "You turned off Confidential chat for new messages. Earlier messages stay protected."
            else ->
                "$cleanActor turned off Confidential chat for new messages. Earlier messages stay protected."
        }
    }

    fun formatSettingSubtitle(isEnabled: Boolean): String {
        return if (isEnabled) {
            "On • Messages and media stay in this chat"
        } else {
            "Allow copying, forwarding, and saving media"
        }
    }
}
