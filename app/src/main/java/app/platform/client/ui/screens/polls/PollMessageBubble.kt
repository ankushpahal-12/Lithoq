package app.platform.client.ui.screens.polls

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.polls.PollMode
import app.platform.client.core.database.polls.PollOptionUiSummary
import app.platform.client.core.database.polls.PollShieldMode
import app.platform.client.core.database.polls.PollUiSummary
import app.platform.client.core.database.polls.PollVisibilityRule
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.screens.chat.components.QuotedReplySnippetInBubble
import app.platform.client.ui.screens.chat.components.buildSearchHighlightedText
import app.platform.client.ui.theme.LithoqMetrics
import java.util.Locale

private val BubbleTeal = Color(0xFF1E758C)
private val BubbleTealDark = Color(0xFF145363)
private val BubbleEmerald = Color(0xFF059669)
private val BubbleAmber = Color(0xFFD97706)
private val BubbleRose = Color(0xFFE11D48)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PollMessageBubble(
    message: ChatMessage,
    summary: PollUiSummary?,
    isGroup: Boolean,
    searchQuery: String = "",
    isSearchFocused: Boolean = false,
    isBlockedSender: Boolean = false,
    hasReminder: Boolean = false,
    onVoteOptionClick: (pollId: String, optionId: String) -> Unit,
    onViewVotesClick: (pollId: String) -> Unit,
    onWhyNoteClick: (pollId: String) -> Unit,
    onSuggestOptionClick: (pollId: String) -> Unit,
    onLongPress: (ChatMessage) -> Unit,
    onSenderClick: ((ChatMessage) -> Unit)? = null
) {
    val metrics = LithoqMetrics
    val isFromMe = message.isFromMe
    val dangerRed = Color(0xFFDC2626)
    val bubbleBg = when {
        isBlockedSender && !isFromMe -> Color(0xFFFEF2F2)
        isFromMe -> Color(0xFFD8F0F4)
        else -> Color(0xFFFFFFFF)
    }
    val bubbleBorder = when {
        isSearchFocused -> BorderStroke(1.5.dp, Color(0xFFEAB308))
        isBlockedSender && !isFromMe -> BorderStroke(1.dp, Color(0xFFFECACA))
        isFromMe -> BorderStroke(0.8.dp, Color(0xFFBEE0E8))
        else -> BorderStroke(0.8.dp, Color(0xFFE1EBF0))
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (isFromMe) metrics.screenPaddingH else 0.dp,
                end = if (isFromMe) 0.dp else metrics.screenPaddingH,
                top = 2.dp,
                bottom = 2.dp
            ),
        contentAlignment = if (isFromMe) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Surface(
            modifier = Modifier
                .widthIn(min = 250.dp, max = minOf(metrics.chatBubbleMaxWidth, 336.dp))
                .pointerInput(message.id) {
                    detectTapGestures(
                        onLongPress = { onLongPress(message) }
                    )
                },
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomEnd = if (isFromMe) 4.dp else 18.dp,
                bottomStart = if (isFromMe) 18.dp else 4.dp
            ),
            color = bubbleBg,
            border = bubbleBorder,
            shadowElevation = if (isSearchFocused) 4.dp else 1.5.dp
        ) {
            Column(
                modifier = Modifier
                    .drawWithContent {
                        drawContent()
                        if (isBlockedSender && !isFromMe) {
                            drawRect(
                                color = dangerRed,
                                topLeft = Offset.Zero,
                                size = Size(3.5.dp.toPx(), size.height)
                            )
                        }
                    }
                    .padding(
                        start = if (isBlockedSender && !isFromMe) 14.dp else 12.dp,
                        end = 12.dp,
                        top = 10.dp,
                        bottom = 8.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (!message.replyToText.isNullOrBlank()) {
                    QuotedReplySnippetInBubble(
                        replySender = message.replyToSender ?: if (isFromMe) "You" else "Message",
                        replyText = message.replyToText,
                        accentColor = BubbleTeal,
                        bubbleBackground = if (isFromMe) Color(0xFFC7E7EF) else Color(0xFFF2F7FA)
                    )
                }

                if (summary == null) {
                    val decoded = PollWireCodec.decodePoll(message.text)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Poll,
                            contentDescription = null,
                            tint = BubbleTeal,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = decoded?.question ?: PollWireCodec.plainSummary(message.text),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0F172A)
                        )
                    }
                    Text(
                        text = "Syncing encrypted poll details...",
                        fontSize = 11.5.sp,
                        color = Color(0xFF64748B)
                    )
                    PollFooterBar(
                        message = message,
                        summary = null,
                        hasReminder = hasReminder,
                        onViewVotesClick = {},
                        onLongPress = { onLongPress(message) }
                    )
                    return@Column
                }

                val poll = summary.poll
                // Creator + Role badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isBlockedSender && !isFromMe) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = "Blocked sender",
                            tint = dangerRed,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Text(
                        text = if (isFromMe) "Me" else summary.creatorName,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (isBlockedSender && !isFromMe) dangerRed else BubbleTealDark,
                        modifier = if (!isFromMe && isGroup && onSenderClick != null) {
                            Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .combinedClickable(
                                    onClick = { onSenderClick(message) },
                                    onLongClick = { onLongPress(message) }
                                )
                        } else Modifier
                    )
                    if (isGroup && summary.creatorRoleLabel.isNotBlank()) {
                        val (tagBg, tagFg) = when (summary.creatorRoleLabel) {
                            "OWNER" -> Color(0xFFCCFBF1) to Color(0xFF0F766E)
                            "ADMIN" -> Color(0xFFE0F2FE) to Color(0xFF0369A1)
                            else -> Color(0xFFF1F5F9) to Color(0xFF475569)
                        }
                        Surface(shape = CircleShape, color = tagBg) {
                            Text(
                                text = summary.creatorRoleLabel,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = tagFg,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.5.dp)
                            )
                        }
                    }
                }

                // Compact Mode / Status / Privacy pills
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val modeTag = when (poll.mode) {
                        PollMode.PULSE -> "PULSE · 1-TAP"
                        PollMode.RANKED -> "RANKED 1-2-3"
                        PollMode.CHOICE -> when (poll.choiceCap) {
                            1 -> "POLL · SINGLE"
                            0 -> "POLL · MULTI"
                            else -> "POLL · UP TO ${poll.choiceCap}"
                        }
                    }
                    PollTagPill(modeTag, BubbleTealDark, BubbleTeal.copy(alpha = 0.13f))
                    if (poll.isClosed) {
                        PollTagPill("Decided ✓", Color(0xFF065F46), Color(0xFFD1FAE5))
                    } else if (!summary.canViewerSeeCounts) {
                        val shieldLabel = if (poll.shieldMode == PollShieldMode.UNTIL_CLOSE) {
                            "Hidden · Closes later"
                        } else {
                            "Shielded"
                        }
                        PollTagPill(shieldLabel, Color(0xFF92400E), Color(0xFFFEF3C7))
                    }
                    if (!poll.allowChange && !poll.isClosed) {
                        PollTagPill("Final vote", Color(0xFF9D174D), Color(0xFFFCE7F3))
                    }
                    if (isGroup && poll.visibilityRule != PollVisibilityRule.ALL) {
                        val visPill = when (poll.visibilityRule) {
                            PollVisibilityRule.OWNER_ONLY -> "Counts Only · Owner Sees Names"
                            PollVisibilityRule.OWNER_AND_CREATOR -> "Counts Only · Owner & Creator"
                            PollVisibilityRule.OWNER_AND_ADMINS -> "Counts Only · Owner & Admins"
                            PollVisibilityRule.ALL -> ""
                        }
                        if (visPill.isNotBlank()) {
                            PollTagPill(visPill, Color(0xFF1E293B), Color(0xFF0F172A).copy(alpha = 0.06f))
                        }
                    }
                }

                // Poll Question
                if (searchQuery.isNotBlank()) {
                    Text(
                        text = buildSearchHighlightedText(
                            fullText = poll.question,
                            query = searchQuery,
                            isActiveMatch = isSearchFocused,
                            textColor = Color(0xFF0F172A)
                        ),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 19.5.sp
                    )
                } else {
                    Text(
                        text = poll.question,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF0F172A),
                        lineHeight = 19.5.sp
                    )
                }

                // Instruction + right subtext
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = summary.instructionText,
                        fontSize = 11.sp,
                        color = Color(0xFF64748B),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (summary.rightSubtext.isNotBlank()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = summary.rightSubtext,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = BubbleTealDark,
                            maxLines = 1
                        )
                    }
                }

                // Body: Pulse vs Choice/Ranked
                if (poll.mode == PollMode.PULSE) {
                    PulseStanceSection(
                        summary = summary,
                        onVoteClick = { optId -> onVoteOptionClick(poll.pollId, optId) },
                        onLongPress = { onLongPress(message) }
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        val voteLockedForViewer = poll.isClosed || !summary.canViewerVote
                        summary.options.forEach { opt ->
                            PollOptionCapsule(
                                option = opt,
                                mode = poll.mode,
                                choiceCap = poll.choiceCap,
                                isFromMeBubble = isFromMe,
                                canSeeCounts = summary.canViewerSeeCounts,
                                canSeeNames = summary.canViewerSeeNames,
                                isVoteLocked = voteLockedForViewer,
                                onClick = { onVoteOptionClick(poll.pollId, opt.optionId) },
                                onLongPress = { onLongPress(message) }
                            )
                        }
                    }
                }

                // Shielded explanation if hidden
                if (!summary.canViewerSeeCounts && !poll.isClosed) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFFFEF3C7),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (poll.shieldMode == PollShieldMode.UNTIL_CLOSE) {
                                "Counts & results unlock automatically when poll closes"
                            } else {
                                "Vote to reveal live counts"
                            },
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF92400E),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }

                // Inline action chips ("Why?" note + Suggest option)
                val showNoteChip = poll.allowNote && summary.hasViewerVoted && !poll.isClosed
                val showSuggestChip = summary.canViewerSuggestOption
                if (showNoteChip || showSuggestChip) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (showNoteChip) {
                            PollMicroChip(
                                icon = Icons.Default.EditNote,
                                text = if (summary.viewerNote.isNotBlank()) "Edit Why note" else "Why note",
                                onClick = { onWhyNoteClick(poll.pollId) },
                                onLongPress = { onLongPress(message) }
                            )
                        }
                        if (showSuggestChip) {
                            PollMicroChip(
                                icon = Icons.Default.Add,
                                text = "Suggest option",
                                onClick = { onSuggestOptionClick(poll.pollId) },
                                onLongPress = { onLongPress(message) }
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.6.dp, color = Color(0xFF0F172A).copy(alpha = 0.08f))
                PollFooterBar(
                    message = message,
                    summary = summary,
                    hasReminder = hasReminder,
                    onViewVotesClick = { onViewVotesClick(poll.pollId) },
                    onLongPress = { onLongPress(message) }
                )
            }
        }
    }
}

