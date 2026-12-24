package app.platform.client.core.text

import androidx.compose.runtime.Immutable

/**
 * Bitmask flags for Lithoq's native rich-text formatting spans.
 * Bold (1) and Italic (2) combine into Bold + Italic (3) cleanly with no delimiter collisions.
 */
object LithoqStyleFlag {
    const val BOLD: Int = 1
    const val ITALIC: Int = 2
    const val ALL_MASK: Int = BOLD or ITALIC
}

@Immutable
data class LithoqTextSpan(
    val start: Int,
    val end: Int,
    val flags: Int
)

@Immutable
data class LithoqDecodedText(
    val body: String,
    val spans: List<LithoqTextSpan>,
    val mentions: List<LithoqMentionSpan> = emptyList()
)

/**
 * Codec and span algebra for Lithoq's E2EE rich-text & @mention envelopes:
 * - [[LQRT:1|start:end:flags,...]]body (bold/italic only)
 * - [[LQRT:2|spansSpec|mentionsSpec]]body (bold/italic + structured @mentions)
 *
 * Metadata travels inside the encrypted message payload outside the visible body text,
 * keeping URLs, underscores, math expressions, notifications, search, and copy behavior clean.
 */
object LithoqRichTextCodec {
    private const val WIRE_PREFIX = "[[LQRT:1|"
    private const val WIRE_PREFIX_V2 = "[[LQRT:2|"
    private const val WIRE_SUFFIX = "]]"

    private fun isSpecialProtocolPayload(text: String): Boolean {
        return text.startsWith("[MEDIA:", ignoreCase = true) ||
            text.startsWith("[VIEW_ONCE_BURNED:", ignoreCase = true) ||
            text.startsWith("[MEDIA_VIEW_ONCE_BURNED:", ignoreCase = true) ||
            text.startsWith("[[LQPOLL:", ignoreCase = true)
    }

    fun encode(
        body: String,
        spans: List<LithoqTextSpan>,
        mentions: List<LithoqMentionSpan> = emptyList()
    ): String {
        if (body.isEmpty() || isSpecialProtocolPayload(body)) return body
        val cleanSpans = normalizeSpans(spans, body.length)
        val cleanMentions = normalizeMentions(mentions, body)
        if (cleanSpans.isEmpty() && cleanMentions.isEmpty()) return body

        val spansSpec = cleanSpans.joinToString(separator = ",") { "${it.start}:${it.end}:${it.flags}" }
        if (cleanMentions.isEmpty()) {
            return "$WIRE_PREFIX$spansSpec$WIRE_SUFFIX$body"
        }
        val mentionsSpec = cleanMentions.joinToString(separator = ",") { m ->
            val safeId = sanitizeWireField(m.targetAccountId)
            val safeUser = sanitizeWireField(m.targetUsername.removePrefix("@"))
            "${m.start}:${m.end}:${m.targetType.wireCode}:$safeId:$safeUser"
        }
        return "$WIRE_PREFIX_V2$spansSpec|$mentionsSpec$WIRE_SUFFIX$body"
    }

    fun decode(raw: String): LithoqDecodedText {
        if (isSpecialProtocolPayload(raw)) {
            return LithoqDecodedText(body = raw, spans = emptyList(), mentions = emptyList())
        }
        return when {
            raw.startsWith(WIRE_PREFIX_V2) -> decodeV2(raw)
            raw.startsWith(WIRE_PREFIX) -> decodeV1(raw)
            else -> LithoqDecodedText(body = raw, spans = emptyList(), mentions = emptyList())
        }
    }

    private fun decodeV1(raw: String): LithoqDecodedText {
        val closeIdx = raw.indexOf(WIRE_SUFFIX, startIndex = WIRE_PREFIX.length)
        if (closeIdx < 0) {
            return LithoqDecodedText(body = raw, spans = emptyList(), mentions = emptyList())
        }
        val spec = raw.substring(WIRE_PREFIX.length, closeIdx)
        val body = raw.substring(closeIdx + WIRE_SUFFIX.length)
        val parsed = parseSpanSpec(spec, body.length)
        return LithoqDecodedText(
            body = body,
            spans = normalizeSpans(parsed, body.length),
            mentions = emptyList()
        )
    }

