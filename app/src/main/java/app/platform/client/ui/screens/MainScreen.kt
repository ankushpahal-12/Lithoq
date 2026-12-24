package app.platform.client.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.core.content.ContextCompat
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.ui.navigation.LithoqBottomBar
import app.platform.client.ui.navigation.LithoqTab
import app.platform.client.ui.screens.chat.ChatItem
import app.platform.client.ui.screens.chat.ChatConversationScreen
import app.platform.client.ui.screens.chat.ChatsTabContent
import app.platform.client.ui.screens.chat.components.CallsTabContent
import app.platform.client.ui.screens.chat.components.ContactsTabContent
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.profile.UserProfileOverlay
import app.platform.client.ui.screens.chat.components.group.GroupRole
import app.platform.client.ui.screens.chat.components.MainModals
import app.platform.client.ui.screens.chat.components.MediaLinkScreen
import app.platform.client.ui.screens.chat.components.MessageMuteNotificationsScreen
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.chat.remainders.SavedRemindersScreen
import app.platform.client.ui.screens.chat.scheduled.SavedScheduledMessagesScreen
import app.platform.client.ui.screens.components.MainViewModel
import app.platform.client.ui.screens.chat.components.group.ContactListScreen
import app.platform.client.ui.screens.chat.components.group.GroupDetailsScreen
import app.platform.client.ui.screens.components.LinkedDevicesScreen
import app.platform.client.ui.screens.profile.ProfileScreen
import app.platform.client.ui.screens.settings.SettingsScreen
import app.platform.client.core.call.service.CallCoordinator
import app.platform.client.ui.screens.call.MinimizedCallBanner
import app.platform.client.ui.screens.call.rememberEncryptedCallLauncher
import app.platform.client.core.crypto.vault.BackupStorageTarget
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner
import kotlinx.coroutines.launch
import java.util.UUID

private enum class MainViewport(val depth: Int) {
    HOME(0),
    SETTINGS(1),
    LINKED_DEVICES(2),
    CHAT(2)
}

