package app.platform.client.ui.screens.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.theme.LithoqMetrics
import kotlin.math.abs

private val AVATAR_GRADIENT_PALETTE: List<Pair<Color, Color>> = listOf(
    Color(0xFF0EA5E9) to Color(0xFF0284C7), // Ocean blue
    Color(0xFFF43F5E) to Color(0xFFE11D48), // Warm coral
    Color(0xFF10B981) to Color(0xFF059669), // Sage emerald
    Color(0xFF6366F1) to Color(0xFF4F46E5), // Indigo
    Color(0xFFF59E0B) to Color(0xFFD97706), // Amber
    Color(0xFF8B5CF6) to Color(0xFF7C3AED), // Soft violet
    Color(0xFF14B8A6) to Color(0xFF0D9488), // Teal
    Color(0xFF64748B) to Color(0xFF475569)  // Cool slate
)

/**
 * Deterministic avatar gradient palette keyed by conversation or user identifier.
 */
fun getSovereignGradient(id: String): Brush {
    val pair = when {
        id.contains("alice", ignoreCase = true) -> AVATAR_GRADIENT_PALETTE[1]
        id.contains("engineering", ignoreCase = true) || id.contains("eng", ignoreCase = true) -> AVATAR_GRADIENT_PALETTE[3]
        id.contains("bob", ignoreCase = true) -> AVATAR_GRADIENT_PALETTE[2]
        id.contains("charlie", ignoreCase = true) -> AVATAR_GRADIENT_PALETTE[4]
        else -> {
            val index = if (id.isBlank()) 0 else abs(id.hashCode()) % AVATAR_GRADIENT_PALETTE.size
            AVATAR_GRADIENT_PALETTE[index]
        }
    }
    return Brush.linearGradient(listOf(pair.first, pair.second))
}

@Composable
private fun ChatFilterPill(
    label: String,
    count: Int? = null,
    selected: Boolean,
    onClick: () -> Unit,
    primaryTeal: Color,
    textSecondary: Color
) {
    val containerColor by animateColorAsState(
        targetValue = if (selected) Color(0xFFE6F4F8) else Color(0xFFF1F5F9),
        animationSpec = tween(durationMillis = 160),
        label = "FilterPillContainer"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) primaryTeal else textSecondary,
        animationSpec = tween(durationMillis = 160),
        label = "FilterPillContent"
    )

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1
            )
            if (count != null && count > 0) {
                Text(
                    text = if (count > 99) "99+" else count.toString(),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) primaryTeal else Color(0xFF475569)
                )
            }
        }
    }
}

