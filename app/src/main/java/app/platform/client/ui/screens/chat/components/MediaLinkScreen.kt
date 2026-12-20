package app.platform.client.ui.screens.chat.components

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.network.api.MediaTransferProgress
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.core.session.SessionManager
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.repository.MessageRepository
import app.platform.client.repository.SearchableArchiveEntry
import app.platform.client.ui.screens.chat.ChatItem
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.screens.chat.DemoTestChatData
import app.platform.client.ui.screens.chat.getSovereignGradient
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MediaLinkTab(val label: String) {
    ALL("All"),
    MEDIA("Media"),
    LINKS("Links"),
    DOCS("Docs"),
    AUDIO("Audio"),
    CHATS("Chats")
}

private data class IndexedMediaItem(
    val message: ChatMessage,
    val conversationId: String,
    val chatName: String,
    val mimeType: String,
    val isVideo: Boolean,
    val fileName: String,
    val blobId: String,
    val wireFileName: String,
    val durationLabel: String,
    val blurredThumbB64: String,
    val timestampMs: Long,
    val monthLabel: String,
    val dateLabel: String
)

private data class IndexedDocItem(
    val message: ChatMessage,
    val conversationId: String,
    val chatName: String,
    val senderLabel: String,
    val title: String,
    val extTag: String,
    val extBg: Color,
    val extText: Color,
    val sizeLabel: String,
    val timestampMs: Long,
    val monthLabel: String,
    val dateLabel: String
)

private data class IndexedAudioItem(
    val message: ChatMessage,
    val conversationId: String,
    val chatName: String,
    val senderLabel: String,
    val title: String,
    val durationLabel: String,
    val timestampMs: Long,
    val monthLabel: String,
    val dateLabel: String
)

private data class IndexedLinkItem(
    val url: String,
    val rootDomain: String,
    val messageId: String,
    val conversationId: String,
    val chatName: String,
    val senderLabel: String,
    val snippet: String,
    val timestampMs: Long,
    val monthLabel: String,
    val dateLabel: String
)

private data class IndexedTextMatchItem(
    val message: ChatMessage,
    val conversationId: String,
    val chatName: String,
    val senderLabel: String,
    val dateLabel: String
)

private data class IndexedArchiveData(
    val media: List<IndexedMediaItem> = emptyList(),
    val docs: List<IndexedDocItem> = emptyList(),
    val audio: List<IndexedAudioItem> = emptyList(),
    val links: List<IndexedLinkItem> = emptyList(),
    val textMessages: List<IndexedTextMatchItem> = emptyList()
)

private data class PendingLinkWarningState(
    val url: String,
    val conversationId: String,
    val messageId: String,
    val chatName: String
)

/**
 * Dual-Mode Media, Links, Docs, Audio & Global Search Screen.
 *
 * - Scoped Mode (`conversationId != null`): Shows shared media, docs, links & audio for one chat or group.
 * - Global Mode (`conversationId == null`): Searches across all decrypted SQLCipher chats, messages,
 *   photos/videos, links, docs, and audio.
 *
 * Design adheres to pure `#FFFFFF` canvas, fixed synthetic sticky top header (Back arrow icon +
 * focus-reactive animated search pill + animated filter chips + full-width divider) with smoothly
 * transitioning tab feeds and shimmer loading skeletons passing cleanly underneath.
 */