@Composable
private fun PulseStanceSection(
    summary: PollUiSummary,
    onVoteClick: (String) -> Unit,
    onLongPress: () -> Unit = {}
) {
    val canSee = summary.canViewerSeeCounts
    val optYes = summary.options.firstOrNull { it.optionId == PollWireCodec.PULSE_OPT_YES }
    val optNeu = summary.options.firstOrNull { it.optionId == PollWireCodec.PULSE_OPT_NEU }
    val optNo = summary.options.firstOrNull { it.optionId == PollWireCodec.PULSE_OPT_NO }

    val yW = if (canSee && summary.totalVoters > 0) (optYes?.percent ?: 0).coerceAtLeast(if ((optYes?.voteCount ?: 0) > 0) 6 else 0) else 34
    val nW = if (canSee && summary.totalVoters > 0) (optNeu?.percent ?: 0).coerceAtLeast(if ((optNeu?.voteCount ?: 0) > 0) 6 else 0) else 33
    val oW = if (canSee && summary.totalVoters > 0) (100 - yW - nW).coerceAtLeast(if ((optNo?.voteCount ?: 0) > 0) 6 else 0) else 33

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(9.dp)
                .clip(CircleShape)
                .background(Color(0xFF0F172A).copy(alpha = 0.08f))
                .alpha(if (canSee) 1f else 0.35f)
        ) {
            if (yW > 0) Box(modifier = Modifier.weight(yW.toFloat()).fillMaxHeight().background(Color(0xFF10B981)))
            if (nW > 0) Box(modifier = Modifier.weight(nW.toFloat()).fillMaxHeight().background(Color(0xFFF59E0B)))
            if (oW > 0) Box(modifier = Modifier.weight(oW.toFloat()).fillMaxHeight().background(Color(0xFFF43F5E)))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            PulseVoteButton(
                title = "1. Approve",
                opt = optYes,
                canSeeCounts = canSee,
                activeBg = Color(0xFFECFDF5),
                activeBorder = BubbleEmerald,
                activeText = Color(0xFF065F46),
                modifier = Modifier.weight(1f),
                onClick = { onVoteClick(PollWireCodec.PULSE_OPT_YES) },
                onLongPress = onLongPress
            )
            PulseVoteButton(
                title = "2. Neutral",
                opt = optNeu,
                canSeeCounts = canSee,
                activeBg = Color(0xFFFFFBEB),
                activeBorder = BubbleAmber,
                activeText = Color(0xFF92400E),
                modifier = Modifier.weight(1f),
                onClick = { onVoteClick(PollWireCodec.PULSE_OPT_NEU) },
                onLongPress = onLongPress
            )
            PulseVoteButton(
                title = "3. Object",
                opt = optNo,
                canSeeCounts = canSee,
                activeBg = Color(0xFFFFF1F2),
                activeBorder = BubbleRose,
                activeText = Color(0xFF9F1239),
                modifier = Modifier.weight(1f),
                onClick = { onVoteClick(PollWireCodec.PULSE_OPT_NO) },
                onLongPress = onLongPress
            )
        }
    }
}