/**
 * Main Chats Tab Content.
 * Renders pinned contacts, lightweight filter pills, and crisp conversation rows.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatsTabContent(
    chats: List<ChatItem>,
    onChatClick: (ChatItem) -> Unit,
    onOpenActions: (ChatItem) -> Unit,
    onPinMoreClick: () -> Unit = {},
    onStartChatClick: () -> Unit = onPinMoreClick,
    primaryTeal: Color = Color(0xFF1E758C),
    textPrimary: Color = Color(0xFF0F172A),
    textSecondary: Color = Color(0xFF64748B),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    var currentFilter by rememberSaveable { mutableStateOf("all") }
    val metrics = LithoqMetrics
    val chatListContext = LocalContext.current
    val hideAvatars = remember(chats) { DuressSecurityManager.isDuressModeActive(chatListContext) }

    val pinnedChats = remember(chats) { chats.filter { it.isPinned } }
    val allRecentChats = remember(chats) { chats.filter { !it.isPinned } }

    // Keep pinned chats visible when narrowing by Unread / Direct / Groups so nothing disappears
    val filteredChats = remember(chats, allRecentChats, currentFilter) {
        when (currentFilter) {
            "unread" -> chats.filter { it.unreadCount > 0 }
            "direct" -> chats.filter { !it.isGroup }
            "groups" -> chats.filter { it.isGroup }
            else -> allRecentChats
        }
    }

    val totalUnreadChats = remember(chats) { chats.count { it.unreadCount > 0 } }
    val dividerStartPadding = metrics.screenPaddingH + 48.dp + 14.dp

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White),
        contentPadding = PaddingValues(top = 4.dp, bottom = 104.dp)
    ) {
        // Pinned Contacts Strip (clean circular avatars, unread ring only when unread)
        if (pinnedChats.isNotEmpty()) {
            stickyHeader {
                Surface(
                    color = Color.White,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 10.dp)
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            contentPadding = PaddingValues(horizontal = metrics.screenPaddingH),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(pinnedChats, key = { it.id }) { chat ->
                                val hasUnread = chat.unreadCount > 0
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .width(64.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .combinedClickable(
                                            onClick = { onChatClick(chat) },
                                            onLongClick = { onOpenActions(chat) },
                                            onDoubleClick = { onOpenActions(chat) }
                                        )
                                        .padding(vertical = 2.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.size(56.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val ringModifier = if (hasUnread && !chat.isMuted) {
                                            Modifier
                                                .size(54.dp)
                                                .clip(CircleShape)
                                                .border(1.8.dp, primaryTeal, CircleShape)
                                                .padding(3.dp)
                                        } else {
                                            Modifier.size(50.dp)
                                        }

                                        Box(
                                            modifier = ringModifier,
                                            contentAlignment = Alignment.Center
                                        ) {
                                            SovereignCircularAvatar(
                                                identifier = chat.id,
                                                initials = chat.initials.ifBlank { chat.name.take(2).uppercase() },
                                                localPath = chat.avatarUrl,
                                                size = if (hasUnread && !chat.isMuted) 48.dp else 50.dp,
                                                fontSize = 15.sp,
                                                isHidden = hideAvatars || chat.isBlocked,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }

                                        if (hasUnread) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (chat.isMuted) Color(0xFFE2E8F0) else primaryTeal
                                                    )
                                                    .border(1.5.dp, Color.White, CircleShape)
                                                    .padding(horizontal = 4.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                                                    color = if (chat.isMuted) Color(0xFF475569) else Color.White,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(5.dp))

                                    Text(
                                        text = chat.name.split(" ").firstOrNull() ?: chat.name,
                                        fontSize = 12.sp,
                                        fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (hasUnread) textPrimary else Color(0xFF334155),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider(
                            thickness = 0.6.dp,
                            color = Color(0xFFF1F5F9),
                            modifier = Modifier.padding(horizontal = metrics.screenPaddingH)
                        )
                    }
                }
            }
        }

        // Quick Filter Pills Row (borderless soft pills, no divider underneath)
        item {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(
                    horizontal = metrics.screenPaddingH,
                    vertical = 8.dp
                ),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                item {
                    ChatFilterPill(
                        label = "All",
                        selected = currentFilter == "all",
                        onClick = { currentFilter = "all" },
                        primaryTeal = primaryTeal,
                        textSecondary = textSecondary
                    )
                }
                item {
                    ChatFilterPill(
                        label = "Unread",
                        count = totalUnreadChats,
                        selected = currentFilter == "unread",
                        onClick = { currentFilter = "unread" },
                        primaryTeal = primaryTeal,
                        textSecondary = textSecondary
                    )
                }
                item {
                    ChatFilterPill(
                        label = "Direct",
                        selected = currentFilter == "direct",
                        onClick = { currentFilter = "direct" },
                        primaryTeal = primaryTeal,
                        textSecondary = textSecondary
                    )
                }
                item {
                    ChatFilterPill(
                        label = "Groups",
                        selected = currentFilter == "groups",
                        onClick = { currentFilter = "groups" },
                        primaryTeal = primaryTeal,
                        textSecondary = textSecondary
                    )
                }
            }
        }

        // Empty State or Conversation Rows
        if (filteredChats.isEmpty()) {
            item {
                val (emptyTitle, emptyBody) = when {
                    chats.isEmpty() -> "No chats yet" to "Start a conversation and your messages will show up here."
                    currentFilter == "unread" -> "All caught up" to "You have no unread messages."
                    currentFilter == "direct" -> "No direct chats yet" to "Messages with contacts will appear here."
                    currentFilter == "groups" -> "No group chats yet" to "Create a group to chat with several people at once."
                    else -> "No matching chats" to "Try switching back to see all conversations."
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 56.dp, horizontal = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFF1F5F9)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = emptyTitle,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = emptyBody,
                            fontSize = 13.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center,
                            lineHeight = 18.sp
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        if (chats.isEmpty()) {
                            Button(
                                onClick = onStartChatClick,
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = "Start a chat",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                        } else if (currentFilter != "all") {
                            OutlinedButton(
                                onClick = { currentFilter = "all" },
                                shape = CircleShape,
                                border = BorderStroke(1.dp, borderLight),
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = "Show all chats",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = textPrimary
                                )
                            }
                        }
                    }
                }
            }
        } else {
            items(filteredChats, key = { it.id }) { chat ->
                val isUnread = chat.unreadCount > 0
                val isHighlightUnread = isUnread && !chat.isMuted
                val previewText = when {
                    chat.isBlocked -> "Blocked contact"
                    PollWireCodec.isPollMessage(chat.lastMessage) ->
                        PollWireCodec.plainSummary(chat.lastMessage, forceConfidential = chat.isConfidential)
                    chat.lastMessage.startsWith("[MEDIA:") ->
                        ChatFileHelper.formatMediaSnippet(chatListContext, chat.lastMessage, isFromMe = true)
                    else -> LithoqRichTextCodec.plainText(chat.lastMessage).ifBlank { "No messages yet" }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem()
                        .background(Color.White)
                        .combinedClickable(
                            onClick = { onChatClick(chat) },
                            onLongClick = { onOpenActions(chat) },
                            onDoubleClick = { onOpenActions(chat) }
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = metrics.screenPaddingH,
                                vertical = if (metrics.isNarrow) 11.dp else 13.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SovereignCircularAvatar(
                            identifier = chat.id,
                            initials = chat.initials.ifBlank { chat.name.take(2).uppercase() },
                            localPath = chat.avatarUrl,
                            size = 48.dp,
                            fontSize = 15.sp,
                            isHidden = hideAvatars || chat.isBlocked,
                            fontWeight = FontWeight.Medium
                        )

                        Spacer(modifier = Modifier.width(14.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    if (chat.isGroup) {
                                        Icon(
                                            imageVector = Icons.Default.Group,
                                            contentDescription = "Group",
                                            tint = if (isHighlightUnread) primaryTeal else textSecondary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                    Text(
                                        text = chat.name,
                                        fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Medium,
                                        fontSize = 15.5.sp,
                                        color = if (chat.isBlocked) textSecondary else textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (chat.disappearingSeconds > 0L) {
                                        Icon(
                                            imageVector = Icons.Default.Schedule,
                                            contentDescription = "Disappearing messages",
                                            tint = Color(0xFF94A3B8),
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                    Text(
                                        text = chat.time,
                                        color = if (isHighlightUnread) primaryTeal else Color(0xFF94A3B8),
                                        fontSize = 12.sp,
                                        fontWeight = if (isHighlightUnread) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(3.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = previewText,
                                    modifier = Modifier.weight(1f),
                                    color = if (isHighlightUnread) Color(0xFF1E293B) else textSecondary,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isHighlightUnread) FontWeight.Medium else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (chat.isConfidential) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = "Confidential chat",
                                            tint = Color(0xFF94A3B8),
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                    if (chat.isMuted) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                                            contentDescription = "Muted",
                                            tint = Color(0xFF94A3B8),
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                    if (chat.isGroup && chat.unreadMentionCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFE6F4F8))
                                                .border(0.8.dp, primaryTeal.copy(alpha = 0.45f), CircleShape)
                                                .padding(horizontal = 5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "@",
                                                color = primaryTeal,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.ExtraBold
                                            )
                                        }
                                    }
                                    if (isUnread) {
                                        Box(
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (chat.isMuted) Color(0xFFE2E8F0) else primaryTeal
                                                )
                                                .padding(horizontal = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                                                color = if (chat.isMuted) Color(0xFF475569) else Color.White,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        color = Color(0xFFF1F5F9),
                        thickness = 0.7.dp,
                        modifier = Modifier.padding(start = dividerStartPadding)
                    )
                }
            }
        }
    }
}

// =============================================================================
// Previews for Android Studio
// =============================================================================

@Preview(name = "Chat Screen - Conversations List", showSystemUi = true)
@Composable
fun ChatScreenWithConversationsPreview() {
    val sampleChats = listOf(
        ChatItem(
            id = "chat_alice",
            name = "Alice Rivera",
            username = "@alice",
            initials = "AR",
            lastMessage = "Are we still on for the call at 6?",
            time = "10:42 AM",
            unreadCount = 2,
            isPinned = true
        ),
        ChatItem(
            id = "chat_bob",
            name = "Bob Vance",
            username = "@bob",
            initials = "BV",
            lastMessage = "Sent the updated notes",
            time = "Yesterday",
            unreadCount = 0,
            isPinned = false
        ),
        ChatItem(
            id = "chat_charlie",
            name = "Charlie Brooks",
            username = "@charlie",
            initials = "CB",
            lastMessage = "Sounds good, see you Thursday",
            time = "Tue",
            unreadCount = 1,
            isMuted = true,
            isPinned = false
        )
    )
    ChatsTabContent(
        chats = sampleChats,
        onChatClick = {},
        onOpenActions = {},
        onPinMoreClick = {}
    )
}

@Preview(name = "Chat Screen - Empty State", showSystemUi = true)
@Composable
fun ChatScreenEmptyPreview() {
    ChatsTabContent(
        chats = emptyList(),
        onChatClick = {},
        onOpenActions = {},
        onPinMoreClick = {}
    )
}
