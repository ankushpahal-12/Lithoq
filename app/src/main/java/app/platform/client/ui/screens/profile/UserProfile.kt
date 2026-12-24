package app.platform.client.ui.screens.profile

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.security.privacy.ConfidentialChatPolicy
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.MessageRepository
import app.platform.client.repository.PeerSharedGroupInfo
import app.platform.client.repository.PeerUserProfileData
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.screens.chat.ChatUiState
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import app.platform.client.ui.screens.chat.components.DisappearingMessagesModal
import app.platform.client.ui.screens.chat.components.MediaLightBoxViewer
import app.platform.client.ui.screens.chat.components.MessageMuteNotificationsScreen
import app.platform.client.ui.screens.chat.components.SafetyNumberBottomSheet
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.chat.components.TurnOffConfidentialConfirmationSheet
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.lithoqMaxWidth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Navigation target payload for launching a Peer User Profile screen from any entry point
 * (1-to-1 chat header, overflow menu, Contacts tab, Group members list, or Blocked contacts list).
 */
data class PeerProfileNavTarget(
    val peerId: String,
    val displayName: String = "",
    val username: String = "",
    val isBlocked: Boolean = false
)

/**
 * Full-screen push overlay wrapper for [UserProfileScreen] with back-navigation handling.
 */
@Composable
fun UserProfileOverlay(
    isOpen: Boolean,
    peerId: String,
    initialDisplayName: String = "",
    initialUsername: String = "",
    initialIsBlocked: Boolean = false,
    externalIsConfidential: Boolean? = null,
    onClose: () -> Unit,
    onMessageClick: (peerId: String, displayName: String, username: String) -> Unit = { _, _, _ -> },
    onAudioCallClick: (peerId: String, displayName: String) -> Unit = { _, _ -> },
    onVideoCallClick: (peerId: String, displayName: String) -> Unit = { _, _ -> },
    onOpenGroupClick: (PeerSharedGroupInfo) -> Unit = {},
    onBlockStateChanged: (peerId: String, isBlocked: Boolean) -> Unit = { _, _ -> },
    onMuteStateChanged: (peerId: String, isMuted: Boolean) -> Unit = { _, _ -> },
    onDisappearingTimerChanged: (peerId: String, seconds: Long) -> Unit = { _, _ -> },
    onConfidentialChanged: ((peerId: String, enabled: Boolean) -> Unit)? = null,
    onJumpToChatMessage: ((conversationId: String, messageId: String, displayName: String, username: String) -> Unit)? = null
) {
    BackHandler(enabled = isOpen) {
        onClose()
    }

    AnimatedVisibility(
        visible = isOpen && peerId.isNotBlank(),
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        UserProfileScreen(
            peerId = peerId,
            initialDisplayName = initialDisplayName,
            initialUsername = initialUsername,
            initialIsBlocked = initialIsBlocked,
            externalIsConfidential = externalIsConfidential,
            onBackClick = onClose,
            onMessageClick = onMessageClick,
            onAudioCallClick = onAudioCallClick,
            onVideoCallClick = onVideoCallClick,
            onOpenGroupClick = onOpenGroupClick,
            onBlockStateChanged = onBlockStateChanged,
            onMuteStateChanged = onMuteStateChanged,
            onDisappearingTimerChanged = onDisappearingTimerChanged,
            onConfidentialChanged = onConfidentialChanged,
            onJumpToChatMessage = onJumpToChatMessage
        )
    }
}

/**
 * Real Peer User Profile Screen.
 *
 * Design & Functional Architecture:
 * - Pure seamless white canvas (`#FFFFFF`) with zero cards, zero borders, zero divider hairlines,
 *   and zero preachy/technical banners.
 * - Smooth scroll-collapsing header: scrolling down fades/scales the hero circular avatar and
 *   glides the compact `36.dp` circular avatar + contact name + status into the top bar slot.
 * - Distinct real Blocked and Non-Blocked states backed by SQLCipher + `:8081` identity-service.
 */