@Composable
fun MediaLinkScreen(
    isOpen: Boolean,
    conversationId: String? = null,
    title: String = "",
    subtitle: String = "",
    availableChats: List<ChatItem> = emptyList(),
    liveScopedMessages: List<ChatMessage> = emptyList(),
    blockedIdentifiers: Set<String> = emptySet(),
    initialTab: MediaLinkTab? = null,
    downloadingTicketIds: Set<String> = emptySet(),
    mediaTransfers: Map<String, MediaTransferProgress> = emptyMap(),
    onClose: () -> Unit,
    onOpenConversation: (ChatItem) -> Unit = {},
    onJumpToMessage: (conversationId: String, messageId: String) -> Unit = { _, _ -> },
    onOpenMediaInLightbox: ((mediaList: List<ChatMessage>, index: Int) -> Unit)? = null,
    onOpenDocumentMessage: ((ChatMessage) -> Unit)? = null,
    onPlayAudioMessage: ((ChatMessage) -> Unit)? = null,
    onToggleStarMedia: ((ChatMessage) -> Unit)? = null,
    onForwardMedia: ((ChatMessage) -> Unit)? = null,
    isConfidentialChat: Boolean = false,
    viewerWatermarkLabel: String = ""
) {
    BackHandler(enabled = isOpen) {
        onClose()
    }

    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val messageRepository = remember { MessageRepository() }
        val isGlobalMode = conversationId.isNullOrBlank()

        val defaultTab = remember(isGlobalMode, initialTab) {
            initialTab ?: if (isGlobalMode) MediaLinkTab.ALL else MediaLinkTab.MEDIA
        }
        var activeTab by remember(isOpen, conversationId) { mutableStateOf(defaultTab) }
        var searchQuery by remember(isOpen, conversationId) { mutableStateOf("") }
        var isLoading by remember { mutableStateOf(false) }
        var archiveData by remember { mutableStateOf(IndexedArchiveData()) }
        var allChatsSnapshot by remember { mutableStateOf(availableChats) }
        var pendingLinkWarning by remember { mutableStateOf<PendingLinkWarningState?>(null) }

        // Built-in lightbox fallback when launched from Home Global Search, Group Info, or User Profile
        var embeddedLightboxList by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
        var embeddedLightboxConfidentialFlags by remember { mutableStateOf<List<Boolean>>(emptyList()) }
        var embeddedLightboxIndex by remember { mutableStateOf<Int?>(null) }

        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(isOpen, isGlobalMode) {
            if (isOpen && isGlobalMode) {
                try {
                    focusRequester.requestFocus()
                } catch (_: Throwable) {}
            }
        }

        LaunchedEffect(isOpen, conversationId, liveScopedMessages, availableChats, blockedIdentifiers) {
            if (!isOpen) return@LaunchedEffect
            isLoading = true
            val result = withContext(Dispatchers.IO) {
                val sm = SessionManager.getInstance(context)
                val isUiTest = sm.getAccountId() == "TEST-8842-DEM9" ||
                    (sm.getAccessToken()?.startsWith("test_") == true)

                val entries: List<SearchableArchiveEntry>
                val chatsForGlobal: List<ChatItem>

                if (isUiTest) {
                    val sourceChats = availableChats.ifEmpty { DemoTestChatData.demoChats }
                    chatsForGlobal = sourceChats.filterNot { it.isBlocked }
                    entries = if (!conversationId.isNullOrBlank()) {
                        val scopeChat = sourceChats.firstOrNull { it.id == conversationId }
                        val msgs = if (liveScopedMessages.isNotEmpty()) {
                            liveScopedMessages
                        } else {
                            DemoTestChatData.getInitialMessages(conversationId)
                        }
                        msgs.filterNot {
                            it.messageType == "SYSTEM" ||
                                isDemoMessageBlocked(it, blockedIdentifiers) ||
                                SovereignChunkCrypto.isViewOnceDescriptor(it.text) ||
                                SovereignChunkCrypto.isBurnedViewOnceText(it.text)
                        }.map { msg ->
                            SearchableArchiveEntry(
                                message = msg,
                                conversationId = conversationId,
                                chatName = scopeChat?.name ?: title.ifBlank { conversationId },
                                chatUsername = scopeChat?.username.orEmpty(),
                                isGroup = scopeChat?.isGroup ?: conversationId.startsWith("group_")
                            )
                        }.sortedByDescending { it.message.timestampMillis }
                    } else {
                        chatsForGlobal.flatMap { c ->
                            DemoTestChatData.getInitialMessages(c.id).filterNot {
                                it.messageType == "SYSTEM" ||
                                    isDemoMessageBlocked(it, blockedIdentifiers) ||
                                    SovereignChunkCrypto.isViewOnceDescriptor(it.text) ||
                                    SovereignChunkCrypto.isBurnedViewOnceText(it.text)
                            }.map { msg ->
                                SearchableArchiveEntry(
                                    message = msg,
                                    conversationId = c.id,
                                    chatName = c.name,
                                    chatUsername = c.username,
                                    isGroup = c.isGroup
                                )
                            }
                        }.sortedByDescending { it.message.timestampMillis }
                    }
                } else {
                    val loadedEntries = try {
                        messageRepository.loadSearchArchive(context, conversationId)
                    } catch (_: Throwable) {
                        emptyList()
                    }
                    val mergedEntries = if (!conversationId.isNullOrBlank() && liveScopedMessages.isNotEmpty()) {
                        val seenIds = loadedEntries.mapTo(HashSet()) { it.message.id }
                        val extraLive = liveScopedMessages.filterNot { msg ->
                            msg.id in seenIds ||
                                msg.messageType == "SYSTEM" ||
                                isDemoMessageBlocked(msg, blockedIdentifiers) ||
                                SovereignChunkCrypto.isViewOnceDescriptor(msg.text) ||
                                SovereignChunkCrypto.isBurnedViewOnceText(msg.text)
                        }.map { msg ->
                            SearchableArchiveEntry(
                                message = msg,
                                conversationId = conversationId,
                                chatName = title.ifBlank { conversationId },
                                chatUsername = "",
                                isGroup = conversationId.startsWith("group_")
                            )
                        }
                        (extraLive + loadedEntries).sortedByDescending { it.message.timestampMillis }
                    } else {
                        loadedEntries
                    }
                    chatsForGlobal = if (isGlobalMode) {
                        val baseChats = availableChats.ifEmpty {
                            try {
                                messageRepository.getConversations(context)
                            } catch (_: Throwable) {
                                emptyList()
                            }
                        }
                        baseChats.filterNot { it.isBlocked }
                    } else {
                        emptyList()
                    }
                    entries = mergedEntries
                }

                buildArchiveIndex(context, entries) to chatsForGlobal
            }

            archiveData = result.first
            allChatsSnapshot = result.second
            isLoading = false
        }

        val queryLower = searchQuery.trim().lowercase(Locale.US)

        val filteredChats = remember(allChatsSnapshot, queryLower, isGlobalMode) {
            if (!isGlobalMode) emptyList()
            else if (queryLower.isBlank()) allChatsSnapshot
            else allChatsSnapshot.filter {
                val cleanLast = if (PollWireCodec.isPollMessage(it.lastMessage)) {
                    PollWireCodec.plainSummary(it.lastMessage, forceConfidential = it.isConfidential)
                } else {
                    LithoqRichTextCodec.plainText(it.lastMessage)
                }
                it.name.lowercase(Locale.US).contains(queryLower) ||
                    it.username.lowercase(Locale.US).contains(queryLower) ||
                    cleanLast.lowercase(Locale.US).contains(queryLower)
            }
        }

        val filteredMedia = remember(archiveData.media, queryLower) {
            if (queryLower.isBlank()) archiveData.media
            else archiveData.media.filter {
                it.fileName.lowercase(Locale.US).contains(queryLower) ||
                    it.chatName.lowercase(Locale.US).contains(queryLower) ||
                    it.monthLabel.lowercase(Locale.US).contains(queryLower)
            }
        }

        val filteredDocs = remember(archiveData.docs, queryLower) {
            if (queryLower.isBlank()) archiveData.docs
            else archiveData.docs.filter {
                it.title.lowercase(Locale.US).contains(queryLower) ||
                    it.extTag.lowercase(Locale.US).contains(queryLower) ||
                    it.senderLabel.lowercase(Locale.US).contains(queryLower) ||
                    it.chatName.lowercase(Locale.US).contains(queryLower)
            }
        }

        val filteredLinks = remember(archiveData.links, queryLower) {
            if (queryLower.isBlank()) archiveData.links
            else archiveData.links.filter {
                it.url.lowercase(Locale.US).contains(queryLower) ||
                    it.rootDomain.lowercase(Locale.US).contains(queryLower) ||
                    it.snippet.lowercase(Locale.US).contains(queryLower) ||
                    it.senderLabel.lowercase(Locale.US).contains(queryLower) ||
                    it.chatName.lowercase(Locale.US).contains(queryLower)
            }
        }

        val filteredAudio = remember(archiveData.audio, queryLower) {
            if (queryLower.isBlank()) archiveData.audio
            else archiveData.audio.filter {
                it.title.lowercase(Locale.US).contains(queryLower) ||
                    it.senderLabel.lowercase(Locale.US).contains(queryLower) ||
                    it.chatName.lowercase(Locale.US).contains(queryLower)
            }
        }

        val filteredMessages = remember(archiveData.textMessages, queryLower, isGlobalMode) {
            if (!isGlobalMode) emptyList()
            else if (queryLower.isBlank()) archiveData.textMessages.take(8)
            else archiveData.textMessages.filter {
                val bodyText = if (PollWireCodec.isPollMessage(it.message.text)) {
                    PollWireCodec.copyableText(it.message.text)
                } else {
                    LithoqRichTextCodec.plainText(it.message.text)
                }
                bodyText.lowercase(Locale.US).contains(queryLower) ||
                    it.chatName.lowercase(Locale.US).contains(queryLower) ||
                    it.senderLabel.lowercase(Locale.US).contains(queryLower)
            }
        }

        val tabDefs = remember(
            isGlobalMode,
            filteredMedia.size,
            filteredDocs.size,
            filteredLinks.size,
            filteredAudio.size,
            filteredChats.size,
            filteredMessages.size
        ) {
            if (isGlobalMode) {
                val totalCount = filteredMedia.size + filteredDocs.size + filteredLinks.size +
                    filteredAudio.size + filteredChats.size + filteredMessages.size
                listOf(
                    MediaLinkTab.ALL to totalCount,
                    MediaLinkTab.MEDIA to filteredMedia.size,
                    MediaLinkTab.LINKS to filteredLinks.size,
                    MediaLinkTab.DOCS to filteredDocs.size,
                    MediaLinkTab.AUDIO to filteredAudio.size,
                    MediaLinkTab.CHATS to (filteredChats.size + filteredMessages.size)
                )
            } else {
                listOf(
                    MediaLinkTab.MEDIA to filteredMedia.size,
                    MediaLinkTab.DOCS to filteredDocs.size,
                    MediaLinkTab.LINKS to filteredLinks.size,
                    MediaLinkTab.AUDIO to filteredAudio.size
                )
            }
        }

        val primaryTeal = Color(0xFF1E758C)
        val tealSoft = Color(0xFFE6F4F8)
        val surfaceMuted = Color(0xFFF4F7F9)
        val dividerSubtle = Color(0xFFF1F5F9)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val textMuted = Color(0xFF94A3B8)

        val resolvedHeaderTitle = if (isGlobalMode) "Search" else title.ifBlank { "Media, links, and docs" }
        val resolvedHeaderSubtitle = if (isGlobalMode) {
            "Chats, media, links, and documents"
        } else if (title.isNotBlank()) {
            subtitle.ifBlank { "Media, links, and docs" }
        } else {
            ""
        }
        val searchPlaceholder = if (isGlobalMode) {
            "Search chats, media, links..."
        } else {
            "Search shared items"
        }

        val tabListStates = remember(isOpen, conversationId) {
            MediaLinkTab.entries.associateWith { LazyListState() }
        }
        val activeListState = tabListStates.getValue(activeTab)
        val isFeedScrolled by remember(activeTab, activeListState) {
            derivedStateOf {
                activeListState.firstVisibleItemIndex > 0 || activeListState.firstVisibleItemScrollOffset > 6
            }
        }
        val headerElevation by animateDpAsState(
            targetValue = if (isFeedScrolled) 2.dp else 0.dp,
            animationSpec = tween(durationMillis = 220, easing = LithoqMotion.StandardEasing),
            label = "SearchHeaderElevation"
        )
        var isSearchFocused by remember { mutableStateOf(false) }

        val searchPillBg by animateColorAsState(
            targetValue = if (isSearchFocused) Color(0xFFEDF2F7) else surfaceMuted,
            animationSpec = tween(durationMillis = 200, easing = LithoqMotion.StandardEasing),
            label = "SearchPillBackground"
        )
        val searchIconTint by animateColorAsState(
            targetValue = if (isSearchFocused || searchQuery.isNotEmpty()) primaryTeal else textMuted,
            animationSpec = tween(durationMillis = 200),
            label = "SearchIconTint"
        )
        val searchIconScale by animateFloatAsState(
            targetValue = if (isSearchFocused) 1.08f else 1.0f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium
            ),
            label = "SearchIconScale"
        )

        val handleMediaOpen: (List<IndexedMediaItem>, Int) -> Unit = { list, index ->
            val msgList = list.map { it.message }
            val callback = onOpenMediaInLightbox
            if (callback != null) {
                callback(msgList, index)
            } else {
                embeddedLightboxList = msgList
                embeddedLightboxConfidentialFlags = list.map { item ->
                    item.message.isConfidential ||
                        availableChats.any { it.id == item.conversationId && it.isConfidential }
                }
                embeddedLightboxIndex = index
            }
        }

        Surface(
            color = Color.White,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White)
            ) {
                // Clean Flat Top Header + Borderless Search & Filter Bar
                Surface(
                    color = Color.White,
                    shadowElevation = headerElevation,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onClose) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = textPrimary
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = resolvedHeaderTitle,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (resolvedHeaderSubtitle.isNotBlank()) {
                                    Text(
                                        text = resolvedHeaderSubtitle,
                                        fontSize = 12.sp,
                                        color = textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Borderless Search Pill
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(CircleShape)
                                    .background(searchPillBg)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = searchIconTint,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .graphicsLayer {
                                            scaleX = searchIconScale
                                            scaleY = searchIconScale
                                        }
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = searchPlaceholder,
                                            fontSize = 14.sp,
                                            color = textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            fontSize = 14.sp,
                                            color = textPrimary
                                        ),
                                        cursorBrush = SolidColor(primaryTeal),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onFocusChanged { isSearchFocused = it.isFocused }
                                            .focusRequester(focusRequester)
                                    )
                                }
                                AnimatedVisibility(
                                    visible = searchQuery.isNotEmpty(),
                                    enter = fadeIn(tween(150)) + scaleIn(
                                        initialScale = 0.72f,
                                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                    ),
                                    exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.72f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .padding(start = 8.dp)
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFE2E8F0))
                                            .clickable { searchQuery = "" },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Clear search",
                                            tint = textPrimary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Filter Pills Row
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(tabDefs, key = { it.first.name }) { (tab, count) ->
                                val selected = activeTab == tab
                                val chipBg by animateColorAsState(
                                    targetValue = if (selected) primaryTeal else surfaceMuted,
                                    animationSpec = tween(200, easing = LithoqMotion.StandardEasing),
                                    label = "ChipBg_${tab.name}"
                                )
                                val chipText by animateColorAsState(
                                    targetValue = if (selected) Color.White else textSecondary,
                                    animationSpec = tween(180),
                                    label = "ChipText_${tab.name}"
                                )
                                val chipCountColor by animateColorAsState(
                                    targetValue = if (selected) Color.White.copy(alpha = 0.85f) else textMuted,
                                    animationSpec = tween(180),
                                    label = "ChipCount_${tab.name}"
                                )

                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(chipBg)
                                        .clickable {
                                            if (activeTab == tab) {
                                                scope.launch {
                                                    tabListStates.getValue(tab).animateScrollToItem(0)
                                                }
                                            } else {
                                                activeTab = tab
                                            }
                                        }
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = tab.label,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = chipText
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    AnimatedContent(
                                        targetState = count,
                                        transitionSpec = {
                                            (slideInVertically { -it / 2 } + fadeIn(tween(150))) togetherWith
                                                (slideOutVertically { it / 2 } + fadeOut(tween(110)))
                                        },
                                        label = "ChipCountAnim_${tab.name}"
                                    ) { animatedCount ->
                                        Text(
                                            text = animatedCount.toString(),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = chipCountColor
                                        )
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = dividerSubtle)
                    }
                }

                // =====================================================================
                // ANIMATED SCROLLABLE BODY & SYNTHETIC SHIMMER LOADER
                // =====================================================================
                val metrics = LithoqMetrics
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    if (isLoading && archiveData.media.isEmpty() && archiveData.docs.isEmpty() &&
                        archiveData.links.isEmpty() && archiveData.audio.isEmpty() && allChatsSnapshot.isEmpty()
                    ) {
                        SearchArchiveShimmerFeed(
                            modifier = Modifier
                                .responsiveMaxWidth(metrics.maxChatWidth)
                                .fillMaxSize()
                        )
                    } else {
                        AnimatedContent(
                            targetState = activeTab,
                            transitionSpec = {
                                LithoqMotion.tabTransition(
                                    isForward = targetState.ordinal >= initialState.ordinal
                                )
                            },
                            label = "SearchArchiveTabTransition",
                            modifier = Modifier.fillMaxSize()
                        ) { renderedTab ->
                            val isTabEmpty = when (renderedTab) {
                                MediaLinkTab.ALL -> filteredChats.isEmpty() && filteredMessages.isEmpty() &&
                                    filteredMedia.isEmpty() && filteredLinks.isEmpty() &&
                                    filteredDocs.isEmpty() && filteredAudio.isEmpty()
                                MediaLinkTab.MEDIA -> filteredMedia.isEmpty()
                                MediaLinkTab.LINKS -> filteredLinks.isEmpty()
                                MediaLinkTab.DOCS -> filteredDocs.isEmpty()
                                MediaLinkTab.AUDIO -> filteredAudio.isEmpty()
                                MediaLinkTab.CHATS -> filteredChats.isEmpty() && filteredMessages.isEmpty()
                            }

                            if (isTabEmpty) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 32.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val (emptyTitle, emptySubtitle) = when {
                                        searchQuery.isNotBlank() ->
                                            "No results" to "Nothing matching \"${searchQuery.trim()}\"."
                                        isGlobalMode ->
                                            "Search your chats" to "Find messages, photos, links, documents, and audio."
                                        renderedTab == MediaLinkTab.MEDIA ->
                                            "No photos or videos yet" to "Media shared in this chat will appear here."
                                        renderedTab == MediaLinkTab.LINKS ->
                                            "No links yet" to "Links shared in this chat will appear here."
                                        renderedTab == MediaLinkTab.DOCS ->
                                            "No documents yet" to "Files and PDFs shared in this chat will appear here."
                                        renderedTab == MediaLinkTab.AUDIO ->
                                            "No audio yet" to "Voice notes and audio files shared here will appear here."
                                        else ->
                                            "Nothing shared yet" to "Shared media, links, and files will appear here."
                                    }
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(CircleShape)
                                                .background(tealSoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ManageSearch,
                                                contentDescription = null,
                                                tint = primaryTeal,
                                                modifier = Modifier.size(26.dp)
                                            )
                                        }
                                        Text(
                                            text = emptyTitle,
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary,
                                            textAlign = TextAlign.Center
                                        )
                                        Text(
                                            text = emptySubtitle,
                                            fontSize = 13.sp,
                                            color = textSecondary,
                                            textAlign = TextAlign.Center,
                                            lineHeight = 18.sp
                                        )
                                    }
                                }
                            } else {
                                val tabListState = tabListStates.getValue(renderedTab)
                                LazyColumn(
                                    state = tabListState,
                                    contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
                                    modifier = Modifier
                                        .responsiveMaxWidth(metrics.maxChatWidth)
                                        .fillMaxSize()
                                ) {
                                    when (renderedTab) {
                                    MediaLinkTab.ALL -> {
                                        if (filteredChats.isNotEmpty()) {
                                            item(key = "all_chats_header") {
                                                ArchiveSectionHeader(
                                                    title = "CONVERSATIONS",
                                                    actionLabel = if (filteredChats.size > 4) "See all (${filteredChats.size})" else null,
                                                    onActionClick = { activeTab = MediaLinkTab.CHATS },
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = filteredChats.take(4),
                                                key = { "chat_${it.id}" }
                                            ) { chatItem ->
                                                ConversationSearchRow(
                                                    chat = chatItem,
                                                    query = searchQuery.trim(),
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    textMuted = textMuted,
                                                    onClick = { onOpenConversation(chatItem) }
                                                )
                                            }
                                        }

                                        if (filteredMessages.isNotEmpty()) {
                                            item(key = "all_msgs_header") {
                                                ArchiveSectionHeader(
                                                    title = "MATCHED MESSAGES",
                                                    actionLabel = if (filteredMessages.size > 4) "See all (${filteredMessages.size})" else null,
                                                    onActionClick = { activeTab = MediaLinkTab.CHATS },
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = filteredMessages.take(4),
                                                key = { "msg_${it.conversationId}_${it.message.id}" }
                                            ) { match ->
                                                MatchedMessageSearchRow(
                                                    item = match,
                                                    query = searchQuery.trim(),
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onClick = {
                                                        onJumpToMessage(match.conversationId, match.message.id)
                                                    }
                                                )
                                            }
                                        }

                                        if (filteredMedia.isNotEmpty()) {
                                            item(key = "all_media_header") {
                                                ArchiveSectionHeader(
                                                    title = "PHOTOS & VIDEOS",
                                                    actionLabel = "See all (${filteredMedia.size})",
                                                    onActionClick = { activeTab = MediaLinkTab.MEDIA },
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            val previewMedia = filteredMedia.take(3)
                                            item(key = "all_media_grid") {
                                                MediaGridRow(
                                                    rowItems = previewMedia,
                                                    allList = filteredMedia,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    surfaceMuted = surfaceMuted,
                                                    textPrimary = textPrimary,
                                                    onTileClick = handleMediaOpen
                                                )
                                            }
                                        }

                                        if (filteredLinks.isNotEmpty()) {
                                            item(key = "all_links_header") {
                                                ArchiveSectionHeader(
                                                    title = "LINKS",
                                                    actionLabel = if (filteredLinks.size > 3) "See all (${filteredLinks.size})" else null,
                                                    onActionClick = { activeTab = MediaLinkTab.LINKS },
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = filteredLinks.take(3),
                                                key = { "link_${it.conversationId}_${it.messageId}_${it.url}" }
                                            ) { link ->
                                                LinkArchiveRow(
                                                    item = link,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    primaryTeal = primaryTeal,
                                                    tealSoft = tealSoft,
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onRowClick = {
                                                        pendingLinkWarning = PendingLinkWarningState(
                                                            url = link.url,
                                                            conversationId = link.conversationId,
                                                            messageId = link.messageId,
                                                            chatName = link.chatName
                                                        )
                                                    },
                                                    onJumpClick = {
                                                        onJumpToMessage(link.conversationId, link.messageId)
                                                    }
                                                )
                                            }
                                        }

                                        if (filteredDocs.isNotEmpty()) {
                                            item(key = "all_docs_header") {
                                                ArchiveSectionHeader(
                                                    title = "DOCUMENTS",
                                                    actionLabel = if (filteredDocs.size > 3) "See all (${filteredDocs.size})" else null,
                                                    onActionClick = { activeTab = MediaLinkTab.DOCS },
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = filteredDocs.take(3),
                                                key = { "doc_${it.conversationId}_${it.message.id}" }
                                            ) { doc ->
                                                DocumentArchiveRow(
                                                    item = doc,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    primaryTeal = primaryTeal,
                                                    tealSoft = tealSoft,
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onRowClick = {
                                                        if (onOpenDocumentMessage != null) {
                                                            onOpenDocumentMessage(doc.message)
                                                        } else {
                                                            onJumpToMessage(doc.conversationId, doc.message.id)
                                                        }
                                                    },
                                                    onJumpClick = {
                                                        onJumpToMessage(doc.conversationId, doc.message.id)
                                                    }
                                                )
                                            }
                                        }

                                        if (filteredAudio.isNotEmpty()) {
                                            item(key = "all_audio_header") {
                                                ArchiveSectionHeader(
                                                    title = "AUDIO & VOICE",
                                                    actionLabel = if (filteredAudio.size > 3) "See all (${filteredAudio.size})" else null,
                                                    onActionClick = { activeTab = MediaLinkTab.AUDIO },
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = filteredAudio.take(3),
                                                key = { "audio_${it.conversationId}_${it.message.id}" }
                                            ) { audio ->
                                                AudioArchiveRow(
                                                    item = audio,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    primaryTeal = primaryTeal,
                                                    tealSoft = tealSoft,
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onRowClick = {
                                                        if (onPlayAudioMessage != null) {
                                                            onPlayAudioMessage(audio.message)
                                                        } else {
                                                            onJumpToMessage(audio.conversationId, audio.message.id)
                                                        }
                                                    },
                                                    onJumpClick = {
                                                        onJumpToMessage(audio.conversationId, audio.message.id)
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    MediaLinkTab.MEDIA -> {
                                        val byMonth = filteredMedia.groupBy { it.monthLabel }
                                        byMonth.forEach { (month, itemsInMonth) ->
                                            item(key = "media_month_$month") {
                                                ArchiveSectionHeader(
                                                    title = month.uppercase(Locale.US),
                                                    countLabel = itemsInMonth.size.toString(),
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            val chunked = itemsInMonth.chunked(3)
                                            items(
                                                items = chunked,
                                                key = { row -> "media_row_${month}_${row.first().message.id}" }
                                            ) { rowItems ->
                                                MediaGridRow(
                                                    rowItems = rowItems,
                                                    allList = filteredMedia,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    surfaceMuted = surfaceMuted,
                                                    textPrimary = textPrimary,
                                                    onTileClick = handleMediaOpen
                                                )
                                            }
                                        }
                                    }

                                    MediaLinkTab.LINKS -> {
                                        val byMonth = filteredLinks.groupBy { it.monthLabel }
                                        byMonth.forEach { (month, itemsInMonth) ->
                                            item(key = "links_month_$month") {
                                                ArchiveSectionHeader(
                                                    title = month.uppercase(Locale.US),
                                                    countLabel = itemsInMonth.size.toString(),
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = itemsInMonth,
                                                key = { "link_m_${it.conversationId}_${it.messageId}_${it.url}" }
                                            ) { link ->
                                                LinkArchiveRow(
                                                    item = link,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    primaryTeal = primaryTeal,
                                                    tealSoft = tealSoft,
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onRowClick = {
                                                        pendingLinkWarning = PendingLinkWarningState(
                                                            url = link.url,
                                                            conversationId = link.conversationId,
                                                            messageId = link.messageId,
                                                            chatName = link.chatName
                                                        )
                                                    },
                                                    onJumpClick = {
                                                        onJumpToMessage(link.conversationId, link.messageId)
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    MediaLinkTab.DOCS -> {
                                        val byMonth = filteredDocs.groupBy { it.monthLabel }
                                        byMonth.forEach { (month, itemsInMonth) ->
                                            item(key = "docs_month_$month") {
                                                ArchiveSectionHeader(
                                                    title = month.uppercase(Locale.US),
                                                    countLabel = itemsInMonth.size.toString(),
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = itemsInMonth,
                                                key = { "doc_m_${it.conversationId}_${it.message.id}" }
                                            ) { doc ->
                                                DocumentArchiveRow(
                                                    item = doc,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    primaryTeal = primaryTeal,
                                                    tealSoft = tealSoft,
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onRowClick = {
                                                        if (onOpenDocumentMessage != null) {
                                                            onOpenDocumentMessage(doc.message)
                                                        } else {
                                                            onJumpToMessage(doc.conversationId, doc.message.id)
                                                        }
                                                    },
                                                    onJumpClick = {
                                                        onJumpToMessage(doc.conversationId, doc.message.id)
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    MediaLinkTab.AUDIO -> {
                                        val byMonth = filteredAudio.groupBy { it.monthLabel }
                                        byMonth.forEach { (month, itemsInMonth) ->
                                            item(key = "audio_month_$month") {
                                                ArchiveSectionHeader(
                                                    title = month.uppercase(Locale.US),
                                                    countLabel = itemsInMonth.size.toString(),
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = itemsInMonth,
                                                key = { "audio_m_${it.conversationId}_${it.message.id}" }
                                            ) { audio ->
                                                AudioArchiveRow(
                                                    item = audio,
                                                    isGlobalMode = isGlobalMode,
                                                    query = searchQuery.trim(),
                                                    primaryTeal = primaryTeal,
                                                    tealSoft = tealSoft,
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onRowClick = {
                                                        if (onPlayAudioMessage != null) {
                                                            onPlayAudioMessage(audio.message)
                                                        } else {
                                                            onJumpToMessage(audio.conversationId, audio.message.id)
                                                        }
                                                    },
                                                    onJumpClick = {
                                                        onJumpToMessage(audio.conversationId, audio.message.id)
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    MediaLinkTab.CHATS -> {
                                        if (filteredChats.isNotEmpty()) {
                                            item(key = "chats_tab_convs") {
                                                ArchiveSectionHeader(
                                                    title = "CONVERSATIONS",
                                                    countLabel = filteredChats.size.toString(),
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = filteredChats,
                                                key = { "chats_tab_c_${it.id}" }
                                            ) { chatItem ->
                                                ConversationSearchRow(
                                                    chat = chatItem,
                                                    query = searchQuery.trim(),
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    textMuted = textMuted,
                                                    onClick = { onOpenConversation(chatItem) }
                                                )
                                            }
                                        }
                                        if (filteredMessages.isNotEmpty()) {
                                            item(key = "chats_tab_msgs") {
                                                ArchiveSectionHeader(
                                                    title = "MATCHED MESSAGES",
                                                    countLabel = filteredMessages.size.toString(),
                                                    primaryTeal = primaryTeal,
                                                    textSecondary = textSecondary
                                                )
                                            }
                                            items(
                                                items = filteredMessages,
                                                key = { "chats_tab_m_${it.conversationId}_${it.message.id}" }
                                            ) { match ->
                                                MatchedMessageSearchRow(
                                                    item = match,
                                                    query = searchQuery.trim(),
                                                    textPrimary = textPrimary,
                                                    textSecondary = textSecondary,
                                                    onClick = {
                                                        onJumpToMessage(match.conversationId, match.message.id)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Shared Icon-Free External Link Confirmation Sheet
            val linkState = pendingLinkWarning
            ExternalLinkWarningSheet(
                pendingUrl = linkState?.url,
                chatName = linkState?.chatName,
                onDismiss = { pendingLinkWarning = null },
                onJumpToMessage = if (linkState != null) {
                    {
                        val target = linkState
                        pendingLinkWarning = null
                        onJumpToMessage(target.conversationId, target.messageId)
                    }
                } else null
            )

            // Embedded Lightbox fallback when opened without external lightbox handler (Home Global Search / Group Info / Profile)
            embeddedLightboxIndex?.let { startIdx ->
                val currentEmbeddedIdx = startIdx.coerceIn(0, (embeddedLightboxList.size - 1).coerceAtLeast(0))
                val currentEmbeddedMsg = embeddedLightboxList.getOrNull(currentEmbeddedIdx)
                val isEmbeddedChatConfidential = isConfidentialChat ||
                    (currentEmbeddedMsg?.isConfidential == true) ||
                    (embeddedLightboxConfidentialFlags.getOrNull(currentEmbeddedIdx) == true)
                MediaLightBoxViewer(
                    isOpen = embeddedLightboxList.isNotEmpty(),
                    mediaList = embeddedLightboxList,
                    initialIndex = currentEmbeddedIdx,
                    downloadingTicketIds = downloadingTicketIds,
                    mediaTransfers = mediaTransfers,
                    isConfidentialChat = isEmbeddedChatConfidential,
                    viewerWatermarkLabel = viewerWatermarkLabel,
                    onClose = { embeddedLightboxIndex = null },
                    onToggleStar = { msg ->
                        if (onToggleStarMedia != null) {
                            onToggleStarMedia(msg)
                        } else {
                            val nextStarred = !msg.isStarred
                            embeddedLightboxList = embeddedLightboxList.map {
                                if (it.id == msg.id) it.copy(isStarred = nextStarred) else it
                            }
                            scope.launch {
                                try {
                                    messageRepository.toggleStarMessage(context, msg.id, nextStarred)
                                } catch (_: Throwable) {}
                            }
                        }
                    },
                    onForward = { msg -> onForwardMedia?.invoke(msg) },
                    onSaveToDownloads = { msg -> onOpenDocumentMessage?.invoke(msg) },
                    onOpenExternalDocument = { msg -> onOpenDocumentMessage?.invoke(msg) }
                )
            }
        }
    }
}

@Composable
private fun ArchiveSectionHeader(
    title: String,
    countLabel: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    primaryTeal: Color,
    textSecondary: Color
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            color = textSecondary
        )
        if (actionLabel != null && onActionClick != null) {
            Text(
                text = actionLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = primaryTeal,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onActionClick() }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        } else if (countLabel != null) {
            Text(
                text = countLabel,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textSecondary
            )
        }
    }
}

@Composable
private fun MediaGridRow(
    rowItems: List<IndexedMediaItem>,
    allList: List<IndexedMediaItem>,
    isGlobalMode: Boolean,
    query: String,
    surfaceMuted: Color,
    textPrimary: Color,
    onTileClick: (List<IndexedMediaItem>, Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 1.5.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for (colIdx in 0 until 3) {
            val item = rowItems.getOrNull(colIdx)
            if (item == null) {
                Spacer(modifier = Modifier.weight(1f))
            } else {
                val targetIndex = remember(item, allList) {
                    allList.indexOfFirst { it.message.id == item.message.id }.coerceAtLeast(0)
                }
                ArchiveMediaGridTile(
                    item = item,
                    showChatTag = isGlobalMode,
                    query = query,
                    surfaceMuted = surfaceMuted,
                    textPrimary = textPrimary,
                    onClick = { onTileClick(allList, targetIndex) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ArchiveMediaGridTile(
    item: IndexedMediaItem,
    showChatTag: Boolean,
    query: String,
    surfaceMuted: Color,
    textPrimary: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val blurredThumb = remember(item.blurredThumbB64) {
        MediaPreviewLoader.decodeBlurredThumb(item.blurredThumbB64)
    }
    var previewBitmap by remember(item.blobId, item.wireFileName) {
        mutableStateOf<Bitmap?>(null)
    }
    LaunchedEffect(item.blobId, item.wireFileName) {
        val localFile = withContext(Dispatchers.IO) {
            ChatFileHelper.resolveExistingMediaCacheFile(context, item.blobId, item.wireFileName)
        }
        if (localFile != null && localFile.exists()) {
            previewBitmap = MediaPreviewLoader.loadPreviewBitmap(
                context = context,
                blobId = item.blobId,
                localFile = localFile,
                mimeType = item.mimeType,
                maxDimensionPx = 360
            )
        }
    }

    val tileBgBrush = remember(item.message.id) {
        getSovereignGradient(item.message.id)
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .background(surfaceMuted)
            .background(tileBgBrush)
            .clickable { onClick() }
    ) {
        val activeBitmap = previewBitmap ?: blurredThumb
        if (activeBitmap != null) {
            Image(
                bitmap = activeBitmap.asImageBitmap(),
                contentDescription = item.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        val showFilenameOverlay = activeBitmap == null || query.isNotBlank()
        if (showFilenameOverlay) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f))
                        )
                    )
            )
            Text(
                text = buildSearchHighlightedText(
                    fullText = item.fileName,
                    query = query,
                    textColor = Color.White
                ),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 7.dp, vertical = 6.dp)
            )
        }

        if (showChatTag && item.chatName.isNotBlank()) {
            val shortChat = item.chatName.substringBefore(' ').take(12)
            Surface(
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.92f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
            ) {
                Text(
                    text = shortChat,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        if (item.isVideo) {
            Surface(
                shape = CircleShape,
                color = Color(0xFF0F172A).copy(alpha = 0.72f),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        text = item.durationLabel.ifBlank { "Video" },
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkArchiveRow(
    item: IndexedLinkItem,
    isGlobalMode: Boolean,
    query: String,
    primaryTeal: Color,
    tealSoft: Color,
    textPrimary: Color,
    textSecondary: Color,
    onRowClick: () -> Unit,
    onJumpClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onRowClick() }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(tealSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Language,
                contentDescription = null,
                tint = primaryTeal,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = buildSearchHighlightedText(
                    fullText = item.rootDomain,
                    query = query,
                    textColor = textPrimary
                ),
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = buildSearchHighlightedText(
                    fullText = item.url,
                    query = query,
                    textColor = primaryTeal
                ),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = primaryTeal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            val metaLine = buildString {
                if (item.snippet.isNotBlank()) {
                    append(item.snippet)
                    append(" • ")
                }
                append(item.senderLabel)
                append(" • ")
                append(item.dateLabel)
                if (isGlobalMode && item.chatName.isNotBlank()) {
                    append(" • ")
                    append(item.chatName)
                }
            }
            Text(
                text = buildSearchHighlightedText(
                    fullText = metaLine,
                    query = query,
                    textColor = textSecondary
                ),
                fontSize = 11.5.sp,
                color = textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        JumpToChatIconButton(
            tealSoft = tealSoft,
            primaryTeal = primaryTeal,
            onClick = onJumpClick
        )
    }
}

@Composable
private fun DocumentArchiveRow(
    item: IndexedDocItem,
    isGlobalMode: Boolean,
    query: String,
    primaryTeal: Color,
    tealSoft: Color,
    textPrimary: Color,
    textSecondary: Color,
    onRowClick: () -> Unit,
    onJumpClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onRowClick() }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(item.extBg),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = item.extTag,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = item.extText,
                maxLines = 1
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = buildSearchHighlightedText(
                    fullText = item.title,
                    query = query,
                    textColor = textPrimary
                ),
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            val meta = buildString {
                if (item.sizeLabel.isNotBlank()) {
                    append(item.sizeLabel)
                    append(" • ")
                }
                append(item.senderLabel)
                append(" • ")
                append(item.dateLabel)
                if (isGlobalMode && item.chatName.isNotBlank()) {
                    append(" • ")
                    append(item.chatName)
                }
            }
            Text(
                text = meta,
                fontSize = 11.5.sp,
                color = textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        JumpToChatIconButton(
            tealSoft = tealSoft,
            primaryTeal = primaryTeal,
            onClick = onJumpClick
        )
    }
}

@Composable
private fun AudioArchiveRow(
    item: IndexedAudioItem,
    isGlobalMode: Boolean,
    query: String,
    primaryTeal: Color,
    tealSoft: Color,
    textPrimary: Color,
    textSecondary: Color,
    onRowClick: () -> Unit,
    onJumpClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onRowClick() }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(tealSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = null,
                tint = primaryTeal,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            val titleText = if (item.durationLabel.isNotBlank()) {
                "${item.title} • ${item.durationLabel}"
            } else {
                item.title
            }
            Text(
                text = buildSearchHighlightedText(
                    fullText = titleText,
                    query = query,
                    textColor = textPrimary
                ),
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            val meta = buildString {
                append(item.senderLabel)
                append(" • ")
                append(item.dateLabel)
                if (isGlobalMode && item.chatName.isNotBlank()) {
                    append(" • ")
                    append(item.chatName)
                }
            }
            Text(
                text = meta,
                fontSize = 11.5.sp,
                color = textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        JumpToChatIconButton(
            tealSoft = tealSoft,
            primaryTeal = primaryTeal,
            onClick = onJumpClick
        )
    }
}

@Composable
private fun ConversationSearchRow(
    chat: ChatItem,
    query: String,
    textPrimary: Color,
    textSecondary: Color,
    textMuted: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(getSovereignGradient(chat.id)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = chat.initials.ifBlank { chat.name.take(2).uppercase(Locale.US) },
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = buildSearchHighlightedText(
                    fullText = chat.name,
                    query = query,
                    textColor = textPrimary
                ),
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (chat.lastMessage.isNotBlank()) {
                val displayLast = if (PollWireCodec.isPollMessage(chat.lastMessage)) {
                    PollWireCodec.plainSummary(chat.lastMessage, forceConfidential = chat.isConfidential)
                } else {
                    LithoqRichTextCodec.plainText(chat.lastMessage)
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = buildSearchHighlightedText(
                        fullText = displayLast,
                        query = query,
                        textColor = textSecondary
                    ),
                    fontSize = 12.sp,
                    color = textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (chat.time.isNotBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = chat.time,
                fontSize = 11.sp,
                color = textMuted
            )
        }
    }
}

@Composable
private fun MatchedMessageSearchRow(
    item: IndexedTextMatchItem,
    query: String,
    textPrimary: Color,
    textSecondary: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.chatName,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            val displaySnippet = if (PollWireCodec.isPollMessage(item.message.text)) {
                PollWireCodec.plainSummary(item.message.text)
            } else {
                LithoqRichTextCodec.plainText(item.message.text)
            }
            Text(
                text = buildSearchHighlightedText(
                    fullText = "${item.senderLabel}: $displaySnippet • ${item.dateLabel}",
                    query = query,
                    textColor = textSecondary
                ),
                fontSize = 12.sp,
                color = textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun JumpToChatIconButton(
    tealSoft: Color,
    primaryTeal: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(tealSoft)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.Chat,
            contentDescription = "View in chat",
            tint = primaryTeal,
            modifier = Modifier.size(16.dp)
        )
    }
}

private fun isDemoMessageBlocked(msg: ChatMessage, blockedIdentifiers: Set<String>): Boolean {
    if (msg.isFromMe || blockedIdentifiers.isEmpty()) return false
    val idNorm = msg.senderAccountId.trim().lowercase(Locale.US)
    val userNorm = msg.senderUsername.trim().removePrefix("@").lowercase(Locale.US)
    val nameNorm = msg.senderName.trim().removePrefix("@").lowercase(Locale.US)
    return (idNorm.isNotBlank() && idNorm in blockedIdentifiers) ||
        (userNorm.isNotBlank() && userNorm in blockedIdentifiers) ||
        (nameNorm.isNotBlank() && nameNorm in blockedIdentifiers)
}

private fun buildArchiveIndex(
    context: android.content.Context,
    entries: List<SearchableArchiveEntry>
): IndexedArchiveData {
    val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
    val dateFmt = SimpleDateFormat("MMM d", Locale.getDefault())

    val mediaList = mutableListOf<IndexedMediaItem>()
    val docList = mutableListOf<IndexedDocItem>()
    val audioList = mutableListOf<IndexedAudioItem>()
    val linkList = mutableListOf<IndexedLinkItem>()
    val textMatchList = mutableListOf<IndexedTextMatchItem>()

    for (entry in entries) {
        val msg = entry.message
        val ts = if (msg.timestampMillis > 0L) msg.timestampMillis else System.currentTimeMillis()
        val dateObj = Date(ts)
        val monthLabel = monthFmt.format(dateObj)
        val dateLabel = msg.timestamp.takeIf { it.isNotBlank() } ?: dateFmt.format(dateObj)
        val senderLabel = if (msg.isFromMe) {
            "You"
        } else {
            msg.senderUsername.takeIf { it.isNotBlank() }
                ?: msg.senderDisplayName?.takeIf { it.isNotBlank() }
                ?: msg.senderName.ifBlank { "Member" }
        }

        if (msg.text.startsWith("[MEDIA:", ignoreCase = true)) {
            val display = ChatFileHelper.resolveDisplayNames(context, msg.text, msg.isFromMe)
            val parsed = SovereignChunkCrypto.decodeDescriptor(msg.text)
            val parts = msg.text.removePrefix("[MEDIA:").removeSuffix("]").split(":")
            val mimeType = display.mimeType
            val wireFileName = parsed?.fileName?.takeIf { it.isNotBlank() }
                ?: parts.getOrNull(5)?.takeIf { it.isNotBlank() }
                ?: display.primaryName
            val durationMs = parsed?.envelope?.dur ?: 0L
            val durationLabel = if (durationMs > 0L) {
                SovereignFileSanitizer.formatMediaDuration(durationMs)
            } else {
                ""
            }
            val sizeBytes = parsed?.envelope?.sz ?: 0L
            val sizeLabel = if (sizeBytes > 0L) {
                SovereignFileSanitizer.formatCompactFileSize(sizeBytes)
            } else {
                ""
            }

            when {
                mimeType.startsWith("image/", ignoreCase = true) ||
                    mimeType.startsWith("video/", ignoreCase = true) -> {
                    mediaList.add(
                        IndexedMediaItem(
                            message = msg,
                            conversationId = entry.conversationId,
                            chatName = entry.chatName,
                            mimeType = mimeType,
                            isVideo = mimeType.startsWith("video/", ignoreCase = true),
                            fileName = display.primaryName,
                            blobId = display.blobId,
                            wireFileName = wireFileName,
                            durationLabel = durationLabel,
                            blurredThumbB64 = parsed?.envelope?.tb.orEmpty(),
                            timestampMs = ts,
                            monthLabel = monthLabel,
                            dateLabel = dateLabel
                        )
                    )
                }
                mimeType.startsWith("audio/", ignoreCase = true) -> {
                    val isVoiceNote = wireFileName.contains("voice", ignoreCase = true) ||
                        display.primaryName.contains("voice", ignoreCase = true)
                    val title = if (isVoiceNote) "Voice note" else display.primaryName
                    audioList.add(
                        IndexedAudioItem(
                            message = msg,
                            conversationId = entry.conversationId,
                            chatName = entry.chatName,
                            senderLabel = senderLabel,
                            title = title,
                            durationLabel = durationLabel,
                            timestampMs = ts,
                            monthLabel = monthLabel,
                            dateLabel = dateLabel
                        )
                    )
                }
                else -> {
                    val ext = display.primaryName.substringAfterLast('.', "")
                        .uppercase(Locale.US)
                        .take(4)
                        .ifBlank { mimeToShortTag(mimeType) }
                    val (badgeBg, badgeText) = resolveDocTagColors(ext)
                    docList.add(
                        IndexedDocItem(
                            message = msg,
                            conversationId = entry.conversationId,
                            chatName = entry.chatName,
                            senderLabel = senderLabel,
                            title = display.primaryName,
                            extTag = ext,
                            extBg = badgeBg,
                            extText = badgeText,
                            sizeLabel = sizeLabel,
                            timestampMs = ts,
                            monthLabel = monthLabel,
                            dateLabel = dateLabel
                        )
                    )
                }
            }
        } else {
            val isPoll = PollWireCodec.isPollMessage(msg.text)
            val plainBody = if (isPoll) {
                PollWireCodec.plainSummary(msg.text)
            } else {
                LithoqRichTextCodec.plainText(msg.text)
            }
            val urls = if (isPoll) emptyList() else SovereignLinkInspector.extractUrlsFromText(plainBody)
            for (u in urls) {
                val inspected = SovereignLinkInspector.inspectUrl(u.url)
                linkList.add(
                    IndexedLinkItem(
                        url = u.url,
                        rootDomain = inspected.rootDomain,
                        messageId = msg.id,
                        conversationId = entry.conversationId,
                        chatName = entry.chatName,
                        senderLabel = senderLabel,
                        snippet = plainBody.replace('\n', ' ').trim(),
                        timestampMs = ts,
                        monthLabel = monthLabel,
                        dateLabel = dateLabel
                    )
                )
            }
            if (plainBody.isNotBlank()) {
                textMatchList.add(
                    IndexedTextMatchItem(
                        message = msg,
                        conversationId = entry.conversationId,
                        chatName = entry.chatName,
                        senderLabel = senderLabel,
                        dateLabel = dateLabel
                    )
                )
            }
        }
    }

    return IndexedArchiveData(
        media = mediaList,
        docs = docList,
        audio = audioList,
        links = linkList,
        textMessages = textMatchList
    )
}

private fun mimeToShortTag(mimeType: String): String {
    val lower = mimeType.lowercase(Locale.US)
    return when {
        lower.contains("pdf") -> "PDF"
        lower.contains("sql") -> "SQL"
        lower.contains("word") || lower.contains("document") -> "DOC"
        lower.contains("sheet") || lower.contains("excel") || lower.contains("csv") -> "XLS"
        lower.contains("zip") || lower.contains("archive") -> "ZIP"
        else -> "FILE"
    }
}

private fun resolveDocTagColors(ext: String): Pair<Color, Color> {
    return when (ext) {
        "PDF" -> Color(0xFFFEF2F2) to Color(0xFFDC2626)
        "DOC", "DOCX" -> Color(0xFFEFF6FF) to Color(0xFF2563EB)
        "SQL", "CSV", "JSON", "XLS" -> Color(0xFFE6F4F8) to Color(0xFF1E758C)
        else -> Color(0xFFF4F7F9) to Color(0xFF475569)
    }
}

@Composable
private fun SearchArchiveShimmerFeed(
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "SearchArchiveShimmer")
    val shimmerOffset by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "SearchArchiveShimmerX"
    )
    val shimmerBrush = Brush.linearGradient(
        colors = listOf(
            Color(0xFFF1F5F9),
            Color(0xFFE6F4F8),
            Color(0xFFF1F5F9)
        ),
        start = Offset(shimmerOffset - 220f, 0f),
        end = Offset(shimmerOffset, 120f)
    )

    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Box(
            modifier = Modifier
                .width(120.dp)
                .height(11.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(shimmerBrush)
        )
        repeat(5) { idx ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(if (idx % 2 == 0) CircleShape else RoundedCornerShape(12.dp))
                        .background(shimmerBrush)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (idx % 2 == 0) 0.56f else 0.72f)
                            .height(13.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(shimmerBrush)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (idx % 2 == 0) 0.84f else 0.62f)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(shimmerBrush)
                    )
                }
            }
        }
    }
}
