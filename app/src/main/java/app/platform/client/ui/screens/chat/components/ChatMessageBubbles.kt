package app.platform.client.ui.screens.chat.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.audio.WaveformCodec
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.network.api.MediaTransferProgress
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.core.network.api.TransferDirection
import app.platform.client.core.network.api.TransferStatus
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.theme.LithoqMetrics
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

/**
 * High-performance bubble renderers for Sent and Received messages, including
 * ephemeral end-to-end encrypted media ticket handoffs, asynchronous voice notes, and WhatsApp delivery ticks.
 */

@Composable
fun ReceivedMessageBubble(
    message: ChatMessage,
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781),
    borderLight: Color = Color(0xFFE2E8F0),
    isGroup: Boolean = false,
    accentColor: Color = Color(0xFF1E758C),
    downloadingTicketIds: Set<String> = emptySet(),
    mediaTransfers: Map<String, MediaTransferProgress> = emptyMap(),
    playingMessageId: String? = null,
    isAudioPlaying: Boolean = false,
    audioPositionMs: Long = 0L,
    audioDurationMs: Long = 0L,
    audioPlaybackSpeed: Float = 1.0f,
    searchQuery: String = "",
    isSearchFocused: Boolean = false,
    onMediaClick: (String) -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    onTransferErrorClick: (String, String) -> Unit = { _, _ -> },
    onAudioToggleClick: (String, String) -> Unit = { _, _ -> },
    onAudioSeek: (String, Float) -> Unit = { _, _ -> },
    onAudioSpeedClick: () -> Unit = {},
    onLongPress: (ChatMessage) -> Unit = {},
    onSenderClick: ((ChatMessage) -> Unit)? = null,
    onLinkClick: (ChatMessage, String) -> Unit = { _, _ -> },
    onMentionClick: ((String, String) -> Unit)? = null,
    viewerAccountId: String = "",
    viewerUsername: String = "",
    viewerGroupRole: String? = null,
    isBlockedSender: Boolean = false,
    isBlockedReplyTarget: Boolean = message.isReplyTargetBlocked,
    isBlockedReplyPeeked: Boolean = false,
    onToggleBlockedReplyPeek: (() -> Unit)? = null,
    hasReminder: Boolean = false
) {
    val context = LocalContext.current
    val metrics = LithoqMetrics
    val dangerRed = Color(0xFFDC2626)
    val dangerBg = Color(0xFFFEF2F2)
    val dangerBorder = Color(0xFFFECACA)
    val dangerChipBg = Color(0xFFFEE2E2)
    val dangerChipText = Color(0xFFB91C1C)
    val dangerSubtext = Color(0xFF991B1B)
    val highlightMentionAccent = isGroup && !isBlockedSender && message.mentionsMe
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = metrics.screenPaddingH, top = 1.dp, bottom = 1.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = metrics.chatBubbleMaxWidth)
                .pointerInput(message.id) {
                    detectTapGestures(
                        onLongPress = { onLongPress(message) }
                    )
                },
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomEnd = 16.dp,
                bottomStart = 2.dp
            ),
            color = if (isBlockedSender) dangerBg else cardWhite,
            border = when {
                isSearchFocused -> BorderStroke(1.5.dp, Color(0xFFEAB308))
                isBlockedSender -> BorderStroke(1.dp, dangerBorder)
                highlightMentionAccent -> BorderStroke(0.9.dp, Color(0xFF7EC8D9))
                else -> BorderStroke(0.5.dp, Color(0xFFE1EBF0))
            },
            shadowElevation = if (isSearchFocused) 4.dp else 1.dp
        ) {
            Column(
                modifier = Modifier
                    .drawWithContent {
                        drawContent()
                        if (isBlockedSender) {
                            drawRect(
                                color = dangerRed,
                                topLeft = Offset.Zero,
                                size = Size(3.5.dp.toPx(), size.height)
                            )
                        } else if (highlightMentionAccent) {
                            drawRect(
                                color = Color(0xFF1E758C),
                                topLeft = Offset.Zero,
                                size = Size(3.dp.toPx(), size.height)
                            )
                        }
                    }
                    .padding(
                        start = if (isBlockedSender || highlightMentionAccent) 13.dp else 11.dp,
                        end = 11.dp,
                        top = 6.dp,
                        bottom = 6.dp
                    )
            ) {
                val showGroupHeader = isGroup && message.senderName.isNotBlank() && !message.isFromMe
                // Sender Handle Header for Group Conversations (with Red Quarantine Indicator if Blocked)
                if (showGroupHeader) {
                    val handle = when {
                        message.senderUsername.isNotBlank() ->
                            if (message.senderUsername.startsWith("@")) message.senderUsername else "@${message.senderUsername}"
                        message.senderName.startsWith("@") -> message.senderName
                        else -> "@${message.senderName.lowercase().replace(" ", "")}"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(bottom = 2.dp)
                    ) {
                        if (isBlockedSender) {
                            Icon(
                                imageVector = Icons.Default.Block,
                                contentDescription = "Blocked sender",
                                tint = dangerRed,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        Text(
                            text = handle,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isBlockedSender) dangerRed else accentColor,
                            modifier = if (onSenderClick != null) {
                                Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onSenderClick(message) }
                                    .padding(horizontal = 3.dp, vertical = 1.dp)
                            } else {
                                Modifier
                            }
                        )
                        if (isBlockedSender) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = dangerChipBg
                            ) {
                                Text(
                                    text = "Blocked",
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = dangerChipText,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                }

                // Quoted Reply Preview inside bubble
                if (!message.replyToText.isNullOrBlank()) {
                    QuotedReplySnippetInBubble(
                        replySender = message.replyToSender ?: "Replied message",
                        replyText = message.replyToText,
                        accentColor = if (isBlockedSender) dangerRed else accentColor,
                        bubbleBackground = if (isBlockedSender) Color(0xFFFEE2E2).copy(alpha = 0.65f) else Color(0xFFF2F7FA),
                        isBlockedTarget = isBlockedReplyTarget,
                        isPeeked = isBlockedReplyPeeked,
                        onPeekToggle = onToggleBlockedReplyPeek
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }

                val isMediaMessage = message.text.startsWith("[MEDIA:") || SovereignChunkCrypto.isBurnedViewOnceText(message.text)
                val metaColor = if (isBlockedSender) dangerSubtext else textSecondary
                if (isMediaMessage) {
                    MediaOrAudioBubbleRouter(
                        message = message,
                        context = context,
                        textColor = textPrimary,
                        subtextColor = metaColor,
                        accentColor = if (isBlockedSender) dangerRed else accentColor,
                        downloadingTicketIds = downloadingTicketIds,
                        mediaTransfers = mediaTransfers,
                        playingMessageId = playingMessageId,
                        isAudioPlaying = isAudioPlaying,
                        audioPositionMs = audioPositionMs,
                        audioDurationMs = audioDurationMs,
                        audioPlaybackSpeed = audioPlaybackSpeed,
                        onMediaClick = onMediaClick,
                        onCancelTransfer = onCancelTransfer,
                        onResumeTransfer = onResumeTransfer,
                        onTransferErrorClick = onTransferErrorClick,
                        onAudioToggleClick = onAudioToggleClick,
                        onAudioSeek = onAudioSeek,
                        onAudioSpeedClick = onAudioSpeedClick
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    ReceivedMessageMetaRow(
                        message = message,
                        metaColor = metaColor,
                        hasReminder = hasReminder,
                        modifier = Modifier.align(Alignment.End)
                    )
                } else {
                    val richText = remember(
                        message.text,
                        searchQuery,
                        isSearchFocused,
                        isGroup,
                        viewerAccountId,
                        viewerUsername,
                        viewerGroupRole
                    ) {
                        buildBubbleRichText(
                            fullText = message.text,
                            searchQuery = searchQuery,
                            isActiveMatch = isSearchFocused,
                            linkColor = Color(0xFF1E758C),
                            viewerAccountId = viewerAccountId,
                            viewerUsername = viewerUsername,
                            viewerGroupRole = viewerGroupRole,
                            isGroup = isGroup
                        )
                    }
                    InlineTimestampMessageText(
                        text = richText.annotated,
                        textColor = textPrimary,
                        linkSpans = richText.linkSpans,
                        mentionSpans = richText.mentionSpans,
                        onLinkClick = { clickedUrl -> onLinkClick(message, clickedUrl) },
                        onMentionClick = onMentionClick,
                        onLongPress = { onLongPress(message) },
                        metaContent = {
                            ReceivedMessageMetaRow(
                                message = message,
                                metaColor = metaColor,
                                hasReminder = hasReminder
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ReceivedMessageMetaRow(
    message: ChatMessage,
    metaColor: Color,
    modifier: Modifier = Modifier,
    hasReminder: Boolean = false
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = modifier
    ) {
        if (hasReminder) {
            Icon(
                imageVector = Icons.Default.Alarm,
                contentDescription = "Reminder scheduled",
                tint = Color(0xFF1E758C),
                modifier = Modifier
                    .size(11.dp)
                    .padding(end = 2.dp)
            )
        }
        if (message.isPinned) {
            Icon(
                imageVector = Icons.Default.PushPin,
                contentDescription = "Pinned",
                tint = metaColor,
                modifier = Modifier
                    .size(11.dp)
                    .padding(end = 2.dp)
            )
        }
        if (message.isStarred) {
            Icon(
                imageVector = Icons.Default.Star,
                contentDescription = "Starred",
                tint = Color(0xFFEAB308),
                modifier = Modifier
                    .size(12.dp)
                    .padding(end = 3.dp)
            )
        }
        if (message.expiresAt > 0L) {
            Icon(
                imageVector = Icons.Default.Schedule,
                contentDescription = "Disappearing message",
                tint = metaColor,
                modifier = Modifier
                    .size(11.dp)
                    .padding(end = 3.dp)
            )
        }
        if (message.isConfidential) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Confidential message",
                tint = metaColor,
                modifier = Modifier
                    .size(10.dp)
                    .padding(end = 3.dp)
            )
        }
        Text(
            text = message.timestamp,
            fontSize = 10.sp,
            color = metaColor
        )
    }
}

@Composable
fun SentMessageBubble(
    message: ChatMessage,
    tealGradient: Brush? = null,
    textSecondary: Color = Color(0xFF667781),
    downloadingTicketIds: Set<String> = emptySet(),
    mediaTransfers: Map<String, MediaTransferProgress> = emptyMap(),
    playingMessageId: String? = null,
    isAudioPlaying: Boolean = false,
    audioPositionMs: Long = 0L,
    audioDurationMs: Long = 0L,
    audioPlaybackSpeed: Float = 1.0f,
    searchQuery: String = "",
    isSearchFocused: Boolean = false,
    onMediaClick: (String) -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    onTransferErrorClick: (String, String) -> Unit = { _, _ -> },
    onAudioToggleClick: (String, String) -> Unit = { _, _ -> },
    onAudioSeek: (String, Float) -> Unit = { _, _ -> },
    onAudioSpeedClick: () -> Unit = {},
    onLongPress: (ChatMessage) -> Unit = {},
    onLinkClick: (ChatMessage, String) -> Unit = { _, _ -> },
    onMentionClick: ((String, String) -> Unit)? = null,
    isGroup: Boolean = false,
    viewerAccountId: String = "",
    viewerUsername: String = "",
    viewerGroupRole: String? = null,
    isBlockedReplyTarget: Boolean = message.isReplyTargetBlocked,
    isBlockedReplyPeeked: Boolean = false,
    onToggleBlockedReplyPeek: (() -> Unit)? = null,
    hasReminder: Boolean = false
) {
    val context = LocalContext.current
    val metrics = LithoqMetrics
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = metrics.screenPaddingH, top = 1.dp, bottom = 1.dp),
        contentAlignment = Alignment.CenterEnd
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = metrics.chatBubbleMaxWidth)
                .pointerInput(message.id) {
                    detectTapGestures(
                        onLongPress = { onLongPress(message) }
                    )
                },
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomEnd = 2.dp,
                bottomStart = 16.dp
            ),
            color = Color(0xFFD8F0F4),
            border = if (isSearchFocused) BorderStroke(1.5.dp, Color(0xFFEAB308)) else BorderStroke(0.5.dp, Color(0xFFBEE0E8)),
            shadowElevation = if (isSearchFocused) 4.dp else 0.8.dp
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                // Quoted Reply Preview inside bubble
                if (!message.replyToText.isNullOrBlank()) {
                    QuotedReplySnippetInBubble(
                        replySender = message.replyToSender ?: "You",
                        replyText = message.replyToText,
                        accentColor = Color(0xFF1E758C),
                        bubbleBackground = Color(0xFFC7E7EF),
                        isBlockedTarget = isBlockedReplyTarget,
                        isPeeked = isBlockedReplyPeeked,
                        onPeekToggle = onToggleBlockedReplyPeek
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }

                val isMediaMessage = message.text.startsWith("[MEDIA:") || SovereignChunkCrypto.isBurnedViewOnceText(message.text)
                if (isMediaMessage) {
                    MediaOrAudioBubbleRouter(
                        message = message,
                        context = context,
                        textColor = Color(0xFF111B21),
                        subtextColor = Color(0xFF667781),
                        accentColor = Color(0xFF1E758C),
                        downloadingTicketIds = downloadingTicketIds,
                        mediaTransfers = mediaTransfers,
                        playingMessageId = playingMessageId,
                        isAudioPlaying = isAudioPlaying,
                        audioPositionMs = audioPositionMs,
                        audioDurationMs = audioDurationMs,
                        audioPlaybackSpeed = audioPlaybackSpeed,
                        onMediaClick = onMediaClick,
                        onCancelTransfer = onCancelTransfer,
                        onResumeTransfer = onResumeTransfer,
                        onTransferErrorClick = onTransferErrorClick,
                        onAudioToggleClick = onAudioToggleClick,
                        onAudioSeek = onAudioSeek,
                        onAudioSpeedClick = onAudioSpeedClick
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    SentMessageMetaRow(
                        message = message,
                        textSecondary = textSecondary,
                        hasReminder = hasReminder,
                        modifier = Modifier.align(Alignment.End)
                    )
                } else {
                    val richText = remember(
                        message.text,
                        searchQuery,
                        isSearchFocused,
                        isGroup,
                        viewerAccountId,
                        viewerUsername,
                        viewerGroupRole
                    ) {
                        buildBubbleRichText(
                            fullText = message.text,
                            searchQuery = searchQuery,
                            isActiveMatch = isSearchFocused,
                            linkColor = Color(0xFF134B59),
                            viewerAccountId = viewerAccountId,
                            viewerUsername = viewerUsername,
                            viewerGroupRole = viewerGroupRole,
                            isGroup = isGroup
                        )
                    }
                    InlineTimestampMessageText(
                        text = richText.annotated,
                        textColor = Color(0xFF111B21),
                        linkSpans = richText.linkSpans,
                        mentionSpans = richText.mentionSpans,
                        onLinkClick = { clickedUrl -> onLinkClick(message, clickedUrl) },
                        onMentionClick = onMentionClick,
                        onLongPress = { onLongPress(message) },
                        metaContent = {
                            SentMessageMetaRow(
                                message = message,
                                textSecondary = textSecondary,
                                hasReminder = hasReminder
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SentMessageMetaRow(
    message: ChatMessage,
    textSecondary: Color,
    modifier: Modifier = Modifier,
    hasReminder: Boolean = false
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = modifier
    ) {
        if (hasReminder) {
            Icon(
                imageVector = Icons.Default.Alarm,
                contentDescription = "Reminder scheduled",
                tint = Color(0xFF145363),
                modifier = Modifier
                    .size(11.dp)
                    .padding(end = 2.dp)
            )
        }
        if (message.isPinned) {
            Icon(
                imageVector = Icons.Default.PushPin,
                contentDescription = "Pinned",
                tint = Color(0xFF4F6B75),
                modifier = Modifier
                    .size(11.dp)
                    .padding(end = 2.dp)
            )
        }
        if (message.isStarred) {
            Icon(
                imageVector = Icons.Default.Star,
                contentDescription = "Starred",
                tint = Color(0xFFEAB308),
                modifier = Modifier
                    .size(12.dp)
                    .padding(end = 3.dp)
            )
        }
        if (message.expiresAt > 0L) {
            Icon(
                imageVector = Icons.Default.Schedule,
                contentDescription = "Disappearing message",
                tint = Color(0xFF4F6B75),
                modifier = Modifier
                    .size(11.dp)
                    .padding(end = 3.dp)
            )
        }
        if (message.isConfidential) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Confidential message",
                tint = Color(0xFF4F6B75),
                modifier = Modifier
                    .size(10.dp)
                    .padding(end = 3.dp)
            )
        }
        Text(
            text = message.timestamp,
            fontSize = 10.sp,
            color = Color(0xFF4F6B75)
        )
        Spacer(modifier = Modifier.width(3.dp))

        val (statusIcon, statusTint, statusDesc) = when {
            message.status == "SENDING" || message.id.startsWith("temp_") -> {
                Triple(Icons.Default.AccessTime, Color(0xFF5D7A84), "Sending")
            }
            message.status == "FAILED" -> {
                Triple(Icons.Default.ErrorOutline, Color(0xFFEF4444), "Failed to send")
            }
            message.status == "READ" || message.isRead -> {
                Triple(Icons.Default.DoneAll, Color(0xFF0284C7), "Read")
            }
            message.status == "DELIVERED" || message.isDelivered -> {
                Triple(Icons.Default.DoneAll, Color(0xFF5D7A84), "Delivered")
            }
            else -> {
                Triple(Icons.Default.Done, Color(0xFF5D7A84), "Sent")
            }
        }

        Icon(
            imageVector = statusIcon,
            contentDescription = statusDesc,
            tint = statusTint,
            modifier = Modifier.size(if (statusIcon == Icons.Default.AccessTime) 11.5.dp else 15.dp)
        )
    }
}

private inline fun <T> findTappedRangeHit(
    layout: TextLayoutResult,
    tapOffset: Offset,
    charOffset: Int,
    spans: List<T>,
    startSelector: (T) -> Int,
    endSelector: (T) -> Int
): T? {
    val textLen = layout.layoutInput.text.length
    return spans.firstOrNull { span ->
        val start = startSelector(span).coerceIn(0, textLen)
        val end = endSelector(span).coerceIn(0, textLen)
        if (end <= start) return@firstOrNull false
        if (charOffset in start until end) return@firstOrNull true
        if (charOffset == end) {
            val lastIdx = (end - 1).coerceAtLeast(start)
            val box = layout.getBoundingBox(lastIdx)
            tapOffset.x >= box.left && tapOffset.x <= box.right &&
                tapOffset.y >= box.top && tapOffset.y <= box.bottom
        } else {
            false
        }
    }
}

/**
 * Places message text and timestamp metadata on the same final line whenever horizontal width permits,
 * falling back cleanly to the line below only when the last line does not leave sufficient room.
 */
@Composable
private fun InlineTimestampMessageText(
    text: AnnotatedString,
    textColor: Color,
    metaContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    linkSpans: List<BubbleUrlSpan> = emptyList(),
    mentionSpans: List<BubbleMentionHitSpan> = emptyList(),
    onLinkClick: ((String) -> Unit)? = null,
    onMentionClick: ((String, String) -> Unit)? = null,
    onLongPress: (() -> Unit)? = null
) {
    val layoutHolder = remember(text) { arrayOfNulls<TextLayoutResult>(1) }
    val hasInteractiveSpans = (linkSpans.isNotEmpty() && onLinkClick != null) ||
        (mentionSpans.isNotEmpty() && onMentionClick != null)
    val textModifier = if (hasInteractiveSpans) {
        Modifier.pointerInput(text, linkSpans, mentionSpans, onLinkClick, onMentionClick, onLongPress) {
            detectTapGestures(
                onLongPress = onLongPress?.let { lp -> { lp() } },
                onTap = { tapOffset ->
                    val layout = layoutHolder[0] ?: return@detectTapGestures
                    if (layout.lineCount <= 0) return@detectTapGestures
                    val line = layout.getLineForVerticalPosition(tapOffset.y)
                    val lineLeft = layout.getLineLeft(line)
                    val lineRight = layout.getLineRight(line)
                    if (tapOffset.x < lineLeft || tapOffset.x > lineRight) return@detectTapGestures
                    val charOffset = layout.getOffsetForPosition(tapOffset)
                    val linkHit = if (onLinkClick != null) {
                        findTappedRangeHit(layout, tapOffset, charOffset, linkSpans, { it.start }, { it.end })
                    } else {
                        null
                    }
                    if (linkHit != null) {
                        onLinkClick?.invoke(linkHit.url)
                        return@detectTapGestures
                    }
                    val mentionHit = if (onMentionClick != null) {
                        findTappedRangeHit(layout, tapOffset, charOffset, mentionSpans, { it.start }, { it.end })
                    } else {
                        null
                    }
                    if (mentionHit != null) {
                        onMentionClick?.invoke(mentionHit.targetAccountId, mentionHit.targetUsername)
                    }
                }
            )
        }
    } else {
        Modifier
    }
    Layout(
        content = {
            Text(
                text = text,
                fontSize = 14.sp,
                color = textColor,
                lineHeight = 19.sp,
                onTextLayout = { layoutHolder[0] = it },
                modifier = textModifier
            )
            metaContent()
        },
        modifier = modifier
    ) { measurables, constraints ->
        val metaPlaceable = measurables[1].measure(Constraints())
        val textPlaceable = measurables[0].measure(constraints.copy(minWidth = 0))
        val textLayout = layoutHolder[0]
        val gapPx = 8.dp.roundToPx()
        val dropGapPx = 2.dp.roundToPx()
        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE

        if (textLayout != null && textLayout.lineCount > 0) {
            val lastLine = textLayout.lineCount - 1
            val lastLineRightPx = ceil(textLayout.getLineRight(lastLine)).toInt()
            val lastLineTopPx = textLayout.getLineTop(lastLine).toInt()
            val lastLineBottomPx = textLayout.getLineBottom(lastLine).toInt()
            val neededSameLineWidth = lastLineRightPx + gapPx + metaPlaceable.width

            if (neededSameLineWidth <= maxW) {
                val width = maxOf(constraints.minWidth, textPlaceable.width, neededSameLineWidth)
                    .coerceAtMost(maxW)
                val height = maxOf(constraints.minHeight, textPlaceable.height, lastLineTopPx + metaPlaceable.height)
                    .coerceAtMost(constraints.maxHeight)
                val metaX = (width - metaPlaceable.width).coerceAtLeast(lastLineRightPx + gapPx)
                val baselineCenteredY = lastLineTopPx +
                    ((lastLineBottomPx - lastLineTopPx - metaPlaceable.height) / 2) +
                    2.dp.roundToPx()
                val metaY = baselineCenteredY
                    .coerceAtLeast(lastLineTopPx)
                    .coerceAtMost((height - metaPlaceable.height).coerceAtLeast(0))

                return@Layout layout(width, height) {
                    textPlaceable.placeRelative(0, 0)
                    metaPlaceable.placeRelative(metaX, metaY)
                }
            }
        }

        val width = maxOf(constraints.minWidth, textPlaceable.width, metaPlaceable.width)
            .coerceAtMost(maxW)
        val height = maxOf(constraints.minHeight, textPlaceable.height + dropGapPx + metaPlaceable.height)
            .coerceAtMost(constraints.maxHeight)
        val metaX = (width - metaPlaceable.width).coerceAtLeast(0)
        val metaY = textPlaceable.height + dropGapPx

        layout(width, height) {
            textPlaceable.placeRelative(0, 0)
            metaPlaceable.placeRelative(metaX, metaY)
        }
    }
}

/**
 * Quoted Reply header rendered directly inside the chat bubble.
 */
@Composable
fun QuotedReplySnippetInBubble(
    replySender: String,
    replyText: String,
    accentColor: Color,
    bubbleBackground: Color,
    isBlockedTarget: Boolean = false,
    isPeeked: Boolean = false,
    onPeekToggle: (() -> Unit)? = null
) {
    val effectiveAccent = if (isBlockedTarget) Color(0xFFDC2626) else accentColor
    val effectiveBackground = if (isBlockedTarget) Color(0xFFFEF2F2) else bubbleBackground

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = effectiveBackground,
        border = if (isBlockedTarget) BorderStroke(0.6.dp, Color(0xFFFECACA)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isBlockedTarget && onPeekToggle != null) {
                    Modifier.clickable { onPeekToggle() }
                } else {
                    Modifier
                }
            )
    ) {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(
                modifier = Modifier
                    .width(3.5.dp)
                    .fillMaxHeight()
                    .background(effectiveAccent)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (isBlockedTarget) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = "Blocked member",
                            tint = Color(0xFFDC2626),
                            modifier = Modifier.size(11.5.dp)
                        )
                    }
                    Text(
                        text = when {
                            isBlockedTarget && isPeeked -> "$replySender • Tap to hide"
                            isBlockedTarget -> "Blocked member"
                            else -> replySender
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = effectiveAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val formattedBody = when {
                    SovereignChunkCrypto.isBurnedViewOnceText(replyText) -> "Opened view-once media"
                    SovereignChunkCrypto.isViewOnceSealed(replyText) -> "① View-once media"
                    PollWireCodec.isPollMessage(replyText) -> PollWireCodec.plainSummary(replyText)
                    replyText.startsWith("[MEDIA:audio/") -> "🎤 Voice note"
                    replyText.startsWith("[MEDIA:") -> "📎 Media attachment"
                    else -> LithoqRichTextCodec.plainText(replyText)
                }
                Text(
                    text = if (isBlockedTarget && !isPeeked) {
                        "Hidden message • Tap to peek"
                    } else {
                        formattedBody
                    },
                    fontSize = 11.5.sp,
                    color = if (isBlockedTarget && !isPeeked) Color(0xFF991B1B) else Color(0xFF475569),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 15.sp
                )
            }
        }
    }
}

@Composable
private fun MediaOrAudioBubbleRouter(
    message: ChatMessage,
    context: android.content.Context,
    textColor: Color,
    subtextColor: Color,
    accentColor: Color,
    downloadingTicketIds: Set<String>,
    mediaTransfers: Map<String, MediaTransferProgress>,
    playingMessageId: String?,
    isAudioPlaying: Boolean,
    audioPositionMs: Long,
    audioDurationMs: Long,
    audioPlaybackSpeed: Float,
    onMediaClick: (String) -> Unit,
    onCancelTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onTransferErrorClick: (String, String) -> Unit,
    onAudioToggleClick: (String, String) -> Unit,
    onAudioSeek: (String, Float) -> Unit,
    onAudioSpeedClick: () -> Unit
) {
    val parsed = remember(message.text) { SovereignChunkCrypto.decodeDescriptor(message.text) }
    val transferProgress = mediaTransfers[message.id] ?: run {
        val tId = parsed?.blobId ?: ""
        mediaTransfers[tId]
    }
    val isFailed = message.status == "FAILED"

    if (SovereignChunkCrypto.isBurnedViewOnceText(message.text)) {
        val burnedMime = SovereignChunkCrypto.parseBurnedViewOnceMime(message.text)
        ViewOnceBurnedBubbleCard(
            mimeType = burnedMime,
            textColor = textColor,
            subtextColor = subtextColor
        )
        return
    }

    if (SovereignChunkCrypto.isViewOnceSealed(message.text) ||
        (message.id.startsWith("temp_") && message.text.contains("\"vo\":true"))
    ) {
        val partsVo = remember(message.text) {
            message.text.removePrefix("[MEDIA:").removeSuffix("]").split(":")
        }
        val mimeVo = parsed?.mimeType ?: partsVo.getOrNull(0) ?: ""
        val blobVo = parsed?.blobId ?: partsVo.getOrNull(1) ?: ""
        val transferKeyVo = transferProgress?.transferKey
            ?: if (message.id.startsWith("temp_")) message.id else blobVo
        ViewOnceSealedBubbleCard(
            mimeType = mimeVo,
            transferKey = transferKeyVo,
            isFromMe = message.isFromMe,
            isPending = blobVo.isBlank() || blobVo.equals("pending", ignoreCase = true),
            isFailed = isFailed,
            isDownloading = downloadingTicketIds.contains(blobVo),
            transferProgress = transferProgress,
            textColor = textColor,
            subtextColor = subtextColor,
            accentColor = accentColor,
            onClick = { onMediaClick(message.text) },
            onCancelTransfer = onCancelTransfer,
            onResumeTransfer = onResumeTransfer,
            onTransferErrorClick = onTransferErrorClick
        )
        return
    }

    val parts = remember(message.text) {
        message.text.removePrefix("[MEDIA:").removeSuffix("]").split(":")
    }
    val mimeType = parsed?.mimeType ?: parts.getOrNull(0) ?: ""
    val ticketId = parsed?.blobId ?: parts.getOrNull(1) ?: ""
    val fileName = parsed?.fileName ?: parts.getOrNull(5) ?: ""
    val isDownloading = downloadingTicketIds.contains(ticketId)
    val isDownloaded = fileName.isNotBlank() && try {
        ChatFileHelper.hasCachedMedia(context, ticketId, fileName)
    } catch (_: Exception) {
        false
    }

    if (mimeType.startsWith("audio/", ignoreCase = true)) {
        val isActive = playingMessageId == message.id
        val envDur = parsed?.envelope?.dur ?: 0L
        val displayDur = if (isActive && audioDurationMs > 0L) audioDurationMs else envDur
        val bars = remember(parsed?.envelope?.wf) {
            WaveformCodec.decodeBars(parsed?.envelope?.wf ?: "")
        }
        val progress = if (isActive && displayDur > 0L) {
            (audioPositionMs.toFloat() / displayDur.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        val activeTransferKey = transferProgress?.transferKey ?: if (message.id.startsWith("temp_")) message.id else ticketId
        VoiceNoteBubbleContent(
            isActive = isActive,
            isPlaying = isActive && isAudioPlaying,
            isDownloading = isDownloading,
            isDownloaded = isDownloaded,
            transferProgress = transferProgress,
            isFailed = isFailed,
            durationMs = displayDur,
            positionMs = if (isActive) audioPositionMs else 0L,
            progress = progress,
            speed = if (isActive) audioPlaybackSpeed else 1.0f,
            waveformBars = bars,
            textColor = textColor,
            subtextColor = subtextColor,
            accentColor = accentColor,
            onTogglePlay = {
                when {
                    transferProgress != null && (
                        transferProgress.status == TransferStatus.ACTIVE ||
                            transferProgress.status == TransferStatus.AUTO_RETRYING ||
                            transferProgress.status == TransferStatus.PREPARING
                        ) -> onCancelTransfer(activeTransferKey)
                    transferProgress != null && (
                        transferProgress.status == TransferStatus.PAUSED ||
                            transferProgress.status == TransferStatus.FAILED
                        ) -> onResumeTransfer(activeTransferKey)
                    isFailed -> onTransferErrorClick(message.id, "Voice note")
                    else -> onAudioToggleClick(message.id, message.text)
                }
            },
            onSeek = { frac -> onAudioSeek(message.id, frac) },
            onSpeedClick = onAudioSpeedClick
        )
    } else {
        MediaAttachmentBubbleContent(
            messageId = message.id,
            rawText = message.text,
            isFromMe = message.isFromMe,
            isFailed = isFailed,
            transferProgress = transferProgress,
            textColor = textColor,
            subtextColor = subtextColor,
            accentColor = accentColor,
            isDownloading = isDownloading,
            isDownloaded = isDownloaded,
            onClick = { onMediaClick(message.text) },
            onCancelTransfer = onCancelTransfer,
            onResumeTransfer = onResumeTransfer,
            onTransferErrorClick = onTransferErrorClick
        )
    }
}

@Composable
fun VoiceNoteBubbleContent(
    isActive: Boolean,
    isPlaying: Boolean,
    isDownloading: Boolean,
    isDownloaded: Boolean,
    transferProgress: MediaTransferProgress? = null,
    isFailed: Boolean = false,
    durationMs: Long,
    positionMs: Long,
    progress: Float,
    speed: Float,
    waveformBars: FloatArray,
    textColor: Color,
    subtextColor: Color,
    accentColor: Color,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onSpeedClick: () -> Unit
) {
    val speedLabel = when {
        abs(speed - 1.5f) < 0.05f -> "1.5x"
        abs(speed - 2.0f) < 0.05f -> "2x"
        else -> "1x"
    }
    val isTransferBusy = transferProgress != null && (
        transferProgress.status == TransferStatus.PREPARING ||
            transferProgress.status == TransferStatus.ACTIVE ||
            transferProgress.status == TransferStatus.AUTO_RETRYING
        )
    val isTransferPaused = transferProgress?.status == TransferStatus.PAUSED ||
        transferProgress?.status == TransferStatus.FAILED ||
        isFailed
    val timeText = when {
        transferProgress != null && transferProgress.status != TransferStatus.COMPLETED ->
            transferStatusLabel(transferProgress, isFailed)
        isFailed -> "Paused • Tap ↻ to resume"
        isActive && durationMs > 0L -> "${formatVoiceDuration(positionMs)} / ${formatVoiceDuration(durationMs)}"
        durationMs > 0L -> formatVoiceDuration(durationMs)
        isDownloaded -> "Voice note • Ready"
        else -> "Voice note"
    }

    val metrics = LithoqMetrics
    Row(
        modifier = Modifier
            .widthIn(
                min = if (metrics.isNarrow) 176.dp else 205.dp,
                max = metrics.mediaBubbleWidth
            )
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            onClick = onTogglePlay,
            shape = CircleShape,
            color = if (isTransferPaused) Color(0xFFD97706) else accentColor,
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                when {
                    isTransferBusy || isDownloading -> {
                        val ringFraction = transferProgress?.progressFraction ?: 0f
                        if (ringFraction > 0f) {
                            CircularProgressIndicator(
                                progress = { ringFraction },
                                modifier = Modifier.size(34.dp),
                                strokeWidth = 2.5.dp,
                                color = Color.White,
                                trackColor = Color.White.copy(alpha = 0.25f)
                            )
                        } else {
                            CircularProgressIndicator(
                                modifier = Modifier.size(30.dp),
                                strokeWidth = 2.2.dp,
                                color = Color.White
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    isTransferPaused -> {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Resume",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    else -> {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .pointerInput(isActive, durationMs) {
                        detectTapGestures { offset ->
                            if (isActive && size.width > 0) {
                                onSeek((offset.x / size.width.toFloat()).coerceIn(0f, 1f))
                            } else {
                                onTogglePlay()
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val barCount = waveformBars.size.coerceAtLeast(1)
                val activeCutoff = (progress * barCount).toInt()
                for (idx in 0 until barCount) {
                    val frac = waveformBars[idx].coerceIn(0.12f, 1f)
                    val filled = isActive && idx <= activeCutoff
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((6 + 18 * frac).dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(if (filled) accentColor else subtextColor.copy(alpha = 0.34f))
                    )
                }
            }

            Spacer(modifier = Modifier.height(3.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = subtextColor,
                        modifier = Modifier.size(10.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = timeText,
                        fontSize = 10.5.sp,
                        color = textColor.copy(alpha = 0.78f),
                        fontWeight = FontWeight.Medium
                    )
                }

                if (isActive) {
                    Surface(
                        onClick = onSpeedClick,
                        shape = RoundedCornerShape(10.dp),
                        color = accentColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = speedLabel,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Voice Note",
                        tint = accentColor.copy(alpha = 0.8f),
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }
    }
}

private fun formatVoiceDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun transferStatusLabel(
    progress: MediaTransferProgress?,
    isFailed: Boolean
): String {
    if (progress == null) {
        return if (isFailed) "Paused • Tap ↻ to resume" else "Preparing..."
    }
    return when (progress.status) {
        TransferStatus.PREPARING -> "Preparing..."
        TransferStatus.ACTIVE -> if (progress.direction == TransferDirection.UPLOAD) {
            "Uploading • ${progress.percentInt}%"
        } else {
            "Downloading • ${progress.percentInt}%"
        }
        TransferStatus.AUTO_RETRYING -> if (progress.retryInSeconds > 0) {
            "Reconnecting • retrying in ${progress.retryInSeconds}s"
        } else {
            "Reconnecting..."
        }
        TransferStatus.PAUSED -> if (progress.direction == TransferDirection.DOWNLOAD && progress.bytesTransferred > 0L) {
            "Download paused • ${progress.percentInt}%"
        } else {
            "Paused • Tap ↻ to resume"
        }
        TransferStatus.FAILED -> "Paused • Tap ↻ to resume"
        TransferStatus.COMPLETED -> "Done"
    }
}

@Composable
private fun SimpleTransferProgressTrack(
    progress: MediaTransferProgress,
    accentColor: Color,
    subtextColor: Color
) {
    val animatedFraction by animateFloatAsState(
        targetValue = progress.progressFraction,
        label = "TransferProgress"
    )
    val fillColor = when (progress.status) {
        TransferStatus.AUTO_RETRYING -> Color(0xFFD97706)
        TransferStatus.PAUSED, TransferStatus.FAILED -> Color(0xFF94A3B8)
        else -> accentColor
    }
    val trackColor = Color(0xFF0F172A).copy(alpha = 0.10f)

    Spacer(modifier = Modifier.height(7.dp))
    if (progress.totalBytes > 0L && progress.status != TransferStatus.PREPARING) {
        LinearProgressIndicator(
            progress = { animatedFraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = fillColor,
            trackColor = trackColor,
            strokeCap = StrokeCap.Round
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = SovereignFileSanitizer.formatTransferProgressSize(
                    progress.bytesTransferred,
                    progress.totalBytes
                ),
                fontSize = 10.sp,
                color = subtextColor
            )
            Text(
                text = "${progress.percentInt}%",
                fontSize = 10.sp,
                color = subtextColor,
                fontWeight = FontWeight.Medium
            )
        }
    } else {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = fillColor,
            trackColor = trackColor
        )
    }
}

@Composable
fun MediaAttachmentBubbleContent(
    messageId: String = "",
    rawText: String,
    isFromMe: Boolean = false,
    isFailed: Boolean = false,
    transferProgress: MediaTransferProgress? = null,
    textColor: Color,
    subtextColor: Color,
    accentColor: Color,
    isDownloading: Boolean = false,
    isDownloaded: Boolean = false,
    onClick: () -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    onTransferErrorClick: (String, String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val display = remember(rawText, isFromMe) {
        ChatFileHelper.resolveDisplayNames(context, rawText, isFromMe)
    }
    val parsed = remember(rawText) { SovereignChunkCrypto.decodeDescriptor(rawText) }
    val parts = remember(rawText) {
        rawText.removePrefix("[MEDIA:").removeSuffix("]").split(":")
    }
    val mimeType = display.mimeType
    val wireFileName = parsed?.fileName?.takeIf { it.isNotBlank() }
        ?: parts.getOrNull(5)?.takeIf { it.isNotBlank() }
        ?: ""
    val envThumb = parsed?.envelope?.tb.orEmpty()
    val envDurationMs = parsed?.envelope?.dur ?: 0L
    val sizeLabel = SovereignFileSanitizer.formatCompactFileSize(
        parsed?.envelope?.sz ?: transferProgress?.totalBytes ?: 0L
    )
    val durationLabel = SovereignFileSanitizer.formatMediaDuration(envDurationMs)

    val isImage = mimeType.startsWith("image/", ignoreCase = true)
    val isVideo = mimeType.startsWith("video/", ignoreCase = true)
    val transferKey = transferProgress?.transferKey
        ?: if (messageId.startsWith("temp_")) messageId else display.blobId

    if (isImage || isVideo) {
        VisualMediaBubbleContent(
            messageId = messageId,
            blobId = display.blobId,
            transferKey = transferKey,
            wireFileName = wireFileName,
            primaryName = display.primaryName,
            sentAsLabel = display.sentAsLabel,
            mimeType = mimeType,
            isVideo = isVideo,
            isPending = display.isPending,
            isFailed = isFailed,
            isDownloading = isDownloading,
            isDownloaded = isDownloaded,
            transferProgress = transferProgress,
            envThumbB64 = envThumb,
            durationLabel = durationLabel,
            sizeLabel = sizeLabel,
            textColor = textColor,
            subtextColor = subtextColor,
            accentColor = accentColor,
            onClick = onClick,
            onCancelTransfer = onCancelTransfer,
            onResumeTransfer = onResumeTransfer,
            onTransferErrorClick = onTransferErrorClick
        )
        return
    }

    val icon = when {
        mimeType.contains("pdf") || mimeType.contains("doc") -> Icons.Default.Description
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
    val isFlattenedPdf = parsed?.envelope?.fp == true
    val sizeSuffix = buildString {
        if (sizeLabel.isNotBlank()) append(" • $sizeLabel")
        if (isFlattenedPdf) append(" • Flattened")
    }

    val isActiveTransfer = transferProgress != null && (
        transferProgress.status == TransferStatus.PREPARING ||
            transferProgress.status == TransferStatus.ACTIVE ||
            transferProgress.status == TransferStatus.AUTO_RETRYING
        )
    val isPausedOrFailed = transferProgress?.status == TransferStatus.PAUSED ||
        transferProgress?.status == TransferStatus.FAILED ||
        isFailed

    val iconTint = when {
        transferProgress?.status == TransferStatus.AUTO_RETRYING -> Color(0xFFD97706)
        transferProgress?.status == TransferStatus.FAILED || isFailed -> Color(0xFFDC2626)
        transferProgress?.status == TransferStatus.PAUSED -> Color(0xFFD97706)
        else -> accentColor
    }

    val statusText = when {
        transferProgress != null && transferProgress.status != TransferStatus.COMPLETED ->
            transferStatusLabel(transferProgress, isFailed)
        display.isPending && isFailed -> "Paused • Tap ↻ to resume"
        display.isPending -> "Uploading..."
        isDownloading -> "Downloading..."
        isDownloaded -> "Tap to open$sizeSuffix"
        else -> "Tap to download$sizeSuffix"
    }

    val statusTextColor = when {
        transferProgress?.status == TransferStatus.AUTO_RETRYING -> Color(0xFFD97706)
        transferProgress?.status == TransferStatus.PAUSED -> Color(0xFFD97706)
        transferProgress?.status == TransferStatus.FAILED || (display.isPending && isFailed) -> Color(0xFFDC2626)
        isActiveTransfer || isDownloading || display.isPending -> accentColor
        else -> subtextColor
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable {
                when {
                    isPausedOrFailed && transferProgress == null ->
                        onTransferErrorClick(transferKey, display.primaryName)
                    isPausedOrFailed ->
                        onTransferErrorClick(transferKey, display.primaryName)
                    else -> onClick()
                }
            }
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(iconTint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = display.primaryName,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                display.sentAsLabel?.let { anonName ->
                    Text(
                        text = "Sent as $anonName",
                        fontSize = 9.5.sp,
                        color = subtextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = statusText,
                    fontSize = 10.5.sp,
                    fontWeight = if (isActiveTransfer || isPausedOrFailed) FontWeight.SemiBold else FontWeight.Normal,
                    color = statusTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))

            when {
                isActiveTransfer -> {
                    Surface(
                        onClick = { onCancelTransfer(transferKey) },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, Color(0xFF0F172A).copy(alpha = 0.10f)),
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel",
                                tint = subtextColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                isPausedOrFailed -> {
                    Surface(
                        onClick = {
                            if (transferProgress != null || isFromMe) {
                                onResumeTransfer(transferKey)
                            } else {
                                onClick()
                            }
                        },
                        shape = CircleShape,
                        color = accentColor,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Resume",
                                tint = Color.White,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
                isDownloading -> {
                    Surface(
                        onClick = { onCancelTransfer(display.blobId) },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, Color(0xFF0F172A).copy(alpha = 0.10f)),
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel",
                                tint = subtextColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                isDownloaded -> {
                    Icon(
                        imageVector = Icons.Default.FileOpen,
                        contentDescription = "Open",
                        tint = accentColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
                else -> {
                    Surface(
                        onClick = onClick,
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, Color(0xFF0F172A).copy(alpha = 0.10f)),
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "Download",
                                tint = accentColor,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }

        if (transferProgress != null && transferProgress.status != TransferStatus.COMPLETED) {
            SimpleTransferProgressTrack(
                progress = transferProgress,
                accentColor = accentColor,
                subtextColor = subtextColor
            )
        }
    }
}

@Composable
private fun VisualMediaBubbleContent(
    messageId: String,
    blobId: String,
    transferKey: String,
    wireFileName: String,
    primaryName: String,
    sentAsLabel: String?,
    mimeType: String,
    isVideo: Boolean,
    isPending: Boolean,
    isFailed: Boolean,
    isDownloading: Boolean,
    isDownloaded: Boolean,
    transferProgress: MediaTransferProgress?,
    envThumbB64: String,
    durationLabel: String,
    sizeLabel: String,
    textColor: Color,
    subtextColor: Color,
    accentColor: Color,
    onClick: () -> Unit,
    onCancelTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onTransferErrorClick: (String, String) -> Unit
) {
    val context = LocalContext.current
    val metrics = LithoqMetrics

    val blurredBitmap = remember(envThumbB64) {
        MediaPreviewLoader.decodeBlurredThumb(envThumbB64)
    }
    val localFile = remember(blobId, wireFileName, isDownloaded) {
        if (isDownloaded && blobId.isNotBlank() && wireFileName.isNotBlank()) {
            try {
                ChatFileHelper.resolveExistingMediaCacheFile(context, blobId, wireFileName)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }
    var loadedBitmap by remember(blobId, isDownloaded) {
        mutableStateOf(
            if (isDownloaded) MediaPreviewLoader.getCachedPreviewBitmap(blobId, 480) else null
        )
    }
    LaunchedEffect(blobId, isDownloaded, localFile) {
        if (isDownloaded && localFile != null) {
            loadedBitmap = MediaPreviewLoader.loadPreviewBitmap(
                context = context,
                blobId = blobId,
                localFile = localFile,
                mimeType = mimeType,
                maxDimensionPx = 480
            )
        }
    }

    val activeBitmap = loadedBitmap ?: blurredBitmap
    val isActiveTransfer = transferProgress != null && (
        transferProgress.status == TransferStatus.PREPARING ||
            transferProgress.status == TransferStatus.ACTIVE ||
            transferProgress.status == TransferStatus.AUTO_RETRYING
        )
    val isPausedOrFailed = transferProgress?.status == TransferStatus.PAUSED ||
        transferProgress?.status == TransferStatus.FAILED ||
        (isPending && isFailed)

    Column(
        modifier = Modifier
            .widthIn(min = 180.dp, max = metrics.mediaBubbleWidth)
            .clickable {
                when {
                    isPausedOrFailed && isPending -> onTransferErrorClick(transferKey, primaryName)
                    else -> onClick()
                }
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(172.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1E293B)),
            contentAlignment = Alignment.Center
        ) {
            if (activeBitmap != null) {
                Image(
                    bitmap = activeBitmap.asImageBitmap(),
                    contentDescription = if (isVideo) "Video preview" else "Image preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = if (isVideo) Icons.Default.Videocam else Icons.Default.Image,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(40.dp)
                )
            }

            if (isVideo && !isPending && !isDownloading && !isActiveTransfer && !isPausedOrFailed) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isDownloaded) Icons.Default.PlayArrow else Icons.Default.Download,
                        contentDescription = if (isDownloaded) "Play video" else "Download video",
                        tint = Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            when {
                isActiveTransfer || isPending || isDownloading -> {
                    val progressFrac by animateFloatAsState(
                        targetValue = transferProgress?.progressFraction ?: 0f,
                        label = "MediaRingProgress"
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            onClick = { onCancelTransfer(transferKey) },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.62f),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                val ringColor = if (transferProgress?.status == TransferStatus.AUTO_RETRYING) {
                                    Color(0xFFF59E0B)
                                } else {
                                    Color.White
                                }
                                if (transferProgress != null && transferProgress.totalBytes > 0L) {
                                    CircularProgressIndicator(
                                        progress = { progressFrac },
                                        modifier = Modifier.size(44.dp),
                                        strokeWidth = 3.dp,
                                        color = ringColor,
                                        trackColor = Color.White.copy(alpha = 0.22f)
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(38.dp),
                                        strokeWidth = 2.5.dp,
                                        color = ringColor
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Cancel",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        val pillText = when {
                            transferProgress?.status == TransferStatus.AUTO_RETRYING && transferProgress.retryInSeconds > 0 ->
                                "Retrying in ${transferProgress.retryInSeconds}s"
                            transferProgress != null && transferProgress.totalBytes > 0L ->
                                SovereignFileSanitizer.formatTransferProgressSize(
                                    transferProgress.bytesTransferred,
                                    transferProgress.totalBytes
                                )
                            isPending -> "Uploading..."
                            else -> "Downloading..."
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.Black.copy(alpha = 0.62f)
                        ) {
                            Text(
                                text = pillText,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                isPausedOrFailed -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            onClick = { onResumeTransfer(transferKey) },
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.68f),
                            modifier = Modifier.size(52.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Resume",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = Color.Black.copy(alpha = 0.62f)
                        ) {
                            val label = if (transferProgress != null && transferProgress.totalBytes > 0L) {
                                "Resume • ${transferProgress.percentInt}%"
                            } else {
                                "Tap to retry"
                            }
                            Text(
                                text = label,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                !isDownloaded && !isVideo -> {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Color.Black.copy(alpha = 0.65f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = "Download",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (sizeLabel.isNotBlank()) sizeLabel else "View",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            if (isVideo && (durationLabel.isNotBlank() || sizeLabel.isNotBlank())) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.62f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Videocam,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(11.dp)
                        )
                        val pillText = listOfNotNull(
                            durationLabel.takeIf { it.isNotBlank() },
                            sizeLabel.takeIf { !isDownloaded && it.isNotBlank() }
                        ).joinToString(" • ")
                        Text(
                            text = pillText,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White
                        )
                    }
                }
            } else if (isDownloaded && sizeLabel.isNotBlank()) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.50f)
                ) {
                    Text(
                        text = sizeLabel,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = primaryName,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        sentAsLabel?.let { anonName ->
            Text(
                text = "Sent as $anonName",
                fontSize = 9.5.sp,
                color = subtextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (transferProgress != null && transferProgress.status != TransferStatus.COMPLETED) {
            Text(
                text = transferStatusLabel(transferProgress, isFailed),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = when (transferProgress.status) {
                    TransferStatus.AUTO_RETRYING, TransferStatus.PAUSED -> Color(0xFFD97706)
                    TransferStatus.FAILED -> Color(0xFFDC2626)
                    else -> accentColor
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ViewOnceSealedBubbleCard(
    mimeType: String,
    transferKey: String,
    isFromMe: Boolean,
    isPending: Boolean,
    isFailed: Boolean,
    isDownloading: Boolean,
    transferProgress: MediaTransferProgress?,
    textColor: Color,
    subtextColor: Color,
    accentColor: Color,
    onClick: () -> Unit,
    onCancelTransfer: (String) -> Unit,
    onResumeTransfer: (String) -> Unit,
    onTransferErrorClick: (String, String) -> Unit
) {
    val label = SovereignChunkCrypto.viewOnceCategoryLabel(mimeType)
    val isActiveTransfer = transferProgress != null && (
        transferProgress.status == TransferStatus.PREPARING ||
            transferProgress.status == TransferStatus.ACTIVE ||
            transferProgress.status == TransferStatus.AUTO_RETRYING
        )
    val isPausedOrFailed = transferProgress?.status == TransferStatus.PAUSED ||
        transferProgress?.status == TransferStatus.FAILED ||
        isFailed
    val voAmber = Color(0xFFD97706)

    val subtitleText = when {
        transferProgress != null && transferProgress.status != TransferStatus.COMPLETED ->
            transferStatusLabel(transferProgress, isFailed)
        isPending && isFailed -> "Paused • Tap ↻ to resume"
        isPending -> "Encrypting & uploading..."
        isDownloading -> "Preparing secure preview..."
        isFromMe -> "Sent • View once"
        else -> "Tap to view once"
    }

    Column(
        modifier = Modifier
            .widthIn(min = 178.dp, max = LithoqMetrics.mediaBubbleWidth)
            .clip(RoundedCornerShape(10.dp))
            .clickable {
                when {
                    isPausedOrFailed -> onTransferErrorClick(transferKey, "View-once $label")
                    !isFromMe -> onClick()
                }
            }
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(voAmber.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.LooksOne,
                    contentDescription = "View once",
                    tint = voAmber,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label.replaceFirstChar { it.uppercaseChar() },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitleText,
                    fontSize = 11.sp,
                    color = if (isPausedOrFailed) Color(0xFFDC2626) else subtextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            when {
                isActiveTransfer || isDownloading -> {
                    Surface(
                        onClick = { onCancelTransfer(transferKey) },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Cancel",
                                tint = subtextColor,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
                isPausedOrFailed -> {
                    Surface(
                        onClick = { onResumeTransfer(transferKey) },
                        shape = CircleShape,
                        color = accentColor,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Retry",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
        if (transferProgress != null && transferProgress.status != TransferStatus.COMPLETED) {
            SimpleTransferProgressTrack(
                progress = transferProgress,
                accentColor = voAmber,
                subtextColor = subtextColor
            )
        }
    }
}

@Composable
private fun ViewOnceBurnedBubbleCard(
    mimeType: String,
    textColor: Color,
    subtextColor: Color
) {
    val label = SovereignChunkCrypto.viewOnceCategoryLabel(mimeType)
    Row(
        modifier = Modifier
            .padding(vertical = 3.dp)
            .widthIn(min = 140.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Default.CheckCircleOutline,
            contentDescription = "Opened",
            tint = subtextColor,
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = "Opened view-once $label",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = subtextColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
