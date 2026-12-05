package app.platform.client.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.theme.LithoqMetrics

/**
 * Helper function for deterministic sovereign avatar gradients.
 */
fun getSovereignGradient(id: String): Brush {
    return when {
        id.contains("alice", ignoreCase = true) -> Brush.linearGradient(listOf(Color(0xFFFB7185), Color(0xFFE11D48))) // Rose / Coral
        id.contains("engineering", ignoreCase = true) || id.contains("eng", ignoreCase = true) -> Brush.linearGradient(listOf(Color(0xFF818CF8), Color(0xFF6366F1))) // Indigo / Violet
        id.contains("bob", ignoreCase = true) -> Brush.linearGradient(listOf(Color(0xFF34D399), Color(0xFF059669))) // Emerald
        id.contains("charlie", ignoreCase = true) -> Brush.linearGradient(listOf(Color(0xFFFBBF24), Color(0xFFEA580C))) // Amber
        else -> Brush.linearGradient(listOf(Color(0xFF38BDF8), Color(0xFF0284C7))) // Cyan / Blue
    }
}

/**
 * Main Chats Tab Content.
 * Features:
 * 1. Sticky Pinned Tray (Outer breathing orbit ring, teal number badge, auto-hide when 0 pinned chats).
 * 2. Filter Chips row positioned directly below pinned chats.
 * 3. Full-width, edge-to-edge chat rows with quiet typography (long-press opens Quick Actions).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatsTabContent(
    chats: List<ChatItem>,
    onChatClick: (ChatItem) -> Unit,
    onOpenActions: (ChatItem) -> Unit,
    onPinMoreClick: () -> Unit,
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

    val filteredRecentChats = remember(allRecentChats, currentFilter) {
        when (currentFilter) {
            "unread" -> allRecentChats.filter { it.unreadCount > 0 }
            "direct" -> allRecentChats.filter { !it.isGroup }
            "groups" -> allRecentChats.filter { it.isGroup }
            else -> allRecentChats
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        // ---------------------------------------------------------------------
        // STICKY PINNED CHATS TRAY (AUTOMATICALLY HIDDEN IF 0 PINNED CHATS)
        // ---------------------------------------------------------------------
        if (pinnedChats.isNotEmpty()) {
            stickyHeader {
                Surface(
                    color = Color.White,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, bottom = 10.dp)
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            contentPadding = PaddingValues(horizontal = 18.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(pinnedChats, key = { it.id }) { chat ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .combinedClickable(
                                            onClick = { onChatClick(chat) },
                                            onLongClick = { onOpenActions(chat) },
                                            onDoubleClick = { onOpenActions(chat) }
                                        )
                                        .padding(vertical = 2.dp)
                                ) {
                                    // Pinned Orb with Breathing Orbit Ring & Teal Unread Number Badge
                                    Box(modifier = Modifier.size(56.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(CircleShape)
                                                .background(getSovereignGradient(chat.id))
                                                .padding(2.5.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .clip(CircleShape)
                                                    .background(Color.White)
                                                    .padding(1.5.dp)
                                            ) {
                                                SovereignCircularAvatar(
                                                    identifier = chat.id,
                                                    initials = chat.initials.ifBlank { chat.name.take(2).uppercase() },
                                                    localPath = chat.avatarUrl,
                                                    size = 48.dp,
                                                    fontSize = 14.sp,
                                                    isHidden = hideAvatars || chat.isBlocked,
                                                    fontWeight = FontWeight.Normal,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                        }

                                        // Unread Count NUMBER Badge (Ocean Teal background, white border)
                                        if (chat.unreadCount > 0) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .offset(x = 2.dp, y = (-2).dp)
                                                    .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                                    .clip(CircleShape)
                                                    .background(primaryTeal)
                                                    .border(2.dp, Color.White, CircleShape)
                                                    .padding(horizontal = 3.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = chat.unreadCount.toString(),
                                                    color = Color.White,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    Text(
                                        text = chat.name.split(" ").firstOrNull() ?: chat.name,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Normal,
                                        color = textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // Add Pin Slot (if pinned chats < 5)
                            if (pinnedChats.size < 5) {
                                item {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable(onClick = onPinMoreClick)
                                            .padding(vertical = 2.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(CircleShape)
                                                .border(1.5.dp, Color(0xFFCBD5E1), CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Add,
                                                contentDescription = "Pin More",
                                                tint = textSecondary,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(6.dp))

                                        Text(
                                            text = "Pin",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Normal,
                                            color = textSecondary
                                        )
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        HorizontalDivider(color = borderLight.copy(alpha = 0.8f))
                    }
                }
            }
        }

        // ---------------------------------------------------------------------
        // QUICK FILTER PILL CHIPS (POSITIONED BELOW PINNED CHATS)
        // ---------------------------------------------------------------------
        item {
            Surface(
                color = Color.White,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        item {
                            FilterChip(
                                selected = currentFilter == "all",
                                onClick = { currentFilter = "all" },
                                label = { Text("All (${chats.size})", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = primaryTeal,
                                    selectedLabelColor = Color.White,
                                    containerColor = Color(0xFFF8FAFC),
                                    labelColor = textSecondary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = currentFilter == "all",
                                    borderColor = borderLight
                                )
                            )
                        }

                        val unreadCount = chats.count { it.unreadCount > 0 }
                        item {
                            FilterChip(
                                selected = currentFilter == "unread",
                                onClick = { currentFilter = "unread" },
                                label = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Unread", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        if (unreadCount > 0) {
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Surface(
                                                color = if (currentFilter == "unread") Color.White.copy(alpha = 0.25f) else primaryTeal,
                                                shape = CircleShape,
                                                modifier = Modifier.size(16.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text(
                                                        unreadCount.toString(),
                                                        color = Color.White,
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                            }
                                        }
                                    }
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = primaryTeal,
                                    selectedLabelColor = Color.White,
                                    containerColor = Color(0xFFF8FAFC),
                                    labelColor = textSecondary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = currentFilter == "unread",
                                    borderColor = borderLight
                                )
                            )
                        }

                        item {
                            FilterChip(
                                selected = currentFilter == "direct",
                                onClick = { currentFilter = "direct" },
                                label = { Text("Direct", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = primaryTeal,
                                    selectedLabelColor = Color.White,
                                    containerColor = Color(0xFFF8FAFC),
                                    labelColor = textSecondary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = currentFilter == "direct",
                                    borderColor = borderLight
                                )
                            )
                        }

                        item {
                            FilterChip(
                                selected = currentFilter == "groups",
                                onClick = { currentFilter = "groups" },
                                label = { Text("Groups", fontSize = 12.sp, fontWeight = FontWeight.Medium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = primaryTeal,
                                    selectedLabelColor = Color.White,
                                    containerColor = Color(0xFFF8FAFC),
                                    labelColor = textSecondary
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = currentFilter == "groups",
                                    borderColor = borderLight
                                )
                            )
                        }
                    }

                    HorizontalDivider(color = borderLight.copy(alpha = 0.8f))
                }
            }
        }

        // ---------------------------------------------------------------------
        // RECENT CONVERSATIONS (FULL WIDTH, ZERO SPACE, SMALL ARROW OPTIONS BUTTON)
        // ---------------------------------------------------------------------
        if (filteredRecentChats.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 50.dp, horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(primaryTeal.copy(alpha = 0.10f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = if (chats.isEmpty()) "No conversations yet" else "No matching conversations",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (chats.isEmpty())
                                "Start a private,  chat with your peers."
                            else
                                "Try searching for a different name or username.",
                            fontSize = 12.sp,
                            color = textSecondary,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            items(filteredRecentChats, key = { it.id }) { chat ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = { onChatClick(chat) },
                            onLongClick = { onOpenActions(chat) },
                            onDoubleClick = { onOpenActions(chat) }
                        ),
                    color = Color.White
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = metrics.screenPaddingH, vertical = if (metrics.isNarrow) 12.dp else 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Verified Circular Avatar (or Sovereign Gradient Initials fallback)
                            SovereignCircularAvatar(
                                identifier = chat.id,
                                initials = chat.initials.ifBlank { chat.name.take(2).uppercase() },
                                localPath = chat.avatarUrl,
                                size = 48.dp,
                                fontSize = 15.sp,
                                isHidden = hideAvatars || chat.isBlocked,
                                fontWeight = FontWeight.Normal
                            )

                            Spacer(modifier = Modifier.width(14.dp))

                            // Name & Last message: Name NOT bold, regular font weight
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = chat.name,
                                        modifier = Modifier.weight(1f),
                                        fontWeight = FontWeight.Normal,
                                        fontSize = 16.sp,
                                        color = textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    Text(
                                        text = chat.time,
                                        color = if (chat.unreadCount > 0) primaryTeal else textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }

                                Spacer(modifier = Modifier.height(4.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (chat.unreadCount > 0) {
                                            Text(
                                                text = "New",
                                                color = primaryTeal,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Normal
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.Lock,
                                                contentDescription = "Encrypted",
                                                tint = textSecondary.copy(alpha = 0.6f),
                                                modifier = Modifier.size(11.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }

                                        val rowContext = LocalContext.current
                                        val previewText = if (chat.lastMessage.startsWith("[MEDIA:")) {
                                            ChatFileHelper.formatMediaSnippet(rowContext, chat.lastMessage, isFromMe = true)
                                        } else {
                                            chat.lastMessage
                                        }
                                        Text(
                                            text = previewText,
                                            color = textSecondary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    // Unread Number Badge
                                    if (chat.unreadCount > 0) {
                                        Surface(
                                            color = primaryTeal,
                                            shape = CircleShape,
                                            modifier = Modifier.defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.padding(horizontal = 4.dp)
                                            ) {
                                                Text(
                                                    text = chat.unreadCount.toString(),
                                                    color = Color.White,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Hairline Divider between contiguous rows
                        HorizontalDivider(
                            color = Color(0xFFF1F5F9),
                            modifier = Modifier.padding(start = 76.dp)
                        )
                    }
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
            name = "Alice Smith",
            username = "@alice",
            initials = "AS",
            lastMessage = "End-to-end encrypted session verified. 🛡️",
            time = "10:42 AM",
            unreadCount = 2,
            isPinned = true
        ),
        ChatItem(
            id = "chat_bob",
            name = "Bob Vance",
            username = "@bob",
            initials = "BV",
            lastMessage = "Re-keyed ratchet with ML-KEM-1024",
            time = "Yesterday",
            unreadCount = 0,
            isPinned = false
        ),
        ChatItem(
            id = "chat_charlie",
            name = "Charlie Crypto",
            username = "@charlie",
            initials = "CC",
            lastMessage = "PQXDH post-quantum handshake complete.",
            time = "21/11/2026",
            unreadCount = 0,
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
