package app.platform.client.ui.screens.settings.components

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.dao.BlockedUserRecord
import app.platform.client.core.notifications.BlockedGroupMessageMode
import app.platform.client.core.notifications.BlockedGroupPolicyManager
import app.platform.client.repository.BlockableContactCandidate
import app.platform.client.repository.MessageRepository
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.profile.PeerProfileNavTarget
import app.platform.client.ui.screens.profile.UserProfileOverlay
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.lithoqMaxWidth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Dedicated Settings -> Blocked Contacts management screen.
 *
 * Designed on a pure seamless white (`#FFFFFF`) canvas with zero cards, zero borders,
 * and zero hairline dividers:
 * - Real SQLCipher + `:8081` identity-service sync via [MessageRepository.getBlockedUsers]
 * - Filterable search pill
 * - Tapping any blocked row opens [UserProfileOverlay] in blocked state
 * - Direct `+ Add` bottom-to-up sheet listing real local contacts / chats / group members
 *   or resolving any `@username` / Sovereign ID directly on the backend.
 */
@Composable
fun BlockUserContactScreen(
    onBackClick: () -> Unit,
    onBlockedCountChanged: (Int) -> Unit = {},
    onUserBlockChanged: (peerId: String, isBlocked: Boolean) -> Unit = { _, _ -> },
    onOpenChatRequested: ((peerId: String, displayName: String, username: String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val metrics = LithoqMetrics
    val messageRepository = remember { MessageRepository() }

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val surfaceMuted = Color(0xFFF4F7F9)
    val dangerRed = Color(0xFFDC2626)
    val dangerSoft = Color(0xFFFEF2F2)

    var blockedUsers by remember { mutableStateOf<List<BlockedUserRecord>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(true) }
    var isActionBusy by remember { mutableStateOf(false) }
    var loadErrorMessage by remember { mutableStateOf<String?>(null) }

    var pendingUnblockUser by remember { mutableStateOf<BlockedUserRecord?>(null) }
    var isAddSheetOpen by remember { mutableStateOf(false) }
    var candidateSearchQuery by remember { mutableStateOf("") }
    var candidates by remember { mutableStateOf<List<BlockableContactCandidate>>(emptyList()) }
    var isLoadingCandidates by remember { mutableStateOf(false) }

    var activeUserProfile by remember { mutableStateOf<PeerProfileNavTarget?>(null) }
    val groupPolicyMode by BlockedGroupPolicyManager.observeMode(context).collectAsState()
    var isGroupPolicySheetOpen by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    suspend fun reloadBlockedUsers(syncFromServer: Boolean = true) {
        isLoading = blockedUsers.isEmpty()
        loadErrorMessage = null
        try {
            val fetched = messageRepository.getBlockedUsers(context, syncFromServer = syncFromServer)
            blockedUsers = fetched
            onBlockedCountChanged(fetched.size)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            loadErrorMessage = e.message?.takeIf { it.isNotBlank() } ?: "Unable to load blocked contacts."
        } finally {
            isLoading = false
        }
    }

    suspend fun loadBlockCandidates() {
        isLoadingCandidates = true
        try {
            candidates = messageRepository.getBlockableCandidates(context)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            candidates = emptyList()
            Toast.makeText(
                context,
                e.message?.takeIf { it.isNotBlank() } ?: "Unable to load contacts",
                Toast.LENGTH_SHORT
            ).show()
        } finally {
            isLoadingCandidates = false
        }
    }

    fun performBlockContact(
        peerAccountId: String,
        displayName: String,
        username: String?,
        syncAfter: Boolean,
        successToast: String,
        failureToast: String
    ) {
        scope.launch {
            isActionBusy = true
            val ok = try {
                messageRepository.blockUser(
                    context = context,
                    peerAccountId = peerAccountId,
                    displayName = displayName,
                    username = username
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                false
            } finally {
                isActionBusy = false
            }
            if (ok) {
                isAddSheetOpen = false
                onUserBlockChanged(peerAccountId, true)
                reloadBlockedUsers(syncFromServer = syncAfter)
                Toast.makeText(context, successToast, Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, failureToast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        reloadBlockedUsers(syncFromServer = true)
    }

    BackHandler(enabled = activeUserProfile == null && !isAddSheetOpen && pendingUnblockUser == null && !isGroupPolicySheetOpen) {
        onBackClick()
    }

    val filteredBlockedUsers = remember(blockedUsers, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) {
            blockedUsers
        } else {
            blockedUsers.filter { user ->
                user.displayName.lowercase().contains(q) ||
                    user.username.lowercase().contains(q) ||
                    user.accountId.lowercase().contains(q)
            }
        }
    }

    val filteredCandidates = remember(candidates, candidateSearchQuery) {
        val q = candidateSearchQuery.trim().lowercase()
        if (q.isBlank()) {
            candidates
        } else {
            candidates.filter { item ->
                item.displayName.lowercase().contains(q) ||
                    item.username.lowercase().contains(q) ||
                    item.accountId.lowercase().contains(q)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Seamless Borderless Sticky Top Bar
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RectangleShape,
                color = Color.White,
                shadowElevation = if (listState.canScrollBackward) 2.dp else 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = textPrimary
                        )
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "Blocked contacts",
                        color = textPrimary,
                        fontSize = 18.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.3).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Surface(
                        onClick = {
                            candidateSearchQuery = ""
                            isAddSheetOpen = true
                            scope.launch { loadBlockCandidates() }
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = tealSoft
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Block contact",
                                tint = primaryTeal,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Add",
                                color = primaryTeal,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
            }

            // Constrained main scroll container
            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(lithoqMaxWidth(metrics.maxFormWidth))
                    .align(Alignment.CenterHorizontally)
            ) {
                if (isLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = primaryTeal,
                        trackColor = surfaceMuted
                    )
                }

                loadErrorMessage?.let { err ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = metrics.screenPaddingH, vertical = 6.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(dangerSoft)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = err,
                            color = dangerRed,
                            fontSize = 12.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Retry",
                            color = primaryTeal,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable {
                                scope.launch { reloadBlockedUsers(syncFromServer = true) }
                            }
                        )
                    }
                }

                // Seamless Pill Search Field
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(surfaceMuted)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Search blocked contacts...",
                                color = textMuted,
                                fontSize = 14.sp
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            cursorBrush = SolidColor(primaryTeal),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear search",
                            tint = textSecondary,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { searchQuery = "" }
                        )
                    }
                }

                // Seamless Group Policy Selector Row ("In shared groups") — pure white canvas, zero cards
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { isGroupPolicySheetOpen = true }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (groupPolicyMode == BlockedGroupMessageMode.STRICT_DROP) tealSoft else dangerSoft
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (groupPolicyMode == BlockedGroupMessageMode.STRICT_DROP) {
                                Icons.Default.Shield
                            } else {
                                Icons.Default.Block
                            },
                            contentDescription = null,
                            tint = if (groupPolicyMode == BlockedGroupMessageMode.STRICT_DROP) primaryTeal else dangerRed,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "In shared groups",
                            color = textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(1.dp))
                        Text(
                            text = groupPolicyMode.label,
                            color = textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        onClick = { isGroupPolicySheetOpen = true },
                        shape = RoundedCornerShape(999.dp),
                        color = surfaceMuted
                    ) {
                        Text(
                            text = "Change",
                            color = primaryTeal,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                if (!isLoading && blockedUsers.isEmpty()) {
                    // Clean Empty State (Zero Cards / Zero Technical Callouts)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = metrics.screenPaddingH * 2),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(RoundedCornerShape(36.dp))
                                .background(tealSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "No blocked contacts",
                            color = textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "When you block someone, they will no longer be able to call you or send you messages.",
                            color = textSecondary,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(22.dp))
                        Surface(
                            onClick = {
                                candidateSearchQuery = ""
                                isAddSheetOpen = true
                                scope.launch { loadBlockCandidates() }
                            },
                            shape = RoundedCornerShape(999.dp),
                            color = tealSoft
                        ) {
                            Text(
                                text = "+ Block a contact",
                                color = primaryTeal,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 11.dp)
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 32.dp)
                    ) {
                        item {
                            Text(
                                text = "${filteredBlockedUsers.size} BLOCKED",
                                color = textSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp,
                                modifier = Modifier.padding(
                                    horizontal = metrics.screenPaddingH,
                                    vertical = 8.dp
                                )
                            )
                        }

                        if (filteredBlockedUsers.isEmpty() && searchQuery.isNotBlank()) {
                            item {
                                Text(
                                    text = "No blocked contacts match \"$searchQuery\".",
                                    color = textSecondary,
                                    fontSize = 14.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = metrics.screenPaddingH, vertical = 32.dp)
                                )
                            }
                        } else {
                            items(
                                items = filteredBlockedUsers,
                                key = { it.accountId }
                            ) { blocked ->
                                val initials = remember(blocked.displayName, blocked.accountId) {
                                    blocked.displayName.trim().split(Regex("\\s+")).take(2)
                                        .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                                        .joinToString("")
                                        .ifBlank { blocked.accountId.take(2).uppercase().ifBlank { "BK" } }
                                }
                                val displayHandle = remember(blocked.username, blocked.accountId) {
                                    val h = blocked.username.trim()
                                    when {
                                        h.startsWith("@") -> h
                                        h.isNotBlank() -> "@$h"
                                        else -> "@${blocked.accountId.lowercase()}"
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            activeUserProfile = PeerProfileNavTarget(
                                                peerId = blocked.accountId,
                                                displayName = blocked.displayName,
                                                username = displayHandle,
                                                isBlocked = true
                                            )
                                        }
                                        .padding(
                                            horizontal = metrics.screenPaddingH,
                                            vertical = 11.dp
                                        ),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SovereignCircularAvatar(
                                        identifier = blocked.accountId,
                                        initials = initials,
                                        localPath = null,
                                        size = 46.dp,
                                        fontSize = 15.sp,
                                        isHidden = true,
                                        containerColor = surfaceMuted,
                                        textColor = textSecondary
                                    )
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = blocked.displayName.ifBlank { blocked.accountId },
                                            color = textPrimary,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = displayHandle,
                                            color = textSecondary,
                                            fontSize = 12.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Surface(
                                        onClick = { pendingUnblockUser = blocked },
                                        shape = RoundedCornerShape(999.dp),
                                        color = surfaceMuted
                                    ) {
                                        Text(
                                            text = "Unblock",
                                            color = primaryTeal,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                        )
                                    }
                                }
                            }

                            item {
                                Text(
                                    text = "Blocked contacts will no longer be able to call you or send you messages.",
                                    color = textMuted,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = metrics.screenPaddingH * 1.5f, vertical = 22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // UserProfile pushed smoothly when tapping any blocked contact row
        val profileTarget = activeUserProfile
        UserProfileOverlay(
            isOpen = profileTarget != null,
            peerId = profileTarget?.peerId.orEmpty(),
            initialDisplayName = profileTarget?.displayName.orEmpty(),
            initialUsername = profileTarget?.username.orEmpty(),
            initialIsBlocked = profileTarget?.isBlocked ?: true,
            onClose = { activeUserProfile = null },
            onMessageClick = { peerId, displayName, username ->
                activeUserProfile = null
                onOpenChatRequested?.invoke(peerId, displayName, username)
            },
            onBlockStateChanged = { peerId, nowBlocked ->
                onUserBlockChanged(peerId, nowBlocked)
                scope.launch { reloadBlockedUsers(syncFromServer = false) }
            }
        )
    }

    // Bottom-to-Up Group Quarantine Mode Picker
    SettingsBottomSheet(
        isOpen = isGroupPolicySheetOpen,
        onDismiss = { isGroupPolicySheetOpen = false },
        title = "Blocked users in groups",
        subtitle = "Choose how group messages from blocked contacts behave",
        icon = Icons.Default.Shield,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BlockedGroupMessageMode.values().forEach { option ->
                val isSelected = option == groupPolicyMode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isSelected) tealSoft else Color.Transparent)
                        .clickable {
                            BlockedGroupPolicyManager.setMode(context, option)
                            isGroupPolicySheetOpen = false
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = option.label,
                            color = if (isSelected) primaryTeal else textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = option.description,
                            color = textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) primaryTeal else Color.Transparent)
                            .border(
                                width = 2.dp,
                                color = if (isSelected) primaryTeal else Color(0xFFCBD5E1),
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                            )
                        }
                    }
                }
            }
        }
    }

    // Bottom-to-Up Unblock Confirmation Sheet
    val targetToUnblock = pendingUnblockUser
    SettingsBottomSheet(
        isOpen = targetToUnblock != null,
        onDismiss = { if (!isActionBusy) pendingUnblockUser = null },
        title = "Unblock ${targetToUnblock?.displayName ?: "contact"}?",
        subtitle = targetToUnblock?.username,
        icon = Icons.Default.CheckCircle,
        iconTint = primaryTeal,
        iconBgColor = tealSoft,
        isDismissBlocked = isActionBusy,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { pendingUnblockUser = null },
                    enabled = !isActionBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        val victim = targetToUnblock ?: return@Button
                        if (isActionBusy) return@Button
                        scope.launch {
                            isActionBusy = true
                            val ok = try {
                                messageRepository.unblockUser(
                                    context = context,
                                    peerAccountId = victim.accountId,
                                    username = victim.username
                                )
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                false
                            } finally {
                                isActionBusy = false
                                pendingUnblockUser = null
                            }
                            if (ok) {
                                onUserBlockChanged(victim.accountId, false)
                                reloadBlockedUsers(syncFromServer = false)
                                Toast.makeText(
                                    context,
                                    "${victim.displayName} has been unblocked",
                                    Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    "Could not unblock contact",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    enabled = !isActionBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    if (isActionBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Unblock", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) {
        Text(
            text = "Messages and calls from ${targetToUnblock?.displayName ?: "this contact"} will be delivered again once unblocked.",
            color = textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 20.sp
        )
    }

    // Bottom-to-Up "+ Add" Real Contact / Username Block Picker Sheet
    SettingsBottomSheet(
        isOpen = isAddSheetOpen,
        onDismiss = { if (!isActionBusy) isAddSheetOpen = false },
        title = "Block a contact",
        subtitle = "Pick from your contacts or enter @username / Sovereign ID",
        icon = Icons.Default.Block,
        iconTint = dangerRed,
        iconBgColor = dangerSoft,
        isDismissBlocked = isActionBusy
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(999.dp))
                .background(surfaceMuted)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.PersonSearch,
                contentDescription = null,
                tint = textSecondary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (candidateSearchQuery.isEmpty()) {
                    Text(
                        text = "Filter contacts or type @username...",
                        color = textMuted,
                        fontSize = 13.5.sp
                    )
                }
                BasicTextField(
                    value = candidateSearchQuery,
                    onValueChange = { candidateSearchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(
                        color = textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    cursorBrush = SolidColor(primaryTeal),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (candidateSearchQuery.isNotEmpty()) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Clear",
                    tint = textSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .clickable { candidateSearchQuery = "" }
                )
            }
        }

        // Direct @username or XXXX-XXXX-XXXX Sovereign ID lookup & block action
        val rawDirectInput = candidateSearchQuery.trim()
        val showDirectBlockOption = rawDirectInput.length >= 3 &&
            filteredCandidates.none {
                it.accountId.equals(rawDirectInput, ignoreCase = true) ||
                    it.username.removePrefix("@").equals(rawDirectInput.removePrefix("@"), ignoreCase = true)
            }

        if (showDirectBlockOption) {
            val cleanHandle = if (rawDirectInput.contains("-")) {
                rawDirectInput.uppercase()
            } else {
                val stripped = rawDirectInput.removePrefix("@").lowercase()
                "@$stripped"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(dangerSoft)
                    .clickable(enabled = !isActionBusy) {
                        performBlockContact(
                            peerAccountId = rawDirectInput.removePrefix("@"),
                            displayName = cleanHandle,
                            username = if (cleanHandle.startsWith("@")) cleanHandle else null,
                            syncAfter = true,
                            successToast = "$cleanHandle blocked",
                            failureToast = "Could not find or block $cleanHandle"
                        )
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = null,
                    tint = dangerRed,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Block $cleanHandle",
                        color = dangerRed,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Look up on identity directory and block",
                        color = textSecondary,
                        fontSize = 11.5.sp
                    )
                }
            }
        }

        if (isLoadingCandidates) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = primaryTeal,
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.5.dp
                )
            }
        } else if (filteredCandidates.isEmpty() && !showDirectBlockOption) {
            Text(
                text = "No unblocked contacts available locally. Type a @username or Sovereign ID above to block directly.",
                color = textSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        } else {
            filteredCandidates.forEach { candidate ->
                val cInitials = candidate.displayName.trim().split(Regex("\\s+")).take(2)
                    .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                    .joinToString("")
                    .ifBlank { candidate.accountId.take(2).uppercase() }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !isActionBusy) {
                            performBlockContact(
                                peerAccountId = candidate.accountId,
                                displayName = candidate.displayName,
                                username = candidate.username,
                                syncAfter = false,
                                successToast = "${candidate.displayName} blocked",
                                failureToast = "Unable to block ${candidate.displayName}"
                            )
                        }
                        .padding(vertical = 9.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SovereignCircularAvatar(
                        identifier = candidate.accountId,
                        initials = cInitials,
                        localPath = null,
                        size = 40.dp,
                        fontSize = 13.sp,
                        isHidden = false
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = candidate.displayName,
                            color = textPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = candidate.username.ifBlank { candidate.accountId },
                            color = textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = dangerSoft
                    ) {
                        Text(
                            text = "Block",
                            color = dangerRed,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}
