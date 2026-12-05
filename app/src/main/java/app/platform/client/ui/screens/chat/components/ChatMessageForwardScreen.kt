package app.platform.client.ui.screens.chat.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.chat.ChatItem
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.screens.chat.getSovereignGradient

/**
 * WhatsApp-Grade Message Forwarding Screen.
 *
 * Features:
 * 1. Default Top App Bar with back navigation, recipient counter, and 🔍 Search action icon.
 * 2. Search Bar is hidden by default and opens only upon tapping the 🔍 Search icon.
 * 3. Quoted context banner showing the message being forwarded.
 * 4. Multi-selection support with animated selected contact chips.
 * 5. Standalone bottom-right Floating Action Button (FAB) that appears when ≥ 1 contact is selected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatMessageForwardScreen(
    isOpen: Boolean,
    message: ChatMessage?,
    chats: List<ChatItem>,
    onDismiss: () -> Unit,
    onForwardConfirmed: (targetChatIds: List<String>, message: ChatMessage) -> Unit,
    primaryTeal: Color = Color(0xFF1E758C),
    bgCream: Color = Color(0xFFEFEAE2),
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    var cachedMessage by remember { mutableStateOf(message) }
    if (message != null) {
        cachedMessage = message
    }

    AnimatedVisibility(
        visible = isOpen && message != null,
        enter = app.platform.client.ui.theme.LithoqMotion.overlayPushEnter(),
        exit = app.platform.client.ui.theme.LithoqMotion.overlayPopExit()
    ) {
        @Suppress("NAME_SHADOWING")
        val message = cachedMessage ?: return@AnimatedVisibility

        var isSearchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val selectedChatIds = remember { mutableStateListOf<String>() }
    val focusRequester = remember { FocusRequester() }

    BackHandler {
        if (isSearchActive) {
            isSearchActive = false
            searchQuery = ""
        } else {
            onDismiss()
        }
    }

    LaunchedEffect(isSearchActive) {
        if (isSearchActive) {
            focusRequester.requestFocus()
        }
    }

    val filteredChats = remember(chats, searchQuery) {
        if (searchQuery.isBlank()) {
            chats
        } else {
            val q = searchQuery.trim().lowercase()
            chats.filter {
                it.name.lowercase().contains(q) ||
                it.username.lowercase().contains(q)
            }
        }
    }

    val selectedChats = remember(chats, selectedChatIds.toList()) {
        val idSet = selectedChatIds.toSet()
        chats.filter { idSet.contains(it.id) }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = bgCream
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                // 1. Top App Bar (Swaps between standard header and inline search)
                Surface(
                    color = cardWhite,
                    shadowElevation = 1.dp,
                    border = BorderStroke(0.5.dp, borderLight)
                ) {
                    Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                        AnimatedContent(
                            targetState = isSearchActive,
                            transitionSpec = {
                                fadeIn(tween(200, easing = app.platform.client.ui.theme.LithoqMotion.StandardEasing)) togetherWith
                                    fadeOut(tween(160, easing = app.platform.client.ui.theme.LithoqMotion.StandardEasing))
                            },
                            label = "ForwardTopBarTransition"
                        ) { searchActive ->
                            if (searchActive) {
                                // Search Input Bar
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = {
                                            isSearchActive = false
                                            searchQuery = ""
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "Back",
                                            tint = textPrimary
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 4.dp)
                                    ) {
                                        if (searchQuery.isEmpty()) {
                                            Text(
                                                text = "Search name or group...",
                                                color = Color(0xFF94A3B8),
                                                fontSize = 15.sp
                                            )
                                        }
                                        BasicTextField(
                                            value = searchQuery,
                                            onValueChange = { searchQuery = it },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .focusRequester(focusRequester),
                                            textStyle = TextStyle(
                                                color = textPrimary,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Normal
                                            ),
                                            cursorBrush = SolidColor(primaryTeal),
                                            singleLine = true
                                        )
                                    }

                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Clear",
                                                tint = Color(0xFF64748B),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            } else {
                                // Default Top App Bar
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = onDismiss) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                                contentDescription = "Back",
                                                tint = textPrimary
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Column {
                                            Text(
                                                text = "Forward to...",
                                                fontSize = 17.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textPrimary
                                            )
                                            Text(
                                                text = if (selectedChatIds.isEmpty()) "0 chats selected" else "${selectedChatIds.size} chat${if (selectedChatIds.size > 1) "s" else ""} selected",
                                                fontSize = 12.sp,
                                                color = textSecondary
                                            )
                                        }
                                    }

                                    IconButton(onClick = { isSearchActive = true }) {
                                        Icon(
                                            imageVector = Icons.Default.Search,
                                            contentDescription = "Search",
                                            tint = primaryTeal,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Forwarded message context banner
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = cardWhite
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color(0xFFF8FAFC),
                                    border = BorderStroke(0.6.dp, borderLight)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(IntrinsicSize.Min),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(3.5.dp)
                                                .fillMaxHeight()
                                                .background(primaryTeal)
                                        )
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "FORWARDING",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = primaryTeal,
                                                letterSpacing = 0.5.sp
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            val previewContext = androidx.compose.ui.platform.LocalContext.current
                                            val previewSnippet = ChatFileHelper.formatMediaSnippet(
                                                context = previewContext,
                                                rawText = message.text,
                                                isFromMe = message.isFromMe
                                            )
                                            Text(
                                                text = previewSnippet,
                                                fontSize = 12.sp,
                                                color = Color(0xFF334155),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Selected contact chips tray (auto-expands when ≥ 1 contact is selected)
                        AnimatedVisibility(
                            visible = selectedChats.isNotEmpty(),
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(selectedChats, key = { it.id }) { chat ->
                                    ForwardContactChip(
                                        chat = chat,
                                        onRemove = { selectedChatIds.remove(chat.id) },
                                        primaryTeal = primaryTeal
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Contacts and Chats List
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 96.dp)
                ) {
                    if (filteredChats.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 40.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (searchQuery.isNotBlank()) "No contacts found matching \"$searchQuery\"" else "No contacts available",
                                    fontSize = 13.5.sp,
                                    color = textSecondary
                                )
                            }
                        }
                    } else {
                        val recentChats = filteredChats.take(5)
                        val otherChats = filteredChats.drop(5)

                        item {
                            Text(
                                text = "RECENT CHATS",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = textSecondary,
                                letterSpacing = 0.6.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }

                        items(recentChats, key = { it.id }) { chat ->
                            val isSelected = selectedChatIds.contains(chat.id)
                            ForwardContactRow(
                                chat = chat,
                                isSelected = isSelected,
                                onToggleSelect = {
                                    if (isSelected) {
                                        selectedChatIds.remove(chat.id)
                                    } else {
                                        selectedChatIds.add(chat.id)
                                    }
                                },
                                primaryTeal = primaryTeal,
                                cardWhite = cardWhite,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary
                            )
                        }

                        if (otherChats.isNotEmpty()) {
                            item {
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "OTHER CONTACTS",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textSecondary,
                                    letterSpacing = 0.6.sp,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                )
                            }

                            items(otherChats, key = { it.id }) { chat ->
                                val isSelected = selectedChatIds.contains(chat.id)
                                ForwardContactRow(
                                    chat = chat,
                                    isSelected = isSelected,
                                    onToggleSelect = {
                                        if (isSelected) {
                                            selectedChatIds.remove(chat.id)
                                        } else {
                                            selectedChatIds.add(chat.id)
                                        }
                                    },
                                    primaryTeal = primaryTeal,
                                    cardWhite = cardWhite,
                                    textPrimary = textPrimary,
                                    textSecondary = textSecondary
                                )
                            }
                        }
                    }
                }
            }

            // 3. Standalone Floating Send FAB (Bottom Right Corner Only)
            AnimatedVisibility(
                visible = selectedChatIds.isNotEmpty(),
                enter = scaleIn(tween(220)) + fadeIn(tween(180)),
                exit = scaleOut(tween(180)) + fadeOut(tween(140)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .then(app.platform.client.ui.theme.lithoqNavBarsPadding())
                    .padding(end = 20.dp, bottom = 28.dp)
            ) {
                FloatingActionButton(
                    onClick = {
                        val targets = selectedChatIds.toList()
                        onForwardConfirmed(targets, message)
                        onDismiss()
                    },
                    shape = CircleShape,
                    containerColor = primaryTeal,
                    contentColor = Color.White,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp, pressedElevation = 10.dp),
                    modifier = Modifier.size(58.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Forward Message",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        }
    }
    }
}

/**
 * Individual row item for a contact or group in the forward recipient list.
 */
