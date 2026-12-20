package app.platform.client.ui.screens.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion

/**
 * Dedicated Starred Messages Screen connected directly to SQLCipher database.
 * Displays all bookmarked messages for a conversation, with an in-screen search bar
 * (triggered by the top search icon), date badge grouping, unstar actions, and
 * tap-to-jump navigation back to the live chat conversation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StarMessageInfoScreen(
    isOpen: Boolean,
    starredMessages: List<ChatMessage>,
    onClose: () -> Unit,
    onUnstarMessage: (ChatMessage) -> Unit,
    onJumpToMessage: (ChatMessage) -> Unit,
    primaryTeal: Color = Color(0xFF1E758C),
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val metrics = LithoqMetrics
        var isSearchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val filteredMessages = remember(starredMessages, searchQuery) {
        if (searchQuery.isBlank()) {
            starredMessages
        } else {
            starredMessages.filter { msg ->
                val searchable = if (PollWireCodec.isPollMessage(msg.text)) {
                    PollWireCodec.copyableText(msg.text)
                } else {
                    LithoqRichTextCodec.plainText(msg.text)
                }
                searchable.contains(searchQuery, ignoreCase = true) ||
                    msg.senderName.contains(searchQuery, ignoreCase = true)
            }
        }
    }

    Surface(
        color = Color(0xFFF8FAFC),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            
            // Top App Bar with integrated in-starred Search Bar
            TopAppBar(
                title = {
                    if (isSearchActive) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp)
                                .background(Color(0xFFF1F5F9), RoundedCornerShape(20.dp))
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 14.sp,
                                    color = textPrimary
                                ),
                                cursorBrush = SolidColor(primaryTeal),
                                modifier = Modifier.weight(1f),
                                decorationBox = { innerTextField ->
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = "Search starred messages...",
                                            fontSize = 13.5.sp,
                                            color = textSecondary
                                        )
                                    }
                                    innerTextField()
                                }
                            )

                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear",
                                        tint = textSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "Starred Messages",
                            fontSize = 17.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (isSearchActive) {
                            isSearchActive = false
                            searchQuery = ""
                        } else {
                            onClose()
                        }
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = textPrimary
                        )
                    }
                },
                actions = {
                    if (!isSearchActive) {
                        IconButton(onClick = { isSearchActive = true }) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Search starred",
                                tint = textPrimary
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = cardWhite
                )
            )

            // Starred Messages List or Empty State
            if (filteredMessages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFFEF9C3)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = Color(0xFFEAB308),
                                modifier = Modifier.size(32.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        Text(
                            text = if (searchQuery.isNotEmpty()) "No matching starred messages" else "No starred messages",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = if (searchQuery.isNotEmpty()) "Try a different search term" else "Tap and hold any message in this conversation and select Star to save it here.",
                            fontSize = 13.sp,
                            color = textSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            lineHeight = 18.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(horizontal = metrics.screenPaddingH, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filteredMessages, key = { it.id }) { message ->
                        StarredMessageCard(
                            message = message,
                            searchQuery = searchQuery,
                            onUnstar = { onUnstarMessage(message) },
                            onClick = { onJumpToMessage(message) },
                            primaryTeal = primaryTeal,
                            cardWhite = cardWhite,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
                        )
                    }
                }
            }
        }
    }
    }
}

/**
 * Individual Starred Message Card matching WhatsApp card semantics.
 */
@Composable
fun StarredMessageCard(
    message: ChatMessage,
    searchQuery: String = "",
    onUnstar: () -> Unit,
    onClick: () -> Unit,
    primaryTeal: Color,
    cardWhite: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = cardWhite,
        border = BorderStroke(0.8.dp, borderLight),
        shadowElevation = 0.5.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            
            // Header: Sender name, avatar, and date badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(if (message.isFromMe) primaryTeal else Color(0xFF0D4E5E)),
                        contentAlignment = Alignment.Center
                    ) {
                        val initials = if (message.isFromMe) "ME" else message.senderName.take(2).uppercase()
                        Text(
                            text = initials,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Text(
                        text = if (message.isFromMe) "You" else message.senderName,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFFF1F5F9)
                ) {
                    Text(
                        text = ChatDateFormatter.formatDateSeparator(message.timestampMillis),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF54656F),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Body: Message content snippet
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFF8FAFC), RoundedCornerShape(8.dp))
                    .padding(8.dp)
            ) {
                if (searchQuery.isNotBlank()) {
                    val displayBody = if (PollWireCodec.isPollMessage(message.text)) {
                        PollWireCodec.plainSummary(message.text)
                    } else {
                        LithoqRichTextCodec.plainText(message.text)
                    }
                    Text(
                        text = buildSearchHighlightedText(
                            fullText = displayBody,
                            query = searchQuery,
                            textColor = textPrimary
                        ),
                        fontSize = 13.5.sp,
                        lineHeight = 18.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    val starContext = androidx.compose.ui.platform.LocalContext.current
                    Text(
                        text = ChatFileHelper.formatMediaSnippet(starContext, message.text, message.isFromMe),
                        fontSize = 13.5.sp,
                        color = textPrimary,
                        lineHeight = 18.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Footer: Timestamp & Quick Action Unstar / Jump
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = message.timestamp,
                    fontSize = 11.sp,
                    color = textSecondary
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = onUnstar,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = "Unstar",
                            tint = Color(0xFFEAB308),
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Unstar",
                            fontSize = 11.5.sp,
                            color = Color(0xFFEAB308),
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "Go to message",
                        tint = primaryTeal,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}

@Preview(name = "Starred Messages Preview", showSystemUi = true)
@Composable
fun StarMessageInfoPreview() {
    val sampleStarred = listOf(
        ChatMessage(
            id = "star_1",
            text = "Established secure session with NIST ML-KEM-1024.",
            senderName = "Alice Smith",
            isFromMe = false,
            timestamp = "10:30 AM",
            timestampMillis = System.currentTimeMillis() - 86400000L,
            isStarred = true
        ),
        ChatMessage(
            id = "star_2",
            text = "Titan M2 hardware key vault initialized and verified.",
            senderName = "Me",
            isFromMe = true,
            timestamp = "11:15 AM",
            timestampMillis = System.currentTimeMillis() - 3600000L,
            isStarred = true
        )
    )

    StarMessageInfoScreen(
        isOpen = true,
        starredMessages = sampleStarred,
        onClose = {},
        onUnstarMessage = {},
        onJumpToMessage = {}
    )
}