    private fun decodeV2(raw: String): LithoqDecodedText {
        val closeIdx = raw.indexOf(WIRE_SUFFIX, startIndex = WIRE_PREFIX_V2.length)
        if (closeIdx < 0) {
            return LithoqDecodedText(body = raw, spans = emptyList(), mentions = emptyList())
        }
        val payload = raw.substring(WIRE_PREFIX_V2.length, closeIdx)
        val pipeIdx = payload.indexOf('|')
        if (pipeIdx < 0) {
            return LithoqDecodedText(body = raw, spans = emptyList(), mentions = emptyList())
        }
        val spansSpec = payload.substring(0, pipeIdx)
        val mentionsSpec = payload.substring(pipeIdx + 1)
        val body = raw.substring(closeIdx + WIRE_SUFFIX.length)

        val parsedSpans = parseSpanSpec(spansSpec, body.length)
        val parsedMentions = parseMentionSpec(mentionsSpec, body)
        return LithoqDecodedText(
            body = body,
            spans = normalizeSpans(parsedSpans, body.length),
            mentions = normalizeMentions(parsedMentions, body)
        )
    }

    private fun parseSpanSpec(spec: String, maxLen: Int): List<LithoqTextSpan> {
        if (spec.isBlank()) return emptyList()
        val parsed = mutableListOf<LithoqTextSpan>()
        for (token in spec.split(',')) {
            val parts = token.split(':')
            if (parts.size != 3) continue
            val start = parts[0].toIntOrNull() ?: continue
            val end = parts[1].toIntOrNull() ?: continue
            val flags = (parts[2].toIntOrNull() ?: continue) and LithoqStyleFlag.ALL_MASK
            if (start >= 0 && end > start && end <= maxLen && flags != 0) {
                parsed.add(LithoqTextSpan(start = start, end = end, flags = flags))
            }
        }
        return parsed
    }

    private fun parseMentionSpec(spec: String, body: String): List<LithoqMentionSpan> {
        if (spec.isBlank() || body.isEmpty()) return emptyList()
        val parsed = mutableListOf<LithoqMentionSpan>()
        for (token in spec.split(',')) {
            val parts = token.split(':')
            if (parts.size != 5) continue
            val start = parts[0].toIntOrNull() ?: continue
            val end = parts[1].toIntOrNull() ?: continue
            val targetType = MentionTargetType.fromWireCode(parts[2]) ?: continue
            val targetId = unsanitizeWireField(parts[3])
            val targetUser = unsanitizeWireField(parts[4])
            if (start >= 0 && end > start && end <= body.length) {
                parsed.add(
                    LithoqMentionSpan(
                        start = start,
                        end = end,
                        targetType = targetType,
                        targetAccountId = targetId,
                        targetUsername = targetUser
                    )
                )
            }
        }
        return parsed
    }

    fun plainText(raw: String): String = decode(raw).body

    fun stripMentionsForForward(raw: String): String {
        val decoded = decode(raw)
        if (decoded.mentions.isEmpty()) return raw
        return encode(decoded.body, decoded.spans, emptyList())
    }

    fun trimAndEncode(
        body: String,
        spans: List<LithoqTextSpan>,
        mentions: List<LithoqMentionSpan> = emptyList()
    ): String {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return ""
        val leadingTrim = body.length - body.trimStart().length
        val shiftedSpans = spans.mapNotNull { span ->
            val s = (span.start - leadingTrim).coerceIn(0, trimmed.length)
            val e = (span.end - leadingTrim).coerceIn(0, trimmed.length)
            val f = span.flags and LithoqStyleFlag.ALL_MASK
            if (e > s && f != 0) LithoqTextSpan(s, e, f) else null
        }
        val shiftedMentions = mentions.mapNotNull { m ->
            val s = m.start - leadingTrim
            val e = m.end - leadingTrim
            if (s >= 0 && e <= trimmed.length && e > s + 1 && trimmed[s] == '@') {
                m.copy(start = s, end = e)
            } else {
                null
            }
        }
        return encode(trimmed, shiftedSpans, shiftedMentions)
    }

    fun normalizeMentions(
        rawMentions: List<LithoqMentionSpan>,
        body: String
    ): List<LithoqMentionSpan> {
        if (body.isEmpty() || rawMentions.isEmpty()) return emptyList()
        val maxLen = body.length
        val sorted = rawMentions
            .filter { m ->
                m.start >= 0 &&
                    m.end <= maxLen &&
                    m.end > m.start + 1 &&
                    body[m.start] == '@' &&
                    !body.substring(m.start, m.end).any { it.isWhitespace() } &&
                    (m.start == 0 || (!body[m.start - 1].isLetterOrDigit() && body[m.start - 1] != '_' && body[m.start - 1] != '.')) &&
                    (m.end == maxLen || (!body[m.end].isLetterOrDigit() && body[m.end] != '_'))
            }
            .sortedWith(compareBy<LithoqMentionSpan> { it.start }.thenBy { it.end })

        val deduped = mutableListOf<LithoqMentionSpan>()
        var lastEnd = 0
        for (m in sorted) {
            if (m.start >= lastEnd) {
                deduped.add(
                    m.copy(
                        targetAccountId = m.targetAccountId.trim(),
                        targetUsername = m.targetUsername.trim().removePrefix("@")
                    )
                )
                lastEnd = m.end
            }
        }
        return deduped
    }