@Composable
private fun PulseVoteButton(
    title: String,
    opt: PollOptionUiSummary?,
    canSeeCounts: Boolean,
    activeBg: Color,
    activeBorder: Color,
    activeText: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongPress: () -> Unit = {}
) {
    val selected = opt?.isSelected == true
    val metric = if (canSeeCounts) {
        "${opt?.voteCount ?: 0} (${opt?.percent ?: 0}%)"
    } else {
        "••"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) activeBg else Color.White.copy(alpha = 0.88f),
        border = BorderStroke(if (selected) 1.6.dp else 1.dp, if (selected) activeBorder else Color(0xFF0F172A).copy(alpha = 0.1f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongPress)
                .padding(horizontal = 4.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (selected) activeText else Color(0xFF0F172A),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = metric,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (selected) activeText else Color(0xFF64748B),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PollOptionCapsule(
    option: PollOptionUiSummary,
    mode: PollMode,
    choiceCap: Int,
    isFromMeBubble: Boolean,
    canSeeCounts: Boolean,
    canSeeNames: Boolean,
    isVoteLocked: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit = {}
) {
    val targetFraction = if (canSeeCounts) (option.percent / 100f).coerceIn(0f, 1f) else 0f
    val animatedFill by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(360),
        label = "PollOptionFill"
    )

    val containerBg = when {
        option.isWinner -> Color(0xFFF2FBF7)
        isFromMeBubble -> Color.White.copy(alpha = 0.82f)
        else -> Color(0xFFF8FBFD)
    }
    val borderColor = when {
        option.isWinner -> BubbleEmerald
        option.isSelected -> BubbleTeal
        else -> BubbleTeal.copy(alpha = 0.22f)
    }
    val fillColor = when {
        option.isWinner -> BubbleEmerald.copy(alpha = 0.18f)
        option.isSelected -> BubbleTeal.copy(alpha = 0.22f)
        else -> BubbleTeal.copy(alpha = 0.11f)
    }

    Surface(
        shape = RoundedCornerShape(13.dp),
        color = containerBg,
        border = BorderStroke(if (option.isSelected || option.isWinner) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isVoteLocked && !option.isSelected && !option.isWinner) 0.92f else 1f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (animatedFill > 0.01f) {
                        drawRect(
                            color = fillColor,
                            topLeft = Offset.Zero,
                            size = Size(size.width * animatedFill, size.height)
                        )
                    }
                }
                .combinedClickable(onClick = onClick, onLongClick = onLongPress)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val indShape = if (mode == PollMode.CHOICE && choiceCap == 1) CircleShape else RoundedCornerShape(6.dp)
                    val indColor = when {
                        option.isWinner && option.isSelected -> BubbleEmerald
                        option.isSelected -> BubbleTeal
                        else -> Color.White
                    }
                    Surface(
                        shape = indShape,
                        color = indColor,
                        border = BorderStroke(1.6.dp, if (option.isWinner && option.isSelected) BubbleEmerald else BubbleTeal),
                        modifier = Modifier.size(20.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            when {
                                mode == PollMode.RANKED && option.isSelected -> Text(
                                    text = "#${option.selectedRank}",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White
                                )
                                option.isSelected -> Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = Color.White,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }

                    Text(
                        text = "${option.pollNumber}. ${option.label}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFF0F172A),
                        lineHeight = 17.sp,
                        modifier = Modifier.weight(1f)
                    )

                    val metricLabel = if (canSeeCounts) {
                        if (mode == PollMode.RANKED) "${option.score}pt · ${option.percent}%"
                        else "${option.voteCount} · ${option.percent}%"
                    } else {
                        "••%"
                    }
                    Text(
                        text = metricLabel,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (option.isWinner) Color(0xFF065F46) else BubbleTealDark,
                        maxLines = 1
                    )
                }

                if ((canSeeCounts && canSeeNames && option.inlineVoterInitials.isNotEmpty()) || option.isSelected) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        if (canSeeCounts && canSeeNames && option.inlineVoterInitials.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy((-4).dp)) {
                                val palette = listOf(
                                    Color(0xFF0F766E),
                                    Color(0xFF0369A1),
                                    Color(0xFF6366F1),
                                    Color(0xFFD97706)
                                )
                                option.inlineVoterInitials.forEachIndexed { idx, init ->
                                    Surface(
                                        shape = CircleShape,
                                        color = palette[idx % palette.size],
                                        border = BorderStroke(1.2.dp, Color.White),
                                        modifier = Modifier.size(18.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = init,
                                                fontSize = 8.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.width(1.dp))
                        }

                        if (option.isSelected) {
                            Surface(
                                shape = CircleShape,
                                color = BubbleTeal.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "You",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BubbleTealDark,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp)
                                )
                            }
                        }
                    }
                }

                if (option.firstNotePreview.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 28.dp)
                            .clip(RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp))
                            .background(Color.White.copy(alpha = 0.72f))
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = option.firstNotePreview,
                            fontSize = 10.5.sp,
                            color = Color(0xFF475569),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
        }
    }
}