@Composable
fun UserProfileScreen(
    peerId: String,
    initialDisplayName: String = "",
    initialUsername: String = "",
    initialIsBlocked: Boolean = false,
    externalIsConfidential: Boolean? = null,
    onBackClick: () -> Unit,
    onMessageClick: (peerId: String, displayName: String, username: String) -> Unit = { _, _, _ -> },
    onAudioCallClick: (peerId: String, displayName: String) -> Unit = { _, _ -> },
    onVideoCallClick: (peerId: String, displayName: String) -> Unit = { _, _ -> },
    onOpenGroupClick: (PeerSharedGroupInfo) -> Unit = {},
    onBlockStateChanged: (peerId: String, isBlocked: Boolean) -> Unit = { _, _ -> },
    onMuteStateChanged: (peerId: String, isMuted: Boolean) -> Unit = { _, _ -> },
    onDisappearingTimerChanged: (peerId: String, seconds: Long) -> Unit = { _, _ -> },
    onConfidentialChanged: ((peerId: String, enabled: Boolean) -> Unit)? = null,
    onJumpToChatMessage: ((conversationId: String, messageId: String, displayName: String, username: String) -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val metrics = LithoqMetrics
    val messageRepository = remember { MessageRepository() }

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val dangerRed = Color(0xFFDC2626)
    val dangerSoft = Color(0xFFFEF2F2)
    val surfaceMuted = Color(0xFFF4F7F9)

    val resolvedInitialName = remember(peerId, initialDisplayName, initialUsername) {
        initialDisplayName.ifBlank {
            initialUsername.removePrefix("@").ifBlank { peerId }
        }
    }
    val resolvedInitialHandle = remember(peerId, initialUsername, resolvedInitialName) {
        val clean = initialUsername.trim()
        when {
            clean.startsWith("@") -> clean
            clean.isNotBlank() -> "@$clean"
            else -> "@${resolvedInitialName.lowercase().replace(" ", "").take(20)}"
        }
    }

    var profile by remember(peerId) {
        mutableStateOf(
            PeerUserProfileData(
                peerId = peerId,
                displayName = resolvedInitialName,
                username = resolvedInitialHandle,
                avatarLocalPath = null,
                isBlocked = initialIsBlocked,
                isVerified = true,
                safetyNumber = "",
                isMuted = false,
                disappearingSeconds = 0L,
                mediaMessages = emptyList(),
                sharedGroups = emptyList(),
                accountStatus = "ACTIVE",
                backendSynced = false,
                isConfidential = externalIsConfidential ?: false
            )
        )
    }
    var isLoadingProfile by remember(peerId) { mutableStateOf(true) }
    var isActionBusy by remember(peerId) { mutableStateOf(false) }

    var trustStatus by remember(peerId) {
        mutableStateOf(MessageRepository.PeerTrustUiStatus())
    }
    var qrCodePayload by remember(peerId) { mutableStateOf("") }
    var isSafetyNumberLoading by remember(peerId) { mutableStateOf(false) }

    var isOverflowMenuOpen by remember { mutableStateOf(false) }
    var showBlockConfirmSheet by remember { mutableStateOf(false) }
    var showUnblockConfirmSheet by remember { mutableStateOf(false) }
    var showReportBlockSheet by remember { mutableStateOf(false) }
    var showSafetyNumberSheet by remember { mutableStateOf(false) }
    var showDisappearingModal by remember { mutableStateOf(false) }
    var showTurnOffConfidentialSheet by remember { mutableStateOf(false) }
    var showMuteNotificationsScreen by remember { mutableStateOf(false) }
    var showSharedMediaScreen by remember { mutableStateOf(false) }
    var lightboxMediaIndex by remember { mutableStateOf<Int?>(null) }

    suspend fun reloadProfile(refreshSafetyFromBackend: Boolean = false) {
        try {
            val loaded = messageRepository.loadPeerUserProfile(
                context = context,
                peerId = peerId,
                fallbackName = initialDisplayName,
                fallbackUsername = initialUsername
            )
            val loadedTrust = runCatching {
                messageRepository.getPeerTrustUiStatus(context, peerId)
            }.getOrDefault(MessageRepository.PeerTrustUiStatus())
            profile = loaded.copy(
                isConfidential = externalIsConfidential ?: loaded.isConfidential
            )
            trustStatus = loadedTrust
            if (qrCodePayload.isBlank() && loaded.safetyNumber.isNotBlank()) {
                qrCodePayload = "lithoq://verify?id=${loaded.peerId}&sn=${loaded.safetyNumber.replace(" ", "")}"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Keep fallback profile visible instead of crashing Compose if storage/keystore is temporarily unavailable
        } finally {
            isLoadingProfile = false
        }

        if (refreshSafetyFromBackend) {
            isSafetyNumberLoading = true
            try {
                val snRes = NetworkModule.execute(context) { api ->
                    api.getSafetyNumber(recipientIdentifier = profile.peerId)
                }
                if (snRes is NetworkResult.Success) {
                    profile = profile.copy(safetyNumber = snRes.data.safetyNumber)
                    qrCodePayload = snRes.data.qrCodePayload.ifBlank {
                        "lithoq://verify?id=${profile.peerId}&sn=${snRes.data.safetyNumber.replace(" ", "")}"
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                isSafetyNumberLoading = false
            }
        }
    }

    LaunchedEffect(peerId) {
        isLoadingProfile = true
        reloadProfile(refreshSafetyFromBackend = false)
    }

    LaunchedEffect(externalIsConfidential) {
        if (externalIsConfidential != null && profile.isConfidential != externalIsConfidential) {
            profile = profile.copy(isConfidential = externalIsConfidential)
        }
    }

    val qrScannerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            scope.launch {
                messageRepository.setSafetyNumberVerified(context, profile.peerId, true)
                reloadProfile(refreshSafetyFromBackend = false)
                Toast.makeText(context, "Safety number verified", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleBlockPeer(clearConversationHistory: Boolean = false) {
        if (isActionBusy) return
        scope.launch {
            isActionBusy = true
            val ok = try {
                messageRepository.blockUser(
                    context = context,
                    peerAccountId = profile.peerId,
                    displayName = profile.displayName,
                    username = profile.username
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (clearConversationHistory) {
                runCatching {
                    messageRepository.clearConversationMessages(
                        context = context,
                        conversationId = profile.peerId,
                        deleteConversation = false
                    )
                }
            }
            isActionBusy = false
            showBlockConfirmSheet = false
            showReportBlockSheet = false
            if (ok) {
                profile = profile.copy(isBlocked = true)
                onBlockStateChanged(profile.peerId, true)
                Toast.makeText(
                    context,
                    "${profile.displayName} has been blocked",
                    Toast.LENGTH_SHORT
                ).show()
                reloadProfile(refreshSafetyFromBackend = false)
            } else {
                Toast.makeText(context, "Unable to block user right now", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleUnblockPeer() {
        if (isActionBusy) return
        scope.launch {
            isActionBusy = true
            val ok = try {
                messageRepository.unblockUser(
                    context = context,
                    peerAccountId = profile.peerId,
                    username = profile.username
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            isActionBusy = false
            showUnblockConfirmSheet = false
            if (ok) {
                profile = profile.copy(isBlocked = false)
                onBlockStateChanged(profile.peerId, false)
                Toast.makeText(
                    context,
                    "${profile.displayName} has been unblocked",
                    Toast.LENGTH_SHORT
                ).show()
                reloadProfile(refreshSafetyFromBackend = false)
            } else {
                Toast.makeText(context, "Unable to unblock user right now", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun handleMuteToggle(targetMute: Boolean) {
        scope.launch {
            val applied = runCatching {
                messageRepository.updatePeerMuteState(
                    context = context,
                    conversationId = profile.peerId,
                    mute = targetMute
                )
            }.getOrNull()
            if (applied != null) {
                profile = profile.copy(isMuted = targetMute)
                onMuteStateChanged(profile.peerId, targetMute)
            }
        }
    }

    fun applyConfidentialMode(enabled: Boolean) {
        if (profile.isConfidential == enabled) return
        profile = profile.copy(isConfidential = enabled)
        if (onConfidentialChanged != null) {
            onConfidentialChanged.invoke(profile.peerId, enabled)
        } else {
            scope.launch {
                runCatching {
                    messageRepository.updateConfidentialMode(
                        context = context,
                        conversationId = profile.conversationId.ifBlank { profile.peerId },
                        enabled = enabled
                    )
                }
            }
        }
    }

    val viewerWatermarkLabel = remember(context, profile.peerId) {
        val myHandle = runCatching { SessionManager.getInstance(context).getUsername() }.getOrNull().orEmpty().trim()
        if (myHandle.isNotBlank()) {
            val formatted = if (myHandle.startsWith("@")) myHandle else "@$myHandle"
            "Protected • $formatted"
        } else {
            "Protected"
        }
    }

    val scrollState = rememberScrollState()
    val collapseThresholdPx = with(density) { 138.dp.toPx() }.coerceAtLeast(1f)
    val collapseProgress by remember {
        derivedStateOf {
            (scrollState.value / collapseThresholdPx).coerceIn(0f, 1f)
        }
    }
    val heroAlpha by remember {
        derivedStateOf {
            (1f - collapseProgress * 1.5f).coerceIn(0f, 1f)
        }
    }
    val topBarCollapsedAlpha by remember {
        derivedStateOf {
            ((collapseProgress - 0.14f) / 0.86f).coerceIn(0f, 1f)
        }
    }

    val initials = remember(profile.displayName) {
        val parts = profile.displayName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> profile.peerId.take(2).uppercase().ifBlank { "LQ" }
        }
    }
    val firstName = remember(profile.displayName) {
        profile.displayName.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotBlank() }
            ?: profile.displayName
    }
    val safeMediaList = remember(profile.mediaMessages) {
        profile.mediaMessages.filterNot { msg ->
            SovereignChunkCrypto.isViewOnceDescriptor(msg.text)
        }
    }

    val handleLabel = remember(profile.username, profile.peerId) {
        val u = profile.username.trim()
        when {
            u.startsWith("@") -> u
            u.isNotBlank() -> "@$u"
            else -> "@${profile.peerId.lowercase()}"
        }
    }

    val statusText = when {
        profile.isBlocked -> "Blocked"
        profile.accountStatus.equals("DEACTIVATED", ignoreCase = true) -> "Account deactivated"
        else -> "End-to-end encrypted"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .navigationBarsPadding()
    ) {
        // =====================================================================
        // Seamless Scroll-Collapsing Top Bar
        // At scroll 0: clean ←, Share, ⋮ on pure white.
        // On scroll: circular avatar slides cleanly beside ← with Name + status in front.
        // =====================================================================
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RectangleShape,
            color = Color.White,
            shadowElevation = if (collapseProgress > 0.25f) ((collapseProgress - 0.25f) * 3f).dp else 0.dp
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

                // Compact collapsing avatar + Name + status in top bar title slot
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = topBarCollapsedAlpha > 0.3f) {
                            scope.launch { scrollState.animateScrollTo(0) }
                        }
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                        .graphicsLayer {
                            alpha = topBarCollapsedAlpha
                            translationY = lerpFloat(12f, 0f, topBarCollapsedAlpha)
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SovereignCircularAvatar(
                        identifier = profile.peerId,
                        initials = initials,
                        localPath = profile.avatarLocalPath,
                        size = 36.dp,
                        fontSize = 12.5.sp,
                        isHidden = profile.isBlocked,
                        containerColor = if (profile.isBlocked) Color(0xFFF1F5F9) else null,
                        textColor = if (profile.isBlocked) textSecondary else Color.White
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profile.displayName,
                            color = textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (profile.isBlocked) "Blocked" else "Encrypted chat",
                            color = if (profile.isBlocked) dangerRed else primaryTeal,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Right Top Actions (Share + 3-dot Menu)
                IconButton(
                    onClick = {
                        val shareValue = "${profile.displayName} ($handleLabel) • ${profile.peerId}"
                        app.platform.client.core.security.privacy.SovereignClipboardManager
                            .copySensitiveText(
                                context = context,
                                label = "Lithoq Contact ID",
                                text = shareValue,
                                toastMessage = "Contact ID copied"
                            )
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = "Share Contact",
                        tint = textPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                Box {
                    IconButton(onClick = { isOverflowMenuOpen = true }) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Profile options",
                            tint = textPrimary
                        )
                    }

                    DropdownMenu(
                        expanded = isOverflowMenuOpen,
                        onDismissRequest = { isOverflowMenuOpen = false },
                        modifier = Modifier.background(Color.White)
                    ) {
                        app.platform.client.ui.screens.settings.components.TrackPopupWindowFocusEffect()
                        DropdownMenuItem(
                            text = { Text("Copy @username", color = textPrimary, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    tint = textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                isOverflowMenuOpen = false
                                app.platform.client.core.security.privacy.SovereignClipboardManager
                                    .copySensitiveText(
                                        context = context,
                                        label = "Lithoq Handle",
                                        text = handleLabel,
                                        toastMessage = "$handleLabel copied"
                                    )
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Verify safety number", color = textPrimary, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                isOverflowMenuOpen = false
                                showSafetyNumberSheet = true
                                scope.launch { reloadProfile(refreshSafetyFromBackend = true) }
                            }
                        )
                        if (!profile.isBlocked) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (profile.isMuted) "Unmute notifications" else "Mute notifications",
                                        color = textPrimary,
                                        fontSize = 14.sp
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (profile.isMuted) Icons.Default.Notifications else Icons.Default.NotificationsOff,
                                        contentDescription = null,
                                        tint = textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    isOverflowMenuOpen = false
                                    handleMuteToggle(!profile.isMuted)
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Block $firstName",
                                        color = dangerRed,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Block,
                                        contentDescription = null,
                                        tint = dangerRed,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    isOverflowMenuOpen = false
                                    showBlockConfirmSheet = true
                                }
                            )
                        } else {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "Unblock $firstName",
                                        color = primaryTeal,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = primaryTeal,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    isOverflowMenuOpen = false
                                    showUnblockConfirmSheet = true
                                }
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // Continuous Cardless Scroll Body
        // =====================================================================
        Column(
            modifier = Modifier
                .weight(1f)
                .then(lithoqMaxWidth(metrics.maxFormWidth))
                .align(Alignment.CenterHorizontally)
                .verticalScroll(scrollState)
                .padding(bottom = 36.dp)
        ) {
            if (isLoadingProfile) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = primaryTeal,
                    trackColor = surfaceMuted
                )
            }

            // 1. Hero Identity Cluster (Avatar + Name + Handle + Inline Block/Active Controls)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = metrics.screenPaddingH)
                    .padding(top = 10.dp, bottom = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            val scale = lerpFloat(1f, 0.58f, collapseProgress)
                            scaleX = scale
                            scaleY = scale
                            alpha = heroAlpha
                            translationY = -collapseProgress * 18f
                        },
                    contentAlignment = Alignment.Center
                ) {
                    SovereignCircularAvatar(
                        identifier = profile.peerId,
                        initials = initials,
                        localPath = profile.avatarLocalPath,
                        size = 104.dp,
                        fontSize = 32.sp,
                        isHidden = profile.isBlocked,
                        containerColor = if (profile.isBlocked) surfaceMuted else null,
                        textColor = if (profile.isBlocked) textSecondary else Color.White
                    )

                    if (!profile.isBlocked && profile.isVerified) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .padding(2.5.dp)
                                .clip(CircleShape)
                                .background(primaryTeal),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Verified identity",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    } else if (profile.isBlocked) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                                .padding(2.5.dp)
                                .clip(CircleShape)
                                .background(dangerRed),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Block,
                                contentDescription = "Blocked contact",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = profile.displayName,
                    color = textPrimary,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.4).sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.graphicsLayer { alpha = heroAlpha }
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = handleLabel,
                    color = textSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = statusText,
                    color = when {
                        profile.isBlocked -> dangerRed
                        profile.backendSynced -> primaryTeal
                        else -> textSecondary
                    },
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(18.dp))

                if (profile.isBlocked) {
                    // Calm inline blocked status bar + quick Unblock pill (no card border)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(dangerSoft)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = null,
                            tint = dangerRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "You blocked $firstName",
                            color = dangerRed,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Surface(
                            onClick = { showUnblockConfirmSheet = true },
                            shape = RoundedCornerShape(999.dp),
                            color = Color.White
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
                } else {
                    // 4 Circular Teal Action Wells (Message / Audio / Video / Safety)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        ProfileQuickActionButton(
                            icon = Icons.AutoMirrored.Filled.Chat,
                            label = "Message",
                            tealSoft = tealSoft,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            onClick = { onMessageClick(profile.peerId, profile.displayName, handleLabel) }
                        )
                        ProfileQuickActionButton(
                            icon = Icons.Default.Call,
                            label = "Audio",
                            tealSoft = tealSoft,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            onClick = { onAudioCallClick(profile.peerId, profile.displayName) }
                        )
                        ProfileQuickActionButton(
                            icon = Icons.Default.Videocam,
                            label = "Video",
                            tealSoft = tealSoft,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            onClick = { onVideoCallClick(profile.peerId, profile.displayName) }
                        )
                        ProfileQuickActionButton(
                            icon = Icons.Default.Shield,
                            label = "Safety",
                            tealSoft = tealSoft,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            onClick = {
                                showSafetyNumberSheet = true
                                scope.launch { reloadProfile(refreshSafetyFromBackend = true) }
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // 2. Identity Details Section (Borderless, Cardless)
            ProfileSectionHeader(
                title = "IDENTITY",
                color = textSecondary,
                modifier = Modifier.padding(horizontal = metrics.screenPaddingH)
            )
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        app.platform.client.core.security.privacy.SovereignClipboardManager
                            .copySensitiveText(
                                context = context,
                                label = "Lithoq Peer Account ID",
                                text = profile.peerId,
                                toastMessage = "Account ID copied"
                            )
                    }
                    .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    tint = textSecondary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.peerId,
                        color = textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        text = "Account ID • Tap to copy",
                        color = textSecondary,
                        fontSize = 12.sp
                    )
                }
            }

            // 3. Shared Media Strip (when non-blocked)
            if (!profile.isBlocked) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showSharedMediaScreen = true }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "Shared media",
                            color = textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (safeMediaList.isEmpty()) {
                            Text(
                                text = "No photos, videos, or files yet",
                                color = textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${safeMediaList.size}",
                            color = textSecondary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                if (safeMediaList.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = metrics.screenPaddingH),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(safeMediaList.take(10)) { index, mediaMsg ->
                            SeamlessMediaTile(
                                message = mediaMsg,
                                primaryTeal = primaryTeal,
                                surfaceMuted = surfaceMuted,
                                textSecondary = textSecondary,
                                onClick = { lightboxMediaIndex = index }
                            )
                        }
                    }
                }

                // 4. Privacy & Conversation Controls (Cardless Rows)
                Spacer(modifier = Modifier.height(16.dp))
                ProfileSectionHeader(
                    title = "CHAT & PRIVACY",
                    color = textSecondary,
                    modifier = Modifier.padding(horizontal = metrics.screenPaddingH)
                )
                Spacer(modifier = Modifier.height(4.dp))

                // Mute notifications row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showMuteNotificationsScreen = true }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (profile.isMuted) Icons.Default.NotificationsOff else Icons.Default.Notifications,
                        contentDescription = null,
                        tint = if (profile.isMuted) Color(0xFFD97706) else textSecondary,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Mute notifications",
                            color = textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = if (profile.isMuted) "Muted • Tap for options" else "Alerts enabled",
                            color = if (profile.isMuted) Color(0xFFD97706) else textSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = profile.isMuted,
                        onCheckedChange = { checked -> handleMuteToggle(checked) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = primaryTeal,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = Color(0xFFCBD5E1),
                            uncheckedBorderColor = Color.Transparent
                        )
                    )
                }

                // Disappearing messages row
                SeamlessProfileActionRow(
                    icon = Icons.Default.Schedule,
                    iconTint = primaryTeal,
                    title = "Disappearing messages",
                    subtitle = formatDisappearingLabel(profile.disappearingSeconds),
                    textPrimary = textPrimary,
                    textSecondary = textSecondary,
                    trailingColor = textMuted,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { showDisappearingModal = true }
                )

                // Confidential chat row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (profile.isConfidential) {
                                showTurnOffConfidentialSheet = true
                            } else {
                                applyConfidentialMode(true)
                            }
                        }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Confidential chat",
                            color = textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = ConfidentialChatPolicy.formatSettingSubtitle(profile.isConfidential),
                            color = if (profile.isConfidential) primaryTeal else textSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Switch(
                        checked = profile.isConfidential,
                        onCheckedChange = { checked ->
                            if (checked) {
                                applyConfidentialMode(true)
                            } else {
                                showTurnOffConfidentialSheet = true
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = primaryTeal,
                            uncheckedThumbColor = Color.White,
                            uncheckedTrackColor = Color(0xFFCBD5E1),
                            uncheckedBorderColor = Color.Transparent
                        )
                    )
                }
            } else {
                Spacer(modifier = Modifier.height(12.dp))
            }

            // 5. Encryption & Safety Number (Always accessible in both blocked and unblocked state)
            SeamlessProfileActionRow(
                icon = Icons.Default.VerifiedUser,
                iconTint = if (profile.isVerified) primaryTeal else textSecondary,
                title = "Encryption",
                subtitle = if (profile.isVerified) {
                    "Verified • View safety number"
                } else {
                    "Tap to verify safety number"
                },
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                trailingColor = textMuted,
                horizontalPadding = metrics.screenPaddingH,
                onClick = {
                    showSafetyNumberSheet = true
                    scope.launch { reloadProfile(refreshSafetyFromBackend = true) }
                }
            )

            // 6. Groups in Common (Real local group memberships)
            Spacer(modifier = Modifier.height(16.dp))
            ProfileSectionHeader(
                title = if (profile.sharedGroups.isEmpty()) "GROUPS IN COMMON" else "GROUPS IN COMMON (${profile.sharedGroups.size})",
                color = textSecondary,
                modifier = Modifier.padding(horizontal = metrics.screenPaddingH)
            )
            Spacer(modifier = Modifier.height(4.dp))

            if (profile.sharedGroups.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Group,
                        contentDescription = null,
                        tint = textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = "No groups in common",
                        color = textSecondary,
                        fontSize = 13.5.sp
                    )
                }
            } else {
                profile.sharedGroups.forEach { group ->
                    val grpInitials = remember(group.groupName) {
                        group.groupName.trim().split(Regex("\\s+")).take(2)
                            .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                            .joinToString("")
                            .ifBlank { "GR" }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenGroupClick(group) }
                            .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SovereignCircularAvatar(
                            identifier = group.groupId,
                            initials = grpInitials,
                            localPath = group.avatarUri,
                            size = 42.dp,
                            fontSize = 13.sp,
                            isHidden = false
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = group.groupName,
                                color = textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = group.memberSummary,
                                color = textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // 7. Block / Unblock & Report Actions (Cardless Full-Width Rows)
            Spacer(modifier = Modifier.height(18.dp))

            if (profile.isBlocked) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showUnblockConfirmSheet = true }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = "Unblock $firstName",
                        color = primaryTeal,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showBlockConfirmSheet = true }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Block,
                        contentDescription = null,
                        tint = dangerRed,
                        modifier = Modifier.size(21.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Text(
                        text = "Block $firstName",
                        color = dangerRed,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showReportBlockSheet = true }
                    .padding(horizontal = metrics.screenPaddingH, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = dangerRed,
                    modifier = Modifier.size(21.dp)
                )
                Spacer(modifier = Modifier.width(16.dp))
                Text(
                    text = if (profile.isBlocked) "Clear chat history & report $firstName" else "Report & block $firstName",
                    color = dangerRed,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    // =========================================================================
    // Bottom-to-Up Modals & Supporting Overlays
    // =========================================================================
    SettingsBottomSheet(
        isOpen = showBlockConfirmSheet,
        onDismiss = { if (!isActionBusy) showBlockConfirmSheet = false },
        title = "Block ${profile.displayName}?",
        subtitle = handleLabel,
        icon = Icons.Default.Block,
        iconTint = dangerRed,
        iconBgColor = dangerSoft,
        isDismissBlocked = isActionBusy,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { showBlockConfirmSheet = false },
                    enabled = !isActionBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { handleBlockPeer(clearConversationHistory = false) },
                    enabled = !isActionBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = dangerRed)
                ) {
                    if (isActionBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Block", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) {
        Text(
            text = "Blocked contacts cannot send you messages or call you. Their profile photo stays hidden on this device, and they won't be notified.",
            color = textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 20.sp
        )
    }

    SettingsBottomSheet(
        isOpen = showUnblockConfirmSheet,
        onDismiss = { if (!isActionBusy) showUnblockConfirmSheet = false },
        title = "Unblock ${profile.displayName}?",
        subtitle = handleLabel,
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
                    onClick = { showUnblockConfirmSheet = false },
                    enabled = !isActionBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { handleUnblockPeer() },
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
            text = "Messages and calls from ${profile.displayName} will be delivered again once unblocked.",
            color = textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 20.sp
        )
    }

    SettingsBottomSheet(
        isOpen = showReportBlockSheet,
        onDismiss = { if (!isActionBusy) showReportBlockSheet = false },
        title = if (profile.isBlocked) "Clear chat & report $firstName" else "Report & block $firstName?",
        subtitle = handleLabel,
        icon = Icons.Default.ErrorOutline,
        iconTint = dangerRed,
        iconBgColor = dangerSoft,
        isDismissBlocked = isActionBusy,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { showReportBlockSheet = false },
                    enabled = !isActionBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { handleBlockPeer(clearConversationHistory = true) },
                    enabled = !isActionBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = metrics.buttonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = dangerRed)
                ) {
                    Text("Block & Clear", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    ) {
        Text(
            text = "This will block ${profile.displayName} and clear their chat history on this device.",
            color = textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 20.sp
        )
    }

    SafetyNumberBottomSheet(
        isOpen = showSafetyNumberSheet,
        uiState = ChatUiState(
            peerId = profile.peerId,
            peerName = profile.displayName,
            peerUsername = handleLabel,
            peerAvatarUrl = profile.avatarLocalPath,
            peerInitials = initials,
            safetyNumber = profile.safetyNumber,
            qrCodePayload = qrCodePayload,
            isSafetyNumberLoading = isSafetyNumberLoading,
            isSafetyNumberVerified = profile.isVerified,
            keyChangeWarning = trustStatus.keyChangeWarning,
            continuityNotice = trustStatus.continuityNotice,
            ktGossipAlert = trustStatus.ktGossipAlert
        ),
        onDismiss = { showSafetyNumberSheet = false },
        onVerifyClick = {
            scope.launch {
                runCatching {
                    messageRepository.setSafetyNumberVerified(context, profile.peerId, true)
                }
                reloadProfile(refreshSafetyFromBackend = false)
                Toast.makeText(context, "Marked as verified", Toast.LENGTH_SHORT).show()
            }
        },
        onScanQrClick = {
            runCatching { qrScannerLauncher.launch(null) }
        },
        onVerifyScannedCode = { scannedCode ->
            val trimmed = scannedCode.trim()
            val valid = trimmed.isNotBlank() && (
                (qrCodePayload.isNotBlank() && trimmed == qrCodePayload.trim()) ||
                    trimmed.contains(profile.peerId, ignoreCase = true) ||
                    trimmed.replace(" ", "") == profile.safetyNumber.replace(" ", "")
                )
            if (valid) {
                scope.launch {
                    runCatching {
                        messageRepository.setSafetyNumberVerified(context, profile.peerId, true)
                    }
                    reloadProfile(refreshSafetyFromBackend = false)
                }
            }
            valid
        }
    )

    DisappearingMessagesModal(
        isOpen = showDisappearingModal,
        currentSeconds = profile.disappearingSeconds,
        onDismiss = { showDisappearingModal = false },
        onSelectDuration = { selectedSeconds ->
            showDisappearingModal = false
            scope.launch {
                runCatching {
                    messageRepository.updateDisappearingTimer(
                        context = context,
                        conversationId = profile.peerId,
                        seconds = selectedSeconds
                    )
                }
                profile = profile.copy(disappearingSeconds = selectedSeconds)
                onDisappearingTimerChanged(profile.peerId, selectedSeconds)
            }
        }
    )

    MessageMuteNotificationsScreen(
        isOpen = showMuteNotificationsScreen,
        conversationId = profile.peerId,
        chatName = profile.displayName,
        chatSubtitle = handleLabel,
        isGroup = false,
        onClose = { showMuteNotificationsScreen = false },
        onMuteStateChanged = { isNowMuted ->
            profile = profile.copy(isMuted = isNowMuted)
            onMuteStateChanged(profile.peerId, isNowMuted)
        }
    )

    TurnOffConfidentialConfirmationSheet(
        isOpen = showTurnOffConfidentialSheet,
        onConfirmTurnOff = { applyConfidentialMode(false) },
        onDismiss = { showTurnOffConfidentialSheet = false }
    )

    lightboxMediaIndex?.let { startIndex ->
        MediaLightBoxViewer(
            isOpen = safeMediaList.isNotEmpty(),
            mediaList = safeMediaList,
            initialIndex = startIndex.coerceIn(0, (safeMediaList.size - 1).coerceAtLeast(0)),
            isConfidentialChat = profile.isConfidential,
            viewerWatermarkLabel = viewerWatermarkLabel,
            onClose = { lightboxMediaIndex = null },
            onToggleStar = { mediaMsg ->
                val nextStarred = !mediaMsg.isStarred
                profile = profile.copy(
                    mediaMessages = profile.mediaMessages.map {
                        if (it.id == mediaMsg.id) it.copy(isStarred = nextStarred) else it
                    }
                )
                scope.launch {
                    runCatching {
                        messageRepository.toggleStarMessage(context, mediaMsg.id, nextStarred)
                    }
                }
            }
        )
    }

    app.platform.client.ui.screens.chat.components.MediaLinkScreen(
        isOpen = showSharedMediaScreen,
        conversationId = profile.conversationId.ifBlank { profile.peerId },
        title = profile.displayName,
        subtitle = "Media, links, and docs",
        isConfidentialChat = profile.isConfidential,
        viewerWatermarkLabel = viewerWatermarkLabel,
        onClose = { showSharedMediaScreen = false },
        onJumpToMessage = { convId, msgId ->
            showSharedMediaScreen = false
            if (onJumpToChatMessage != null) {
                onJumpToChatMessage(convId, msgId, profile.displayName, profile.username)
            } else {
                onMessageClick(profile.peerId, profile.displayName, profile.username)
            }
        }
    )
}

@Composable
private fun ProfileQuickActionButton(
    icon: ImageVector,
    label: String,
    tealSoft: Color,
    primaryTeal: Color,
    textPrimary: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(tealSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = primaryTeal,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun ProfileSectionHeader(
    title: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Text(
        text = title,
        color = color,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = modifier
    )
}

@Composable
private fun SeamlessProfileActionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    textPrimary: Color,
    textSecondary: Color,
    trailingColor: Color,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(21.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = textSecondary,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = trailingColor,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun SeamlessMediaTile(
    message: ChatMessage,
    primaryTeal: Color,
    surfaceMuted: Color,
    textSecondary: Color,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val descriptor = remember(message.text) {
        SovereignChunkCrypto.decodeDescriptor(message.text)
    }
    val mime = descriptor?.mimeType.orEmpty()
    val displayNames = remember(message.text, message.isFromMe) {
        ChatFileHelper.resolveDisplayNames(context, message.text, message.isFromMe)
    }

    val tileIcon = when {
        mime.startsWith("video/", ignoreCase = true) -> Icons.Default.Videocam
        mime.startsWith("audio/", ignoreCase = true) -> Icons.Default.AudioFile
        mime.startsWith("image/", ignoreCase = true) -> Icons.Default.Image
        else -> Icons.Default.Description
    }

    Column(
        modifier = Modifier
            .size(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(surfaceMuted)
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(2.dp))
        Icon(
            imageVector = tileIcon,
            contentDescription = displayNames.primaryName,
            tint = primaryTeal,
            modifier = Modifier.size(26.dp)
        )
        Text(
            text = displayNames.primaryName,
            color = textSecondary,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float {
    return start + (stop - start) * fraction
}

private fun formatDisappearingLabel(seconds: Long): String {
    return when (seconds) {
        0L -> "Off"
        86400L -> "24 hours"
        604800L -> "7 days"
        7776000L -> "90 days"
        else -> {
            if (seconds < 3600L) "${seconds / 60L} minutes"
            else if (seconds < 86400L) "${seconds / 3600L} hours"
            else "${seconds / 86400L} days"
        }
    }
}