    fun remapMentionsForTextEdit(
        oldText: String,
        newText: String,
        oldMentions: List<LithoqMentionSpan>
    ): List<LithoqMentionSpan> {
        if (oldText == newText) return normalizeMentions(oldMentions, newText)
        if (oldMentions.isEmpty() || newText.isEmpty()) return emptyList()

        val oldLen = oldText.length
        val newLen = newText.length
        val minLen = minOf(oldLen, newLen)

        var prefixLen = 0
        while (prefixLen < minLen && oldText[prefixLen] == newText[prefixLen]) {
            prefixLen++
        }

        var suffixLen = 0
        val maxSuffix = minLen - prefixLen
        while (suffixLen < maxSuffix && oldText[oldLen - 1 - suffixLen] == newText[newLen - 1 - suffixLen]) {
            suffixLen++
        }

        val editStart = prefixLen
        val oldEditEnd = oldLen - suffixLen
        val newEditEnd = newLen - suffixLen
        val delta = newEditEnd - oldEditEnd

        val result = mutableListOf<LithoqMentionSpan>()
        for (m in normalizeMentions(oldMentions, oldText)) {
            when {
                // Entire edit occurred strictly at or after the end of this mention
                m.end <= editStart -> {
                    val tokenBefore = oldText.substring(m.start, m.end)
                    if (m.end <= newLen && newText.substring(m.start, m.end) == tokenBefore) {
                        result.add(m)
                    }
                }
                // Entire edit occurred strictly before or at the start of this mention (and didn't delete into it)
                m.start >= oldEditEnd -> {
                    val shiftedStart = m.start + delta
                    val shiftedEnd = m.end + delta
                    val tokenBefore = oldText.substring(m.start, m.end)
                    if (shiftedStart >= 0 && shiftedEnd <= newLen &&
                        newText.substring(shiftedStart, shiftedEnd) == tokenBefore
                    ) {
                        result.add(m.copy(start = shiftedStart, end = shiftedEnd))
                    }
                }
                // Edit modified inside or touching characters within this mention token -> drop span cleanly
            }
        }
        return normalizeMentions(result, newText)
    }

    private fun sanitizeWireField(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        return clean
            .replace("%", "%25")
            .replace(":", "%3A")
            .replace(",", "%2C")
            .replace("|", "%7C")
            .replace("]", "%5D")
    }

    private fun unsanitizeWireField(encoded: String): String {
        if (!encoded.contains('%')) return encoded
        return encoded
            .replace("%5D", "]")
            .replace("%7C", "|")
            .replace("%2C", ",")
            .replace("%3A", ":")
            .replace("%25", "%")
    }

    fun normalizeSpans(rawSpans: List<LithoqTextSpan>, maxLen: Int): List<LithoqTextSpan> {
        if (maxLen <= 0 || rawSpans.isEmpty()) return emptyList()

        val valid = rawSpans.mapNotNull { span ->
            val s = span.start.coerceIn(0, maxLen)
            val e = span.end.coerceIn(0, maxLen)
            val f = span.flags and LithoqStyleFlag.ALL_MASK
            if (e > s && f != 0) LithoqTextSpan(s, e, f) else null
        }
        if (valid.isEmpty()) return emptyList()

        val cuts = sortedSetOf<Int>()
        for (span in valid) {
            cuts.add(span.start)
            cuts.add(span.end)
        }
        val boundaries = cuts.toList()
        val coalesced = mutableListOf<LithoqTextSpan>()

        for (i in 0 until boundaries.lastIndex) {
            val segStart = boundaries[i]
            val segEnd = boundaries[i + 1]
            if (segEnd <= segStart) continue

            var segFlags = 0
            for (span in valid) {
                if (segStart >= span.start && segEnd <= span.end) {
                    segFlags = segFlags or span.flags
                }
            }
            if (segFlags == 0) continue

            val prev = coalesced.lastOrNull()
            if (prev != null && prev.end == segStart && prev.flags == segFlags) {
                coalesced[coalesced.lastIndex] = prev.copy(end = segEnd)
            } else {
                coalesced.add(LithoqTextSpan(segStart, segEnd, segFlags))
            }
        }
        return coalesced
    }

