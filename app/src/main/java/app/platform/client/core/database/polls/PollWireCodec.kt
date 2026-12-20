package app.platform.client.core.database.polls

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class PollOptionWirePayload(
    val id: String,
    val label: String,
    val addedBy: String = ""
)

@Serializable
data class PollWirePayload(
    val pollId: String,
    val creatorAccountId: String,
    val creatorRole: String = "MEMBER",
    val mode: String = "CHOICE",
    val choiceCap: Int = 1,
    val question: String,
    val visibility: String = "OWNER_AND_ADMINS",
    val shield: String = "NONE",
    val closeRule: String = "MANUAL",
    val closeAtMs: Long = 0L,
    val quorumTarget: Int = 0,
    val eligibility: String = "ALL",
    val snapshotMemberIds: List<String> = emptyList(),
    val allowChange: Boolean = true,
    val allowSuggest: Boolean = false,
    val autoPin: Boolean = false,
    val verifiedOnly: Boolean = false,
    val redactPreview: Boolean = false,
    val shuffle: Boolean = false,
    val allowNote: Boolean = true,
    val createdAtMs: Long = 0L,
    val options: List<PollOptionWirePayload>
)

@Serializable
data class PollVoteWirePayload(
    val pollId: String,
    val optionIds: List<String>,
    val note: String = "",
    val voteSeq: Long = 1L,
    val updatedAtMs: Long = 0L
)

@Serializable
data class PollSuggestOptionWirePayload(
    val pollId: String,
    val optionId: String,
    val label: String,
    val createdAtMs: Long = 0L
)

@Serializable
data class PollCloseWirePayload(
    val pollId: String,
    val closedAtMs: Long = 0L
)

/**
 * Deterministic wire codec for E2EE poll creation messages (`[[LQPOLL:1|...]]`) and
 * silent encrypted control packets (`[[LQVOTE:1|...]]`, `[[LQPOLL_OPT:1|...]]`,
 * `[[LQPOLL_CLOSE:1|...]]`).
 */
object PollWireCodec {

    const val POLL_PREFIX = "[[LQPOLL:1|"
    const val VOTE_PREFIX = "[[LQVOTE:1|"
    const val SUGGEST_PREFIX = "[[LQPOLL_OPT:1|"
    const val CLOSE_PREFIX = "[[LQPOLL_CLOSE:1|"
    const val WIRE_SUFFIX = "]]"

    const val PULSE_OPT_YES = "YES"
    const val PULSE_OPT_NEU = "NEU"
    const val PULSE_OPT_NO = "NO"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    fun isPollMessage(rawContent: String?): Boolean {
        val t = rawContent?.trim().orEmpty()
        return t.startsWith(POLL_PREFIX) && t.endsWith(WIRE_SUFFIX)
    }

    fun isPollControlPacket(rawContent: String?): Boolean {
        val t = rawContent?.trim().orEmpty()
        if (!t.endsWith(WIRE_SUFFIX)) return false
        return t.startsWith(VOTE_PREFIX) ||
            t.startsWith(SUGGEST_PREFIX) ||
            t.startsWith(CLOSE_PREFIX)
    }

    fun encodePoll(payload: PollWirePayload): String {
        val sanitized = sanitizePollPayload(payload)
        return POLL_PREFIX + json.encodeToString(sanitized) + WIRE_SUFFIX
    }

    fun decodePoll(rawContent: String?): PollWirePayload? {
        val t = rawContent?.trim().orEmpty()
        if (!isPollMessage(t)) return null
        val jsonBody = t.substring(POLL_PREFIX.length, t.length - WIRE_SUFFIX.length).trim()
        if (jsonBody.isEmpty()) return null
        return runCatching {
            val parsed = json.decodeFromString(PollWirePayload.serializer(), jsonBody)
            if (parsed.pollId.isBlank() || parsed.question.isBlank()) return null
            sanitizePollPayload(parsed)
        }.getOrNull()
    }

    fun encodeVote(payload: PollVoteWirePayload): String {
        val sanitized = payload.copy(
            pollId = payload.pollId.trim(),
            optionIds = payload.optionIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(PollLimits.MAX_OPTIONS),
            note = payload.note.trim().take(PollLimits.MAX_NOTE_LEN),
            voteSeq = payload.voteSeq.coerceAtLeast(1L)
        )
        return VOTE_PREFIX + json.encodeToString(sanitized) + WIRE_SUFFIX
    }

    fun decodeVote(rawContent: String?): PollVoteWirePayload? {
        val t = rawContent?.trim().orEmpty()
        if (!t.startsWith(VOTE_PREFIX) || !t.endsWith(WIRE_SUFFIX)) return null
        val jsonBody = t.substring(VOTE_PREFIX.length, t.length - WIRE_SUFFIX.length).trim()
        return runCatching {
            val parsed = json.decodeFromString(PollVoteWirePayload.serializer(), jsonBody)
            if (parsed.pollId.isBlank()) return null
            parsed.copy(
                pollId = parsed.pollId.trim(),
                optionIds = parsed.optionIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(PollLimits.MAX_OPTIONS),
                note = parsed.note.trim().take(PollLimits.MAX_NOTE_LEN),
                voteSeq = parsed.voteSeq.coerceAtLeast(1L)
            )
        }.getOrNull()
    }