@Composable
private fun ForwardContactRow(
    chat: ChatItem,
    isSelected: Boolean,
    onToggleSelect: () -> Unit,
    primaryTeal: Color,
    cardWhite: Color,
    textPrimary: Color,
    textSecondary: Color
) {
    val gradient = remember(chat.id) { getSovereignGradient(chat.id) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleSelect)
            .background(if (isSelected) primaryTeal.copy(alpha = 0.08f) else Color.Transparent)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Avatar with checkmark badge overlay
        Box(modifier = Modifier.size(48.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(gradient),
                contentAlignment = Alignment.Center
            ) {
                if (chat.isGroup) {
                    Icon(
                        imageVector = Icons.Default.Groups,
                        contentDescription = "Group",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                } else {
                    Text(
                        text = chat.initials.ifBlank { chat.name.take(2).uppercase() },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            // Green checked badge when selected
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF00A884))
                        .align(Alignment.BottomEnd),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        // Contact info
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = chat.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (chat.isGroup) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = Color(0xFFE2E8F0)
                    ) {
                        Text(
                            text = "GROUP",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF475569),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = chat.username.ifBlank { if (chat.isGroup) "Group chat" else "@contact" },
                fontSize = 12.5.sp,
                color = textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Checkmark circular selector on the right
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (isSelected) primaryTeal else Color.Transparent)
                .then(
                    if (!isSelected) {
                        Modifier.background(Color.Transparent).border(1.5.dp, Color(0xFFCBD5E1), CircleShape)
                    } else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

/**
 * Chip item shown in horizontal scroll tray for selected contacts.
 */
@Composable
private fun ForwardContactChip(
    chat: ChatItem,
    onRemove: () -> Unit,
    primaryTeal: Color
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFFE0F2FE),
        border = BorderStroke(0.8.dp, Color(0xFFBAE6FD))
    ) {
        Row(
            modifier = Modifier.padding(start = 4.dp, end = 8.dp, top = 3.dp, bottom = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(primaryTeal),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = chat.initials.ifBlank { chat.name.take(1).uppercase() },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = chat.name.split(" ").firstOrNull() ?: chat.name,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF0369A1)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Remove",
                tint = Color(0xFF0369A1),
                modifier = Modifier
                    .size(14.dp)
                    .clickable(onClick = onRemove)
            )
        }
    }
}