    fun isRangeFullyStyled(
        spans: List<LithoqTextSpan>,
        start: Int,
        end: Int,
        styleFlag: Int,
        maxLen: Int
    ): Boolean {
        val s = start.coerceIn(0, maxLen)
        val e = end.coerceIn(0, maxLen)
        val flag = styleFlag and LithoqStyleFlag.ALL_MASK
        if (e <= s || flag == 0) return false

        val normalized = normalizeSpans(spans, maxLen)
        var cursor = s
        for (span in normalized) {
            if (span.end <= cursor) continue
            if (span.start > cursor) return false
            if ((span.flags and flag) != flag) return false
            cursor = minOf(e, span.end)
            if (cursor >= e) return true
        }
        return cursor >= e
    }

    fun toggleStyle(
        spans: List<LithoqTextSpan>,
        start: Int,
        end: Int,
        styleFlag: Int,
        maxLen: Int
    ): List<LithoqTextSpan> {
        val s = minOf(start, end).coerceIn(0, maxLen)
        val e = maxOf(start, end).coerceIn(0, maxLen)
        val flag = styleFlag and LithoqStyleFlag.ALL_MASK
        if (e <= s || flag == 0) return normalizeSpans(spans, maxLen)

        val current = normalizeSpans(spans, maxLen)
        val shouldRemove = isRangeFullyStyled(current, s, e, flag, maxLen)
        val cuts = sortedSetOf(0, s, e, maxLen)
        for (span in current) {
            cuts.add(span.start)
            cuts.add(span.end)
        }
        val boundaries = cuts.toList()
        val updated = mutableListOf<LithoqTextSpan>()

        for (i in 0 until boundaries.lastIndex) {
            val segStart = boundaries[i]
            val segEnd = boundaries[i + 1]
            if (segEnd <= segStart) continue

            var segFlags = 0
            for (span in current) {
                if (segStart >= span.start && segEnd <= span.end) {
                    segFlags = segFlags or span.flags
                }
            }
            if (segStart >= s && segEnd <= e) {
                segFlags = if (shouldRemove) {
                    segFlags and flag.inv()
                } else {
                    segFlags or flag
                }
            }
            if (segFlags != 0) {
                updated.add(LithoqTextSpan(segStart, segEnd, segFlags))
            }
        }
        return normalizeSpans(updated, maxLen)
    }

    fun remapSpansForTextEdit(
        oldText: String,
        newText: String,
        oldSpans: List<LithoqTextSpan>
    ): List<LithoqTextSpan> {
        if (oldText == newText) return oldSpans
        if (oldSpans.isEmpty() || newText.isEmpty()) return emptyList()

        val oldLen = oldText.length
        val newLen = newText.length
        val minLen = minOf(oldLen, newLen)

        var prefixLen = 0
        while (prefixLen < minLen && oldText[prefixLen] == newText[prefixLen]) {
            prefixLen++
        }

        var suffixLen = 0
        val maxSuffix = minLen - prefixLen
        while (suffixLen < maxSuffix && oldText[oldLen - 1 - suffixLen] == newText[newLen - 1 - suffixLen]) {
            suffixLen++
        }

        val editStart = prefixLen
        val oldEditEnd = oldLen - suffixLen
        val newEditEnd = newLen - suffixLen
        val delta = newEditEnd - oldEditEnd

        val normalized = normalizeSpans(oldSpans, oldLen)
        val result = mutableListOf<LithoqTextSpan>()

        for (span in normalized) {
            if (span.start < editStart) {
                val leftEnd = minOf(span.end, editStart)
                if (leftEnd > span.start) {
                    result.add(LithoqTextSpan(span.start, leftEnd, span.flags))
                }
            }
            if (span.end > oldEditEnd) {
                val rightStart = maxOf(span.start, oldEditEnd) + delta
                val rightEnd = span.end + delta
                if (rightEnd > rightStart) {
                    result.add(LithoqTextSpan(rightStart, rightEnd, span.flags))
                }
            }
        }

        if (newEditEnd > editStart) {
            var inheritedFlags = 0
            if (oldEditEnd > editStart) {
                if (isRangeFullyStyled(normalized, editStart, oldEditEnd, LithoqStyleFlag.BOLD, oldLen)) {
                    inheritedFlags = inheritedFlags or LithoqStyleFlag.BOLD
                }
                if (isRangeFullyStyled(normalized, editStart, oldEditEnd, LithoqStyleFlag.ITALIC, oldLen)) {
                    inheritedFlags = inheritedFlags or LithoqStyleFlag.ITALIC
                }
            } else {
                for (span in normalized) {
                    if (editStart > span.start && editStart < span.end) {
                        inheritedFlags = inheritedFlags or span.flags
                    }
                }
            }
            if (inheritedFlags != 0) {
                result.add(LithoqTextSpan(editStart, newEditEnd, inheritedFlags))
            }
        }

        return normalizeSpans(result, newLen)
    }
}