/**
 * MainScreen: Clean, high-level coordinator shell.
 * Connects Top Canopy, Bottom Island Navigation Bar, FAB, and tab screens with MainViewModel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    isOffline: Boolean = false,
    pendingOpenConversationId: String? = null,
    onConsumePendingConversationId: () -> Unit = {},
    pendingFocusMessageId: String? = null,
    onConsumePendingFocusMessageId: () -> Unit = {},
    onLogoutClick: () -> Unit = {},
    viewModel: MainViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val metrics = LithoqMetrics
    val callCoordinator = remember { CallCoordinator.getInstance(context) }
    val callState by callCoordinator.sessionState.collectAsState()
    val callScope = rememberCoroutineScope()
    val startEncryptedCall = rememberEncryptedCallLauncher(context, callScope)
    var showNewCallPickerSheet by remember { mutableStateOf(false) }

    var previouslyOffline by remember { mutableStateOf(isOffline) }
    LaunchedEffect(Unit) {
        viewModel.loadConversations(context)
    }
    LaunchedEffect(isOffline) {
        if (previouslyOffline && !isOffline) {
            viewModel.syncWhenNetworkRestored(context)
        }
        previouslyOffline = isOffline
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.discoverContacts(context)
        } else {
            viewModel.handleContactsPermissionDenied()
        }
    }

    val restoreDriveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onChatDriveConsentActivityResult(context, result.resultCode, result.data)
    }

    val restoreLocalLqb3Launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.onChatLocalRestoreUriSelected(context, uri)
    }

    LaunchedEffect(uiState.pendingChatDriveConsentIntent) {
        val pending = uiState.pendingChatDriveConsentIntent ?: return@LaunchedEffect
        viewModel.consumePendingChatDriveConsent()
        restoreDriveConsentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
    }

    LaunchedEffect(uiState.pendingChatLocalRestorePicker) {
        if (!uiState.pendingChatLocalRestorePicker) return@LaunchedEffect
        viewModel.consumePendingChatLocalRestorePicker()
        restoreLocalLqb3Launcher.launch(arrayOf("*/*"))
    }

    val triggerContactsDiscovery: () -> Unit = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            viewModel.discoverContacts(context)
        } else {
            contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    LaunchedEffect(pendingOpenConversationId, pendingFocusMessageId) {
        val targetId = pendingOpenConversationId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val targetMsgId = pendingFocusMessageId?.takeIf { it.isNotBlank() }
        if (targetMsgId != null) {
            viewModel.openChatAtMessage(context, targetId, targetMsgId)
            onConsumePendingFocusMessageId()
        } else {
            viewModel.openChatById(context, targetId)
        }
        onConsumePendingConversationId()
    }

    // Palette: Clean White Surface + Ocean Teal (#1E758C)
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)

    // Group Creation Flow States & Full-Screen Subviews
    var isContactListOpen by remember { mutableStateOf(false) }
    var isGroupDetailsOpen by remember { mutableStateOf(false) }
    var selectedGroupMembers by remember { mutableStateOf<List<GroupMemberItem>>(emptyList()) }
    var isSettingsOpen by remember { mutableStateOf(false) }
    var isLinkedDevicesOpen by remember { mutableStateOf(false) }
    var isGlobalRemindersOpen by remember { mutableStateOf(false) }
    var isGlobalScheduledOpen by remember { mutableStateOf(false) }
    var blockedContactIdentifiers by remember { mutableStateOf<Set<String>>(emptySet()) }

    LaunchedEffect(isContactListOpen, uiState.chats) {
        if (isContactListOpen) {
            try {
                val repoIds = app.platform.client.repository.MessageRepository()
                    .getBlockedIdentifiersSet(context)
                val chatBlockedIds = uiState.chats
                    .filter { !it.isGroup && it.isBlocked }
                    .flatMap { chat ->
                        listOfNotNull(
                            chat.id.trim().lowercase().takeIf { it.isNotBlank() },
                            chat.username.trim().removePrefix("@").lowercase().takeIf { it.isNotBlank() }
                        )
                    }
                blockedContactIdentifiers = repoIds + chatBlockedIds
            } catch (_: Throwable) {}
        }
    }

    val availableContacts = remember(uiState.chats, uiState.contacts) {
        val fromChats = uiState.chats
            .filter { !it.isGroup && !it.id.startsWith("peer_", ignoreCase = true) }
            .map { chat ->
                GroupMemberItem(
                    id = chat.id,
                    name = chat.name,
                    username = if (chat.username.isNotBlank()) chat.username else "@${chat.name.lowercase().replace(" ", "")}",
                    role = GroupRole.MEMBER,
                    initials = chat.initials.ifBlank { chat.name.take(2).uppercase() }
                )
            }
        val fromDiscovered = uiState.contacts.mapNotNull { contact ->
            val resolvedAccountId = contact.accountId.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cleanHandle = contact.sovereignId.substringBefore(" • ").trim().let { h ->
                when {
                    h.startsWith("@") -> h
                    h.isNotBlank() -> "@$h"
                    else -> "@${resolvedAccountId.lowercase()}"
                }
            }
            val alreadyInChats = fromChats.any {
                it.id.equals(resolvedAccountId, ignoreCase = true) ||
                    it.username.equals(cleanHandle, ignoreCase = true)
            }
            if (alreadyInChats) {
                null
            } else {
                GroupMemberItem(
                    id = resolvedAccountId,
                    name = contact.name,
                    username = cleanHandle,
                    role = GroupRole.MEMBER,
                    initials = contact.name.take(2).uppercase()
                )
            }
        }
        fromChats + fromDiscovered
    }

    // Remember last non-null chat so slide-out back animations stay populated while exiting
    var lastRenderedChat by remember { mutableStateOf<ChatItem?>(null) }
    LaunchedEffect(uiState.activeChat) {
        if (uiState.activeChat != null) {
            lastRenderedChat = uiState.activeChat
        }
    }

    val currentViewport = when {
        uiState.activeChat != null -> MainViewport.CHAT
        isLinkedDevicesOpen -> MainViewport.LINKED_DEVICES
        isSettingsOpen -> MainViewport.SETTINGS
        else -> MainViewport.HOME
    }

    Column(modifier = Modifier.fillMaxSize()) {
        MinimizedCallBanner(
            state = callState,
            onReturnToCall = { callCoordinator.restoreFromMinimized() },
            onEndCall = {
                callScope.launch { callCoordinator.endCall("Hang up") }
            },
            modifier = if (currentViewport != MainViewport.HOME || uiState.selectedTab == LithoqTab.PROFILE) {
                Modifier.statusBarsPadding()
            } else {
                Modifier
            }
        )

        AnimatedContent(
            targetState = currentViewport,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                LithoqMotion.sharedAxisX(isForward = targetState.depth >= initialState.depth)
            },
            label = "MainScreenNavigation"
        ) { viewport ->
        when (viewport) {
            MainViewport.CHAT -> {
                val chatToShow = uiState.activeChat ?: lastRenderedChat
                if (chatToShow != null) {
                    ChatConversationScreen(
                        chat = chatToShow,
                        onBackClick = { viewModel.closeChat(context) },
                        onPeerBlockStateChanged = { peerId, nowBlocked ->
                            viewModel.syncPeerBlockState(peerId, nowBlocked, context)
                        },
                        onConfidentialChanged = { peerId, enabled ->
                            viewModel.updateChatConfidentialState(peerId, enabled)
                        },
                        onOpenPeerChatFromProfile = { peerId, name, username ->
                            viewModel.openOrStartPeerChat(context, peerId, name, username)
                        },
                        onGroupLeft = { groupId ->
                            viewModel.onGroupLeft(context, groupId)
                        },
                        initialFocusedMessageId = uiState.pendingFocusedMessageId,
                        onConsumeInitialFocusedMessage = { viewModel.consumePendingFocusedMessage() }
                    )
                }
            }
            MainViewport.LINKED_DEVICES -> {
                LinkedDevicesScreen(
                    onBackClick = { isLinkedDevicesOpen = false }
                )
            }
            MainViewport.SETTINGS -> {
                SettingsScreen(
                    onBackClick = { isSettingsOpen = false },
                    onOpenLinkedDevices = { isLinkedDevicesOpen = true },
                    onLogoutComplete = {
                        isSettingsOpen = false
                        onLogoutClick()
                    },
                    onUserBlockChanged = { peerId, nowBlocked ->
                        viewModel.syncPeerBlockState(peerId, nowBlocked, context)
                    },
                    onOpenBlockedUserChat = { peerId, name, username ->
                        isSettingsOpen = false
                        viewModel.openOrStartPeerChat(context, peerId, name, username)
                    },
                    onOpenSavedReminders = {
                        isGlobalRemindersOpen = true
                    },
                    onOpenSavedScheduledMessages = {
                        isGlobalScheduledOpen = true
                    }
                )
            }
            MainViewport.HOME -> {
                Box(modifier = Modifier.fillMaxSize()) {
                    Scaffold(
            topBar = {
                if (uiState.selectedTab != LithoqTab.PROFILE) {
                    TopAppBar(
                        title = {
                            Text(
                                text = "Lithoq",
                                fontWeight = FontWeight.Bold,
                                fontSize = 22.sp,
                                letterSpacing = (-0.4).sp,
                                color = textPrimary
                            )
                        },
                        actions = {
                            IconButton(
                                onClick = { viewModel.openSearch() },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Search",
                                    tint = textPrimary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            IconButton(
                                onClick = { isSettingsOpen = true },
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .size(44.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Settings",
                                    tint = textSecondary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
                    )
                }
            },
            bottomBar = {
                LithoqBottomBar(
                    selectedTab = uiState.selectedTab,
                    totalUnread = uiState.chats.sumOf { it.unreadCount },
                    onTabSelect = { viewModel.selectTab(it) }
                )
            },
            floatingActionButton = {
                if (uiState.selectedTab != LithoqTab.PROFILE) {
                    if (uiState.selectedTab == LithoqTab.CHATS) {
                        FloatingActionButton(
                            onClick = { viewModel.openNewChat() },
                            containerColor = primaryTeal,
                            contentColor = Color.White,
                            shape = CircleShape,
                            modifier = Modifier
                                .padding(bottom = 8.dp)
                                .size(56.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = "New chat"
                            )
                        }
                    } else {
                        FloatingActionButton(
                            onClick = {
                                when (uiState.selectedTab) {
                                    LithoqTab.CALLS -> showNewCallPickerSheet = true
                                    LithoqTab.CONTACTS -> if (!uiState.isDiscoveringContacts) triggerContactsDiscovery()
                                    else -> {}
                                }
                            },
                            containerColor = primaryTeal,
                            contentColor = Color.White,
                            shape = CircleShape,
                            modifier = Modifier.padding(bottom = 8.dp)
                        ) {
                            when (uiState.selectedTab) {
                                LithoqTab.CALLS -> Icon(Icons.Default.Call, contentDescription = "New Call")
                                LithoqTab.CONTACTS -> Icon(Icons.Default.PersonSearch, contentDescription = "Find Contacts")
                                else -> {}
                            }
                        }
                    }
                }
            },
            containerColor = Color.White
        ) { innerPadding ->
            val contentModifier = if (uiState.selectedTab == LithoqTab.PROFILE) {
                Modifier
                    .fillMaxSize()
                    .padding(bottom = innerPadding.calculateBottomPadding())
                    .background(Color.White)
            } else {
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .background(Color.White)
            }
            Column(
                modifier = contentModifier
            ) {
                androidx.compose.animation.AnimatedVisibility(visible = isOffline) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .let { if (uiState.selectedTab == LithoqTab.PROFILE) it.statusBarsPadding() else it }
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFFFFBEB),
                        border = BorderStroke(0.8.dp, Color(0xFFFDE68A))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudOff,
                                contentDescription = null,
                                tint = Color(0xFFB45309),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Offline mode — Encrypted local chats ready. Sends & token refresh retry automatically when connected.",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF92400E),
                                lineHeight = 15.sp
                            )
                        }
                    }
                }

                uiState.reactivatedBannerMessage?.let { bannerMsg ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .let { if (uiState.selectedTab == LithoqTab.PROFILE) it.statusBarsPadding() else it }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        color = Color(0xFFECFDF5),
                        border = BorderStroke(1.dp, Color(0xFFA7F3D0))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = Color(0xFF059669),
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = bannerMsg,
                                modifier = Modifier.weight(1f),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF065F46),
                                lineHeight = 16.sp
                            )
                            IconButton(
                                onClick = { viewModel.dismissReactivatedBanner() },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = Color(0xFF059669),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                uiState.pendingChatRestoreStatus?.let { restoreStatus ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .let { if (uiState.selectedTab == LithoqTab.PROFILE) it.statusBarsPadding() else it }
                            .clickable { viewModel.setChatDecryptDialogVisible(true) }
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFFEFF6FF),
                        border = BorderStroke(1.dp, Color(0xFF93C5FD))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Encrypted Chat Backup Found (${restoreStatus.conversationCount} chats, ${restoreStatus.messageCount} msgs)",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF0F172A)
                                )
                                Text(
                                    text = "Tap to enter your 6-digit Backup PIN to download and decrypt chats onto this phone.",
                                    fontSize = 11.5.sp,
                                    color = Color(0xFF475569)
                                )
                            }
                            IconButton(
                                onClick = { viewModel.dismissPendingChatRestoreBanner() },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss",
                                    tint = primaryTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = uiState.selectedTab,
                        transitionSpec = {
                            LithoqMotion.tabTransition(
                                isForward = targetState.ordinal >= initialState.ordinal
                            )
                        },
                        label = "TabTransition"
                    ) { targetTab ->
                        when (targetTab) {
                            LithoqTab.CHATS -> ChatsTabContent(
                                chats = uiState.chats,
                                onChatClick = { viewModel.openChat(it) },
                                onOpenActions = { viewModel.openActions(it) },
                                onPinMoreClick = { viewModel.openNewChat() },
                                onStartChatClick = { viewModel.openNewChat() }
                            )
                            LithoqTab.CALLS -> CallsTabContent(
                                onStartCall = { showNewCallPickerSheet = true }
                            )
                            LithoqTab.CONTACTS -> ContactsTabContent(
                                contacts = uiState.contacts,
                                isDiscoveringContacts = uiState.isDiscoveringContacts,
                                searchQuery = uiState.contactsSearchQuery,
                                onSearchQueryChange = { viewModel.onContactsSearchQueryChanged(context, it) },
                                onClearSearch = { viewModel.clearContactsSearch() },
                                isSearching = uiState.isContactsSearching,
                                lookupResult = uiState.contactsLookupResult,
                                lookupError = uiState.contactsLookupError,
                                discoveryMessage = uiState.contactDiscoveryMessage,
                                onDismissDiscoveryMessage = { viewModel.clearContactDiscoveryMessage() },
                                onAddSearchedPeer = { profile, openChatImmediately ->
                                    viewModel.addOrChatContactFromSearch(context, profile, openChatImmediately)
                                },
                                onDiscoverContacts = triggerContactsDiscovery,
                                onScanQrClick = { viewModel.openQrScannerSheet() },
                                onContactClick = { contact ->
                                    val cleanHandle = contact.sovereignId.substringBefore(" • ").trim()
                                    val targetId = contact.accountId.ifBlank {
                                        cleanHandle.removePrefix("@")
                                    }
                                    val handle = if (cleanHandle.startsWith("@")) cleanHandle else ""
                                    viewModel.openPeerProfile(
                                        peerId = targetId,
                                        displayName = contact.name,
                                        username = handle
                                    )
                                }
                            )
                            LithoqTab.PROFILE -> ProfileScreen(
                                onNavigateToSettings = { isSettingsOpen = true },
                                onLogoutClick = onLogoutClick,
                                onOpenScanQr = { viewModel.openQrScannerSheet() }
                            )
                        }
                    }
                }
            }
        }

        // Step 1: Contact List Screen for Group Creation (Slides in from Right)
        ContactListScreen(
            isOpen = isContactListOpen,
            onDismiss = { isContactListOpen = false },
            onNextClick = { selected ->
                selectedGroupMembers = selected
                isGroupDetailsOpen = true
            },
            contacts = availableContacts,
            blockedIdentifiers = blockedContactIdentifiers
        )

        // Step 2: Group Details Screen with Bottom-to-Up Creating Dialog Sheet
        GroupDetailsScreen(
            isOpen = isGroupDetailsOpen,
            onDismiss = { isGroupDetailsOpen = false },
            selectedMembers = selectedGroupMembers,
            onCreateGroup = { name, desc, initials, cleanAvatarBytes, rotateDays ->
                val newGroupId = "group_${UUID.randomUUID().toString().take(8)}"
                val ownerMember = GroupMemberItem(
                    id = "self",
                    name = "You",
                    username = "@you",
                    role = GroupRole.OWNER,
                    initials = "ME",
                    avatarBg = Color(0xFFEFF7F9),
                    avatarColor = Color(0xFF1E758C)
                )
                val realGroupMembers = listOf(ownerMember) + selectedGroupMembers.map {
                    it.copy(role = GroupRole.MEMBER)
                }

                val newGroupChat = ChatItem(
                    id = newGroupId,
                    name = name,
                    username = "@${name.lowercase().replace(" ", "_")}",
                    initials = initials,
                    isGroup = true,
                    lastMessage = "Group created",
                    time = "Just now",
                    unreadCount = 0,
                    isVerified = true,
                    groupMembers = realGroupMembers
                )
                viewModel.addNewChatPeer(
                    peer = newGroupChat,
                    context = context,
                    groupAvatarCleanBytes = cleanAvatarBytes,
                    groupAvatarRotateDays = rotateDays
                )
                isGroupDetailsOpen = false
                isContactListOpen = false
                Toast.makeText(context, "Group \"$name\" created successfully", Toast.LENGTH_SHORT).show()
            }
        )
    }
            }
        }
    }
    }

    // Global Search Screen (Dual-Mode MediaLinkScreen across SQLCipher chats, media, links, docs & audio)
    val globalWatermarkLabel = remember(context) {
        val handle = app.platform.client.core.session.SessionManager
            .getInstance(context)
            .getUsername()
            .orEmpty()
            .trim()
        if (handle.isNotBlank()) {
            val formatted = if (handle.startsWith("@")) handle else "@$handle"
            "Protected • $formatted"
        } else {
            "Protected"
        }
    }
    MediaLinkScreen(
        isOpen = uiState.isSearchModalOpen && uiState.activeChat == null,
        conversationId = null,
        availableChats = uiState.chats,
        viewerWatermarkLabel = globalWatermarkLabel,
        onClose = { viewModel.closeSearch() },
        onOpenConversation = { selectedChat ->
            viewModel.closeSearch()
            viewModel.openChat(selectedChat)
        },
        onJumpToMessage = { convId, msgId ->
            viewModel.openChatAtMessage(context, convId, msgId)
        }
    )

    // Modal Sheets
    MainModals(
        uiState = uiState,
        viewModel = viewModel,
        context = context,
        onOpenNewGroup = {
            viewModel.closeNewChat()
            isContactListOpen = true
        }
    )

    // Dedicated Right-to-Left Chat Notifications & Mute Schedule Screen
    val notifTarget = uiState.chatNotificationsTarget
    MessageMuteNotificationsScreen(
        isOpen = notifTarget != null,
        conversationId = notifTarget?.id.orEmpty(),
        chatName = notifTarget?.name.orEmpty(),
        chatSubtitle = notifTarget?.username.orEmpty(),
        isGroup = notifTarget?.isGroup == true,
        onClose = { viewModel.closeChatNotificationsScreen() },
        onMuteStateChanged = { muted ->
            notifTarget?.let { viewModel.updateChatMuteState(it.id, muted) }
        }
    )

    val activeProfileTarget = uiState.activeUserProfileTarget
    UserProfileOverlay(
        isOpen = activeProfileTarget != null,
        peerId = activeProfileTarget?.peerId.orEmpty(),
        initialDisplayName = activeProfileTarget?.displayName.orEmpty(),
        initialUsername = activeProfileTarget?.username.orEmpty(),
        initialIsBlocked = activeProfileTarget?.isBlocked ?: false,
        onClose = { viewModel.closePeerProfile() },
        onMessageClick = { peerId, name, username ->
            viewModel.openOrStartPeerChat(context, peerId, name, username)
        },
        onAudioCallClick = { peerId, name ->
            startEncryptedCall(name, peerId, false)
        },
        onVideoCallClick = { peerId, name ->
            startEncryptedCall(name, peerId, true)
        },
        onOpenGroupClick = { grp ->
            viewModel.closePeerProfile()
            viewModel.openChatById(context, grp.groupId)
        },
        onBlockStateChanged = { peerId, nowBlocked ->
            viewModel.syncPeerBlockState(peerId, nowBlocked, context)
        },
        onMuteStateChanged = { peerId, muted ->
            viewModel.updateChatMuteState(peerId, muted)
        },
        onConfidentialChanged = { peerId, enabled ->
            viewModel.toggleConfidentialFromProfile(context, peerId, enabled)
        },
        onJumpToChatMessage = { convId, msgId, _, _ ->
            viewModel.openChatAtMessage(context, convId, msgId)
        }
    )

    SavedRemindersScreen(
        isOpen = isGlobalRemindersOpen,
        conversationIdFilter = null,
        onClose = { isGlobalRemindersOpen = false },
        onJumpToMessage = { item ->
            isGlobalRemindersOpen = false
            isSettingsOpen = false
            viewModel.openChatAtMessage(context, item.conversationId, item.messageId)
        }
    )

    SavedScheduledMessagesScreen(
        isOpen = isGlobalScheduledOpen,
        conversationIdFilter = null,
        onClose = { isGlobalScheduledOpen = false },
        onOpenChat = { item ->
            isGlobalScheduledOpen = false
            isSettingsOpen = false
            viewModel.openChatById(context, item.conversationId)
        }
    )

    // New Phone Encrypted Chats Download & 6-Digit PIN Decrypt Prompt (Bottom-to-Up)
    SettingsBottomSheet(
        isOpen = uiState.showChatDecryptDialog,
        onDismiss = { if (!uiState.isDecryptingChats) viewModel.setChatDecryptDialogVisible(false) },
        title = "Decrypt Encrypted Chats",
        subtitle = "Restore archived conversations onto this device",
        icon = Icons.Default.Download,
        isDismissBlocked = uiState.isDecryptingChats
    ) {
        val restoreTarget = BackupStorageTarget.fromWire(uiState.pendingChatRestoreStatus?.storageProvider)
        val restoreDriveHint = uiState.pendingChatRestoreStatus?.maskedDriveEmail?.trim()?.takeIf { it.isNotEmpty() }
        val restoreSourceHint = when (restoreTarget) {
            BackupStorageTarget.GOOGLE_DRIVE_APPDATA -> if (restoreDriveHint != null) {
                "Backup source: Google Drive ($restoreDriveHint)."
            } else {
                "Backup source: Google Drive (App Folder)."
            }
            BackupStorageTarget.LOCAL_FILE -> "Backup source: Local .lqb3 file."
            BackupStorageTarget.BYO_WEBDAV -> "Backup source: BYO HTTPS WebDAV."
            BackupStorageTarget.POSTGRES_INLINE -> "Backup source: Encrypted Cloud Archive."
        }
        Text(
            text = "Enter your 6-digit Chat Backup PIN to verify and decrypt your conversations. $restoreSourceHint",
            fontSize = 12.5.sp,
            color = textSecondary,
            lineHeight = 17.sp
        )
        if (uiState.showChatWebDavInputs || restoreTarget == BackupStorageTarget.BYO_WEBDAV) {
            OutlinedTextField(
                value = uiState.chatWebDavUrlInput,
                onValueChange = { viewModel.onChatWebDavUrlChanged(it) },
                label = { Text("HTTPS WebDAV URL") },
                singleLine = true,
                enabled = !uiState.isDecryptingChats,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = uiState.chatWebDavUsernameInput,
                    onValueChange = { viewModel.onChatWebDavUsernameChanged(it) },
                    label = { Text("Username") },
                    singleLine = true,
                    enabled = !uiState.isDecryptingChats,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                )
                OutlinedTextField(
                    value = uiState.chatWebDavPasswordInput,
                    onValueChange = { viewModel.onChatWebDavPasswordChanged(it) },
                    label = { Text("App Password") },
                    singleLine = true,
                    enabled = !uiState.isDecryptingChats,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                )
            }
        }
        OutlinedTextField(
            value = uiState.chatDecryptPinInput,
            onValueChange = { viewModel.onChatDecryptPinChanged(it) },
            label = { Text("6-Digit Backup PIN") },
            placeholder = { Text("000000") },
            singleLine = true,
            enabled = !uiState.isDecryptingChats,
            isError = uiState.chatDecryptError != null,
            textStyle = LocalTextStyle.current.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                letterSpacing = 5.sp,
                textAlign = TextAlign.Center
            ),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )
        uiState.chatDecryptError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = Color(0xFFFEF2F2),
                borderColor = Color(0xFFFECACA),
                textColor = Color(0xFFDC2626)
            )
        }
        if (uiState.showChatDriveAccountMismatchSwitch) {
            OutlinedButton(
                onClick = { viewModel.switchGoogleAccountForChatRestore(context) },
                enabled = !uiState.isDecryptingChats,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, primaryTeal)
            ) {
                Text("Switch Google Account", color = primaryTeal, fontWeight = FontWeight.SemiBold)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.setChatDecryptDialogVisible(false) },
                enabled = !uiState.isDecryptingChats,
                modifier = Modifier.weight(1f).heightIn(min = metrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Later", color = textSecondary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = { viewModel.downloadAndDecryptChatsOnNewPhone(context) },
                enabled = !uiState.isDecryptingChats && uiState.chatDecryptPinInput.length == 6,
                modifier = Modifier.weight(1.4f).heightIn(min = metrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                Text(
                    text = if (uiState.isDecryptingChats) "Decrypting..." else "Download & Decrypt",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    // Contact Picker Sheet for Starting a New Call from Calls Tab
    SettingsBottomSheet(
        isOpen = showNewCallPickerSheet,
        onDismiss = { showNewCallPickerSheet = false },
        title = "New Call",
        subtitle = "Choose a contact for voice or video",
        icon = Icons.Default.Call
    ) {
        if (availableContacts.isEmpty()) {
            Text(
                text = "No contacts available yet. Add or message someone first to call them.",
                fontSize = 13.5.sp,
                color = textSecondary,
                lineHeight = 19.sp
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                availableContacts.forEach { member ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SovereignCircularAvatar(
                            identifier = member.id,
                            initials = member.initials.ifBlank { member.name.take(2).uppercase() },
                            localPath = null,
                            size = 40.dp,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = member.name,
                                color = textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = member.username,
                                color = textSecondary,
                                fontSize = 12.sp
                            )
                        }
                        IconButton(onClick = {
                            showNewCallPickerSheet = false
                            startEncryptedCall(member.name, member.id, false)
                        }) {
                            Icon(
                                imageVector = Icons.Default.Call,
                                contentDescription = "Voice call ${member.name}",
                                tint = primaryTeal
                            )
                        }
                        IconButton(onClick = {
                            showNewCallPickerSheet = false
                            startEncryptedCall(member.name, member.id, true)
                        }) {
                            Icon(
                                imageVector = Icons.Default.Videocam,
                                contentDescription = "Video call ${member.name}",
                                tint = primaryTeal
                            )
                        }
                    }
                    HorizontalDivider(
                        color = Color(0xFFF1F5F9),
                        thickness = 0.7.dp,
                        modifier = Modifier.padding(start = 52.dp)
                    )
                }
            }
        }
    }
}