    fun encodeSuggestOption(payload: PollSuggestOptionWirePayload): String {
        val sanitized = payload.copy(
            pollId = payload.pollId.trim(),
            optionId = payload.optionId.trim(),
            label = payload.label.trim().take(PollLimits.MAX_OPTION_LEN)
        )
        return SUGGEST_PREFIX + json.encodeToString(sanitized) + WIRE_SUFFIX
    }

    fun decodeSuggestOption(rawContent: String?): PollSuggestOptionWirePayload? {
        val t = rawContent?.trim().orEmpty()
        if (!t.startsWith(SUGGEST_PREFIX) || !t.endsWith(WIRE_SUFFIX)) return null
        val jsonBody = t.substring(SUGGEST_PREFIX.length, t.length - WIRE_SUFFIX.length).trim()
        return runCatching {
            val parsed = json.decodeFromString(PollSuggestOptionWirePayload.serializer(), jsonBody)
            if (parsed.pollId.isBlank() || parsed.optionId.isBlank() || parsed.label.isBlank()) return null
            parsed.copy(
                pollId = parsed.pollId.trim(),
                optionId = parsed.optionId.trim(),
                label = parsed.label.trim().take(PollLimits.MAX_OPTION_LEN)
            )
        }.getOrNull()
    }

    fun encodeClose(payload: PollCloseWirePayload): String {
        return CLOSE_PREFIX + json.encodeToString(payload.copy(pollId = payload.pollId.trim())) + WIRE_SUFFIX
    }

    fun decodeClose(rawContent: String?): PollCloseWirePayload? {
        val t = rawContent?.trim().orEmpty()
        if (!t.startsWith(CLOSE_PREFIX) || !t.endsWith(WIRE_SUFFIX)) return null
        val jsonBody = t.substring(CLOSE_PREFIX.length, t.length - WIRE_SUFFIX.length).trim()
        return runCatching {
            val parsed = json.decodeFromString(PollCloseWirePayload.serializer(), jsonBody)
            if (parsed.pollId.isBlank()) return null
            parsed.copy(pollId = parsed.pollId.trim())
        }.getOrNull()
    }

    /**
     * Renders a human-safe summary for chat previews, reply quotes, search snippets,
     * and OS notifications so raw `[[LQPOLL:1|...]]` metadata never leaks into UI strings.
     */
    fun plainSummary(
        rawContent: String?,
        forceConfidential: Boolean = false
    ): String {
        val parsed = decodePoll(rawContent) ?: return rawContent.orEmpty()
        if (forceConfidential || parsed.redactPreview) {
            return "Confidential poll"
        }
        return "Poll: ${parsed.question}"
    }

    fun shouldRedactOutsideChat(rawContent: String?): Boolean {
        val parsed = decodePoll(rawContent) ?: return false
        return parsed.redactPreview
    }

    fun copyableText(rawContent: String?): String {
        val parsed = decodePoll(rawContent) ?: return rawContent.orEmpty()
        val lines = mutableListOf(parsed.question)
        parsed.options.forEachIndexed { idx, opt ->
            lines.add("${idx + 1}. ${opt.label}")
        }
        return lines.joinToString("\n")
    }

    fun pulseDefaultOptions(creatorAccountId: String = ""): List<PollOptionWirePayload> = listOf(
        PollOptionWirePayload(id = PULSE_OPT_YES, label = "Approve", addedBy = creatorAccountId),
        PollOptionWirePayload(id = PULSE_OPT_NEU, label = "Neutral", addedBy = creatorAccountId),
        PollOptionWirePayload(id = PULSE_OPT_NO, label = "Object", addedBy = creatorAccountId)
    )

    private fun sanitizePollPayload(payload: PollWirePayload): PollWirePayload {
        val mode = PollMode.fromWire(payload.mode)
        val cleanQuestion = payload.question.trim().take(PollLimits.MAX_QUESTION_LEN)
        val cleanOptions = if (mode == PollMode.PULSE) {
            pulseDefaultOptions(payload.creatorAccountId)
        } else {
            payload.options
                .mapNotNull { opt ->
                    val label = opt.label.trim().take(PollLimits.MAX_OPTION_LEN)
                    val id = opt.id.trim()
                    if (id.isBlank() || label.isBlank()) null
                    else PollOptionWirePayload(id = id, label = label, addedBy = opt.addedBy.trim())
                }
                .distinctBy { it.id }
                .take(PollLimits.MAX_OPTIONS)
        }
        val effectiveCap = when (mode) {
            PollMode.PULSE -> 1
            PollMode.RANKED -> minOf(3, cleanOptions.size.coerceAtLeast(1))
            PollMode.CHOICE -> payload.choiceCap.coerceIn(0, cleanOptions.size.coerceAtLeast(1))
        }
        return payload.copy(
            pollId = payload.pollId.trim(),
            creatorAccountId = payload.creatorAccountId.trim(),
            creatorRole = payload.creatorRole.trim().uppercase().ifBlank { "MEMBER" },
            mode = mode.wireValue,
            choiceCap = effectiveCap,
            question = cleanQuestion,
            visibility = PollVisibilityRule.fromWire(payload.visibility).wireValue,
            shield = PollShieldMode.fromWire(payload.shield).wireValue,
            closeRule = PollCloseRule.fromWire(payload.closeRule).wireValue,
            quorumTarget = payload.quorumTarget.coerceIn(0, 500),
            eligibility = PollEligibility.fromWire(payload.eligibility).wireValue,
            snapshotMemberIds = payload.snapshotMemberIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            allowSuggest = if (mode == PollMode.PULSE) false else payload.allowSuggest,
            options = cleanOptions
        )
    }
}