@Composable
private fun PollTagPill(
    text: String,
    textColor: Color,
    bgColor: Color
) {
    Surface(shape = CircleShape, color = bgColor) {
        Text(
            text = text,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            color = textColor,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.5.dp)
        )
    }
}

@Composable
private fun PollMicroChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    onClick: () -> Unit,
    onLongPress: () -> Unit = {}
) {
    Surface(
        shape = CircleShape,
        color = Color.White.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, BubbleTeal.copy(alpha = 0.28f))
    ) {
        Row(
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongPress)
                .padding(horizontal = 9.dp, vertical = 4.5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = BubbleTealDark,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = text,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = BubbleTealDark
            )
        }
    }
}

@Composable
private fun PollFooterBar(
    message: ChatMessage,
    summary: PollUiSummary?,
    hasReminder: Boolean,
    onViewVotesClick: () -> Unit,
    onLongPress: () -> Unit = {}
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (summary != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .combinedClickable(onClick = onViewVotesClick, onLongClick = onLongPress)
                    .padding(vertical = 2.dp)
            ) {
                Text(
                    text = if (summary.canViewerSeeCounts) {
                        "View votes (${summary.totalVoters})"
                    } else {
                        "View details"
                    },
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = BubbleTeal
                )
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = BubbleTeal,
                    modifier = Modifier.size(15.dp)
                )
            }
        } else {
            Spacer(modifier = Modifier.width(1.dp))
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (hasReminder) {
                Icon(Icons.Default.Alarm, contentDescription = null, tint = BubbleTealDark, modifier = Modifier.size(11.dp))
            }
            if (message.isPinned) {
                Icon(Icons.Default.PushPin, contentDescription = null, tint = Color(0xFF4F6B75), modifier = Modifier.size(11.dp))
            }
            if (message.isStarred) {
                Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFFEAB308), modifier = Modifier.size(12.dp))
            }
            if (message.expiresAt > 0L) {
                Icon(Icons.Default.Schedule, contentDescription = null, tint = Color(0xFF4F6B75), modifier = Modifier.size(11.dp))
            }
            if (message.isConfidential) {
                Icon(Icons.Default.Lock, contentDescription = null, tint = Color(0xFF4F6B75), modifier = Modifier.size(10.dp))
            }
            Text(
                text = message.timestamp,
                fontSize = 10.sp,
                color = Color(0xFF4F6B75)
            )
            if (message.isFromMe) {
                val (statusIcon, statusTint) = when {
                    message.status == "SENDING" || message.id.startsWith("temp_") -> Icons.Default.AccessTime to Color(0xFF5D7A84)
                    message.status == "FAILED" -> Icons.Default.ErrorOutline to Color(0xFFEF4444)
                    message.status == "READ" || message.isRead -> Icons.Default.DoneAll to Color(0xFF0284C7)
                    message.status == "DELIVERED" || message.isDelivered -> Icons.Default.DoneAll to Color(0xFF5D7A84)
                    else -> Icons.Default.Done to Color(0xFF5D7A84)
                }
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(if (statusIcon == Icons.Default.AccessTime) 11.5.dp else 14.dp)
                )
            }
        }
    }
}

@Composable
fun PinnedPollBanner(
    summary: PollUiSummary,
    onJumpToPoll: () -> Unit,
    onUnpinClick: () -> Unit
) {
    val isDecided = summary.poll.isClosed && summary.winningOptionLabels.isNotEmpty()
    val bannerTitle = if (isDecided) "Pinned Decision ✓" else "Pinned Poll"
    val bannerSub = if (isDecided) {
        "${summary.poll.question} → ${summary.winningOptionLabels.joinToString(", ")}"
    } else {
        summary.poll.question
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onJumpToPoll),
        color = Color.White,
        shadowElevation = 1.dp,
        border = BorderStroke(0.5.dp, Color(0xFFE2E8F0))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(26.dp)
                    .clip(CircleShape)
                    .background(if (isDecided) BubbleEmerald else BubbleTeal)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = bannerTitle,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isDecided) BubbleEmerald else BubbleTeal
                )
                Text(
                    text = bannerSub,
                    fontSize = 12.sp,
                    color = Color(0xFF0F172A),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onUnpinClick,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Unpin",
                    tint = Color(0xFF64748B),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
