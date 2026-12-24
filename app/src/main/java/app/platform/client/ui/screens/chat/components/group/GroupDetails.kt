package app.platform.client.ui.screens.chat.components.group

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.crypto.AvatarSyncManager
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.core.network.api.TransferDirection
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.ui.screens.chat.components.AvatarScrubPreviewSheet
import app.platform.client.ui.screens.chat.components.ChatFileHelper
import app.platform.client.ui.screens.chat.components.FileTransferErrorBottomSheet
import app.platform.client.ui.screens.chat.components.FileTransferErrorMapper
import app.platform.client.ui.screens.chat.components.FileTransferUiError
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.chat.getSovereignGradient
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.core.security.privacy.ConfidentialChatPolicy
import app.platform.client.ui.theme.LithoqMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupDetailsScreen(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    selectedMembers: List<GroupMemberItem>,
    onCreateGroup: (
        name: String,
        desc: String,
        initials: String,
        groupAvatarCleanBytes: ByteArray?,
        groupAvatarRotateDays: Int
    ) -> Unit
) {
    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val metrics = LithoqMetrics
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val primaryTeal = Color(0xFF1E758C)
        val surfaceMuted = Color(0xFFF4F7F9)
        val dividerSubtle = Color(0xFFF1F5F9)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val textMuted = Color(0xFF94A3B8)

        var groupName by remember { mutableStateOf("") }
        var groupDesc by remember { mutableStateOf("") }

        // Circular Group Icon Picker & Immediate EXIF/GPS Scrub State (G1 — no group cover banner)
        var confirmedAvatarBytes by remember { mutableStateOf<ByteArray?>(null) }
        var confirmedRotateDays by remember { mutableIntStateOf(0) }
        var showAvatarSourceSheet by remember { mutableStateOf(false) }
        var pendingPreviewBytes by remember { mutableStateOf<ByteArray?>(null) }
        var pendingPreviewMime by remember { mutableStateOf("image/jpeg") }
        var showScrubPreviewSheet by remember { mutableStateOf(false) }
        var scrubUiError by remember { mutableStateOf<FileTransferUiError?>(null) }

        val confirmedPreviewBitmap = remember(confirmedAvatarBytes) {
            confirmedAvatarBytes?.let { ChatFileHelper.decodeVerifiedAvatarBytes(it)?.asImageBitmap() }
        }

        val galleryLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.GetContent()
        ) { uri ->
            uri?.let { picked ->
                val mime = context.contentResolver.getType(picked) ?: "image/jpeg"
                scope.launch {
                    val sanitized = withContext(Dispatchers.IO) {
                        ChatFileHelper.sanitizeAvatarFromUri(context, picked, mime)
                    }
                    if (sanitized == null) {
                        scrubUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            IllegalArgumentException("Unable to decode or sanitize photo"),
                            TransferDirection.UPLOAD,
                            "Group icon"
                        )
                    } else {
                        pendingPreviewBytes?.let { SecureZeroizer.wipe(it) }
                        pendingPreviewBytes = sanitized.cleanBytes
                        pendingPreviewMime = sanitized.outputMimeType
                        showScrubPreviewSheet = true
                    }
                }
            }
        }

        val cameraLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.TakePicturePreview()
        ) { bmp ->
            bmp?.let { captured ->
                scope.launch {
                    val sanitized = withContext(Dispatchers.IO) {
                        ChatFileHelper.sanitizeAvatarFromBitmap(captured)
                    }
                    if (sanitized == null) {
                        scrubUiError = FileTransferErrorMapper.fromAvatarThrowable(
                            IllegalArgumentException("Unable to sanitize camera photo"),
                            TransferDirection.UPLOAD,
                            "Group icon"
                        )
                    } else {
                        pendingPreviewBytes?.let { SecureZeroizer.wipe(it) }
                        pendingPreviewBytes = sanitized.cleanBytes
                        pendingPreviewMime = sanitized.outputMimeType
                        showScrubPreviewSheet = true
                    }
                }
            }
        }

        DisposableEffect(isOpen) {
            onDispose {
                if (!isOpen) {
                    pendingPreviewBytes?.let { SecureZeroizer.wipe(it) }
                    pendingPreviewBytes = null
                    confirmedAvatarBytes?.let { SecureZeroizer.wipe(it) }
                    confirmedAvatarBytes = null
                }
            }
        }

        val dynamicInitials = remember(groupName) {
            val words = groupName.trim().split(" ").filter { it.isNotBlank() }
            if (words.isEmpty()) {
                "GP"
            } else if (words.size == 1) {
                words[0].take(2).uppercase()
            } else {
                "${words[0].take(1)}${words[1].take(1)}".uppercase()
            }
        }

        // Bottom-to-Up Creating Dialog Sheet State
        var isCreatingSheetOpen by remember { mutableStateOf(false) }
        var creationPhase by remember { mutableIntStateOf(1) } // 1: Keys, 2: Members, 3: Rendezvous, 4: Ready

        // Phase progression timer effect
        LaunchedEffect(isCreatingSheetOpen) {
            if (isCreatingSheetOpen) {
                creationPhase = 1
                delay(700)
                creationPhase = 2
                delay(700)
                creationPhase = 3
                delay(700)
                creationPhase = 4
                delay(500)
                isCreatingSheetOpen = false
                onCreateGroup(
                    groupName.trim(),
                    groupDesc.trim(),
                    dynamicInitials,
                    confirmedAvatarBytes,
                    confirmedRotateDays
                )
            }
        }

        Scaffold(
            topBar = {
                Surface(
                    color = Color.White,
                    shape = RectangleShape,
                    shadowElevation = 0.dp
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onDismiss) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = textPrimary
                                )
                            }

                            Spacer(modifier = Modifier.width(4.dp))

                            Column {
                                Text(
                                    text = "New group",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                                Text(
                                    text = "Name and photo",
                                    fontSize = 12.sp,
                                    color = textSecondary
                                )
                            }
                        }
                        HorizontalDivider(color = dividerSubtle)
                    }
                }
            },
            containerColor = Color.White
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Circular Group Icon Picker (EXIF/GPS stripped on pick; no cover banner)
                    Box(
                        modifier = Modifier
                            .clickable { showAvatarSourceSheet = true }
                    ) {
                        val groupAvatarSize = metrics.profileAvatarSize
                        Box(
                            modifier = Modifier
                                .size(groupAvatarSize)
                                .clip(CircleShape)
                                .background(getSovereignGradient(groupName.ifBlank { dynamicInitials })),
                            contentAlignment = Alignment.Center
                        ) {
                            if (confirmedPreviewBitmap != null) {
                                Image(
                                    bitmap = confirmedPreviewBitmap,
                                    contentDescription = "Group photo",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                )
                            } else {
                                Text(
                                    text = dynamicInitials,
                                    fontSize = metrics.clampedSp(34f),
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(textPrimary)
                                .border(2.dp, Color.White, CircleShape)
                                .align(Alignment.BottomEnd),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.CameraAlt,
                                contentDescription = "Choose group photo",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    if (confirmedPreviewBitmap != null) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Photo added",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF059669)
                        )
                    }

                    Spacer(modifier = Modifier.height(22.dp))

                    // Group Name Field
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "GROUP NAME",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp,
                                color = textSecondary
                            )
                            Text(
                                text = "${groupName.length} / 50",
                                fontSize = 11.5.sp,
                                color = textMuted
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(surfaceMuted)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (groupName.isEmpty()) {
                                Text(
                                    text = "Group name",
                                    color = textMuted,
                                    fontSize = 15.sp
                                )
                            }
                            BasicTextField(
                                value = groupName,
                                onValueChange = { if (it.length <= 50) groupName = it },
                                singleLine = true,
                                cursorBrush = SolidColor(primaryTeal),
                                textStyle = TextStyle(
                                    color = textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Group Description Field (Optional)
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "DESCRIPTION (OPTIONAL)",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            color = textSecondary
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 84.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(surfaceMuted)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            contentAlignment = Alignment.TopStart
                        ) {
                            if (groupDesc.isEmpty()) {
                                Text(
                                    text = "What is this group about?",
                                    color = textMuted,
                                    fontSize = 14.5.sp
                                )
                            }
                            BasicTextField(
                                value = groupDesc,
                                onValueChange = { groupDesc = it },
                                cursorBrush = SolidColor(primaryTeal),
                                textStyle = TextStyle(
                                    color = textPrimary,
                                    fontSize = 14.5.sp,
                                    lineHeight = 20.sp
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                HorizontalDivider(color = dividerSubtle)

                // Selected Participants Summary
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "MEMBERS · ${selectedMembers.size + 1}",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = textSecondary
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        item {
                            Surface(
                                color = surfaceMuted,
                                shape = CircleShape
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(primaryTeal),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "ME",
                                            color = Color.White,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "You",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    )
                                }
                            }
                        }

                        items(selectedMembers, key = { it.id }) { member ->
                            val hasCustomBg = member.avatarBg != Color(0xFFE2E8F0)
                            Surface(
                                color = surfaceMuted,
                                shape = CircleShape
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp)
                                ) {
                                    SovereignCircularAvatar(
                                        identifier = member.id,
                                        initials = member.initials.ifBlank { member.name.take(2).uppercase() },
                                        localPath = null,
                                        size = 28.dp,
                                        fontSize = 10.5.sp,
                                        containerColor = if (hasCustomBg) member.avatarBg else null,
                                        textColor = if (hasCustomBg) member.avatarColor else Color.White
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = member.name,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Create Group Button
                Button(
                    onClick = {
                        isCreatingSheetOpen = true
                    },
                    enabled = groupName.trim().isNotBlank(),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryTeal,
                        contentColor = Color.White,
                        disabledContainerColor = Color(0xFFE2E8F0),
                        disabledContentColor = textMuted
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(
                        text = "Create group",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Creating Group Bottom Sheet
        if (isCreatingSheetOpen) {
            ModalBottomSheet(
                onDismissRequest = { /* Wait briefly for setup completion */ },
                containerColor = Color.White,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                dragHandle = {
                    Box(
                        modifier = Modifier
                            .padding(vertical = 10.dp)
                            .size(width = 38.dp, height = 4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0xFFCBD5E1))
                    )
                }
            ) {
                app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp)
                        .padding(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (creationPhase < 4) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(34.dp),
                                color = primaryTeal,
                                strokeWidth = 3.dp
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF059669)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Ready",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column {
                            Text(
                                text = if (creationPhase < 4) "Creating group..." else "Group created",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                            Text(
                                text = groupName.trim(),
                                fontSize = 13.sp,
                                color = textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(surfaceMuted)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PhaseStepItem(
                            stepNumber = 1,
                            label = "Creating group",
                            isCurrent = creationPhase == 1,
                            isDone = creationPhase > 1,
                            primaryTeal = primaryTeal
                        )
                        PhaseStepItem(
                            stepNumber = 2,
                            label = "Adding ${formatMemberCount(selectedMembers.size)}",
                            isCurrent = creationPhase == 2,
                            isDone = creationPhase > 2,
                            primaryTeal = primaryTeal
                        )
                        PhaseStepItem(
                            stepNumber = 3,
                            label = "Setting up chat",
                            isCurrent = creationPhase == 3,
                            isDone = creationPhase > 3,
                            primaryTeal = primaryTeal
                        )
                    }
                }
            }
        }

        GroupAvatarSourceBottomSheet(
            isOpen = showAvatarSourceSheet,
            hasExistingIcon = confirmedAvatarBytes != null,
            onDismiss = { showAvatarSourceSheet = false },
            onPickGallery = {
                showAvatarSourceSheet = false
                galleryLauncher.launch("image/*")
            },
            onTakePhoto = {
                showAvatarSourceSheet = false
                cameraLauncher.launch(null)
            },
            onRemoveIcon = {
                showAvatarSourceSheet = false
                confirmedAvatarBytes?.let { SecureZeroizer.wipe(it) }
                confirmedAvatarBytes = null
                confirmedRotateDays = 0
            }
        )

        AvatarScrubPreviewSheet(
            isOpen = showScrubPreviewSheet,
            title = "Group photo",
            cleanBytes = pendingPreviewBytes,
            outputMimeType = pendingPreviewMime,
            privacyShieldMode = false,
            rotateDays = confirmedRotateDays,
            onRotateDaysChange = { confirmedRotateDays = AvatarSyncManager.normalizeRotateDays(it) },
            isUploading = false,
            onDismiss = {
                pendingPreviewBytes?.let { SecureZeroizer.wipe(it) }
                pendingPreviewBytes = null
                showScrubPreviewSheet = false
            },
            onConfirmUpload = {
                confirmedAvatarBytes?.let { SecureZeroizer.wipe(it) }
                confirmedAvatarBytes = pendingPreviewBytes?.copyOf()
                pendingPreviewBytes?.let { SecureZeroizer.wipe(it) }
                pendingPreviewBytes = null
                showScrubPreviewSheet = false
            }
        )

        FileTransferErrorBottomSheet(
            error = scrubUiError,
            onDismiss = { scrubUiError = null },
            onPrimaryAction = { err ->
                scrubUiError = null
                if (err.reason == FileTransferFailureReason.FILE_TOO_LARGE ||
                    err.reason == FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA ||
                    err.reason == FileTransferFailureReason.EMPTY_OR_UNREADABLE
                ) {
                    galleryLauncher.launch("image/*")
                }
            }
        )
    }
}

@Composable
private fun PhaseStepItem(
    stepNumber: Int,
    label: String,
    isCurrent: Boolean,
    isDone: Boolean,
    primaryTeal: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        val indicatorBg = when {
            isDone -> Color(0xFF059669)
            isCurrent -> primaryTeal
            else -> Color(0xFFE2E8F0)
        }

        val textColor = when {
            isDone -> Color(0xFF059669)
            isCurrent -> primaryTeal
            else -> Color(0xFF94A3B8)
        }

        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(indicatorBg),
            contentAlignment = Alignment.Center
        ) {
            if (isDone) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
            } else {
                Text(
                    text = "$stepNumber",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (isCurrent || isDone) FontWeight.SemiBold else FontWeight.Normal,
            color = textColor
        )
    }
}

@Preview(showBackground = true)
@Composable
fun GroupDetailsScreenPreview() {
    val sampleSelected = listOf(
        GroupMemberItem("1", "Alex Vance", "@alex", initials = "AV", avatarBg = Color(0xFFE0E7FF), avatarColor = Color(0xFF4338CA)),
        GroupMemberItem("2", "Sarah Connor", "@sarah", initials = "SC", avatarBg = Color(0xFFEDE9FE), avatarColor = Color(0xFF6D28D9))
    )

    GroupDetailsScreen(
        isOpen = true,
        onDismiss = {},
        selectedMembers = sampleSelected,
        onCreateGroup = { _, _, _, _, _ -> }
    )
}

enum class GroupRole {
    OWNER, ADMIN, MEMBER
}

data class GroupMemberItem(
    val id: String,
    val name: String,
    val username: String,
    val role: GroupRole = GroupRole.MEMBER,
    val initials: String = "",
    val avatarBg: Color = Color(0xFFE2E8F0),
    val avatarColor: Color = Color(0xFF334155)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupInfoModal(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    groupName: String,
    groupInitials: String = "",
    groupAvatarLocalPath: String? = null,
    groupDescription: String = "",
    members: List<GroupMemberItem> = emptyList(),
    onAddMemberClick: () -> Unit = {},
    onOpenGroupSettings: () -> Unit = {},
    isMuted: Boolean = false,
    isConfidential: Boolean = false,
    onConfidentialClick: () -> Unit = {},
    onOpenGroupNotifications: () -> Unit = {},
    onLeaveGroupClick: () -> Unit = {},
    canEditGroupAvatar: Boolean = false,
    canManageMembers: Boolean = false,
    canAddMembers: Boolean = true,
    onUploadGroupAvatar: (ByteArray, Int) -> Unit = { _, _ -> },
    onRemoveGroupAvatar: () -> Unit = {},
    onRemoveMember: (memberId: String, rotateGroupIcon: Boolean) -> Unit = { _, _ -> },
    onAvatarScrubError: (String) -> Unit = {},
    onMemberProfileClick: ((GroupMemberItem) -> Unit)? = null,
    blockedIdentifiers: Set<String> = emptySet(),
    onOpenMediaLinks: () -> Unit = {}
) {
    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val metrics = LithoqMetrics
        val modalContext = LocalContext.current
        val modalScope = rememberCoroutineScope()
        val listState = rememberLazyListState()
        var isSearchSheetOpen by remember { mutableStateOf(false) }
        var searchQuery by remember { mutableStateOf("") }
        var showLeaveConfirmation by remember { mutableStateOf(false) }
        var isOverflowMenuOpen by remember { mutableStateOf(false) }

        var showIconSourceSheet by remember { mutableStateOf(false) }
        var showIconPreviewSheet by remember { mutableStateOf(false) }
        var pendingIconBytes by remember { mutableStateOf<ByteArray?>(null) }
        var pendingIconMime by remember { mutableStateOf("image/jpeg") }
        var pendingIconRotateDays by remember { mutableIntStateOf(0) }
        var memberPendingRemoval by remember { mutableStateOf<GroupMemberItem?>(null) }
        var rotateIconOnMemberRemove by remember(groupAvatarLocalPath) {
            mutableStateOf(!groupAvatarLocalPath.isNullOrBlank())
        }

        val iconGalleryLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.GetContent()
        ) { uri ->
            uri?.let { picked ->
                val mime = modalContext.contentResolver.getType(picked) ?: "image/jpeg"
                modalScope.launch {
                    val sanitized = withContext(Dispatchers.IO) {
                        ChatFileHelper.sanitizeAvatarFromUri(modalContext, picked, mime)
                    }
                    if (sanitized == null) {
                        onAvatarScrubError("Unable to decode or sanitize group icon")
                    } else {
                        pendingIconBytes?.let { SecureZeroizer.wipe(it) }
                        pendingIconBytes = sanitized.cleanBytes
                        pendingIconMime = sanitized.outputMimeType
                        showIconPreviewSheet = true
                    }
                }
            }
        }

        val iconCameraLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.TakePicturePreview()
        ) { bmp ->
            bmp?.let { captured ->
                modalScope.launch {
                    val sanitized = withContext(Dispatchers.IO) {
                        ChatFileHelper.sanitizeAvatarFromBitmap(captured)
                    }
                    if (sanitized == null) {
                        onAvatarScrubError("Unable to sanitize camera photo for group icon")
                    } else {
                        pendingIconBytes?.let { SecureZeroizer.wipe(it) }
                        pendingIconBytes = sanitized.cleanBytes
                        pendingIconMime = sanitized.outputMimeType
                        showIconPreviewSheet = true
                    }
                }
            }
        }

        // Determine if scrolled past the center hero avatar to pin mini profile to top left
        val isScrolled by remember {
            derivedStateOf {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 45
            }
        }

        // WhatsApp / Sovereign Clean Color Palette
        val primaryTeal = Color(0xFF1E758C)
        val tealSoft = Color(0xFFE6F4F8)
        val amberAccent = Color(0xFFD97706)
        val amberSoft = Color(0xFFFFFBEB)
        val surfaceMuted = Color(0xFFF4F7F9)
        val dividerSubtle = Color(0xFFF1F5F9)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val textMuted = Color(0xFF94A3B8)
        val dangerRed = Color(0xFFDC2626)
        val dangerSoft = Color(0xFFFEF2F2)

        val displayInitials = groupInitials.ifBlank {
            groupName.take(2).uppercase()
        }
        val memberCountLabel = formatMemberCount(members.size)

        Scaffold(
            topBar = {
                Surface(
                    color = Color.White,
                    shape = RectangleShape,
                    shadowElevation = if (isScrolled) 2.dp else 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(onClick = onDismiss) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = textPrimary
                                )
                            }

                            AnimatedVisibility(
                                visible = isScrolled,
                                enter = fadeIn(tween(180)) + slideInHorizontally(initialOffsetX = { -20 }),
                                exit = fadeOut(tween(140)) + slideOutHorizontally(targetOffsetX = { -20 })
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(start = 4.dp)
                                ) {
                                    SovereignCircularAvatar(
                                        identifier = groupName,
                                        initials = displayInitials,
                                        localPath = groupAvatarLocalPath,
                                        size = 36.dp,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )

                                    Spacer(modifier = Modifier.width(10.dp))

                                    Column {
                                        Text(
                                            text = groupName,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = memberCountLabel,
                                            fontSize = 11.5.sp,
                                            color = textSecondary
                                        )
                                    }
                                }
                            }
                        }

                        Box {
                            IconButton(onClick = { isOverflowMenuOpen = true }) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "More options",
                                    tint = textSecondary
                                )
                            }
                            DropdownMenu(
                                expanded = isOverflowMenuOpen,
                                onDismissRequest = { isOverflowMenuOpen = false },
                                containerColor = Color.White
                            ) {
                                app.platform.client.ui.screens.settings.components.TrackPopupWindowFocusEffect()
                                if (canAddMembers) {
                                    DropdownMenuItem(
                                        text = { Text("Add members", color = textPrimary, fontSize = 14.sp) },
                                        leadingIcon = {
                                            Icon(Icons.Default.PersonAdd, contentDescription = null, tint = primaryTeal)
                                        },
                                        onClick = {
                                            isOverflowMenuOpen = false
                                            onAddMemberClick()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Search members", color = textPrimary, fontSize = 14.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Search, contentDescription = null, tint = textSecondary)
                                    },
                                    onClick = {
                                        isOverflowMenuOpen = false
                                        searchQuery = ""
                                        isSearchSheetOpen = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (isMuted) "Manage notifications" else "Mute notifications",
                                            color = textPrimary,
                                            fontSize = 14.sp
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (isMuted) Icons.Default.NotificationsOff else Icons.Default.Notifications,
                                            contentDescription = null,
                                            tint = if (isMuted) amberAccent else textSecondary
                                        )
                                    },
                                    onClick = {
                                        isOverflowMenuOpen = false
                                        onOpenGroupNotifications()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Media, links, and docs", color = textPrimary, fontSize = 14.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = textSecondary)
                                    },
                                    onClick = {
                                        isOverflowMenuOpen = false
                                        onOpenMediaLinks()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Group settings", color = textPrimary, fontSize = 14.sp) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Settings, contentDescription = null, tint = textSecondary)
                                    },
                                    onClick = {
                                        isOverflowMenuOpen = false
                                        onOpenGroupSettings()
                                    }
                                )
                                HorizontalDivider(color = dividerSubtle)
                                DropdownMenuItem(
                                    text = { Text("Leave group", color = dangerRed, fontSize = 14.sp, fontWeight = FontWeight.Medium) },
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null, tint = dangerRed)
                                    },
                                    onClick = {
                                        isOverflowMenuOpen = false
                                        showLeaveConfirmation = true
                                    }
                                )
                            }
                        }
                    }
                }
            },
            containerColor = Color.White
        ) { paddingValues ->
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(bottom = 40.dp)
            ) {
                // 1. Center Hero Header (Cardless white layout matching Contact Info)
                item {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                top = 8.dp,
                                bottom = 22.dp,
                                start = metrics.screenPaddingH,
                                end = metrics.screenPaddingH
                            )
                    ) {
                        val heroSize = metrics.profileAvatarSize
                        Box(
                            modifier = Modifier.let { base ->
                                if (canEditGroupAvatar) {
                                    base.clickable { showIconSourceSheet = true }
                                } else {
                                    base
                                }
                            },
                            contentAlignment = Alignment.Center
                        ) {
                            SovereignCircularAvatar(
                                identifier = groupName,
                                initials = displayInitials,
                                localPath = groupAvatarLocalPath,
                                size = heroSize,
                                fontSize = metrics.clampedSp(34f),
                                fontWeight = FontWeight.Bold
                            )
                            if (canEditGroupAvatar) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(textPrimary)
                                        .border(2.dp, Color.White, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CameraAlt,
                                        contentDescription = "Edit group photo",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = groupName,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = "Group • $memberCountLabel",
                            fontSize = 13.5.sp,
                            color = textSecondary
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (canAddMembers) {
                                GroupQuickActionButton(
                                    icon = Icons.Default.PersonAdd,
                                    label = "Add",
                                    iconBg = tealSoft,
                                    iconTint = primaryTeal,
                                    textColor = textPrimary,
                                    onClick = onAddMemberClick
                                )
                            }
                            GroupQuickActionButton(
                                icon = Icons.Default.Search,
                                label = "Search",
                                iconBg = tealSoft,
                                iconTint = primaryTeal,
                                textColor = textPrimary,
                                onClick = {
                                    searchQuery = ""
                                    isSearchSheetOpen = true
                                }
                            )
                            GroupQuickActionButton(
                                icon = if (isMuted) Icons.Default.NotificationsOff else Icons.Default.Notifications,
                                label = if (isMuted) "Muted" else "Mute",
                                iconBg = if (isMuted) amberSoft else tealSoft,
                                iconTint = if (isMuted) amberAccent else primaryTeal,
                                textColor = textPrimary,
                                onClick = onOpenGroupNotifications
                            )
                            GroupQuickActionButton(
                                icon = Icons.Default.PhotoLibrary,
                                label = "Media",
                                iconBg = tealSoft,
                                iconTint = primaryTeal,
                                textColor = textPrimary,
                                onClick = onOpenMediaLinks
                            )
                        }
                    }
                    HorizontalDivider(color = dividerSubtle)
                }

                // 2. Optional Group Description (Shown only when description exists)
                if (groupDescription.trim().isNotEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = metrics.screenPaddingH, vertical = 16.dp)
                        ) {
                            Text(
                                text = "ABOUT",
                                color = textSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = groupDescription.trim(),
                                fontSize = 14.5.sp,
                                color = textPrimary,
                                lineHeight = 21.sp
                            )
                        }
                        HorizontalDivider(color = dividerSubtle)
                    }
                }

                // 3. Seamless Group Actions & Settings
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 6.dp)
                    ) {
                        Text(
                            text = "MEDIA & SETTINGS",
                            color = textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            modifier = Modifier.padding(horizontal = metrics.screenPaddingH, vertical = 4.dp)
                        )

                        GroupSeamlessActionRow(
                            icon = Icons.Default.PhotoLibrary,
                            iconTint = textSecondary,
                            title = "Media, links, and docs",
                            subtitle = "Shared photos, files, and links",
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            trailingColor = textMuted,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = onOpenMediaLinks
                        )

                        GroupSeamlessActionRow(
                            icon = if (isMuted) Icons.Default.NotificationsOff else Icons.Default.Notifications,
                            iconTint = if (isMuted) amberAccent else textSecondary,
                            title = "Notifications",
                            subtitle = if (isMuted) "Muted" else "On",
                            textPrimary = textPrimary,
                            textSecondary = if (isMuted) amberAccent else textSecondary,
                            trailingColor = textMuted,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = onOpenGroupNotifications
                        )

                        GroupSeamlessActionRow(
                            icon = Icons.Default.Lock,
                            iconTint = if (isConfidential) primaryTeal else textSecondary,
                            title = "Confidential chat",
                            subtitle = ConfidentialChatPolicy.formatSettingSubtitle(isConfidential),
                            textPrimary = textPrimary,
                            textSecondary = if (isConfidential) primaryTeal else textSecondary,
                            trailingColor = textMuted,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = onConfidentialClick
                        )

                        GroupSeamlessActionRow(
                            icon = Icons.Default.Settings,
                            iconTint = textSecondary,
                            title = "Group settings",
                            subtitle = "Permissions and admins",
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            trailingColor = textMuted,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = onOpenGroupSettings
                        )
                    }
                    HorizontalDivider(color = dividerSubtle)
                }

                // 4. Members Section (Cardless white list)
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = metrics.screenPaddingH, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "MEMBERS · ${members.size}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp,
                                color = textSecondary
                            )
                            if (members.size > 4) {
                                Text(
                                    text = "Search",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryTeal,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            searchQuery = ""
                                            isSearchSheetOpen = true
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }

                        if (canAddMembers) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onAddMemberClick() }
                                    .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(tealSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PersonAdd,
                                        contentDescription = "Add members",
                                        tint = primaryTeal,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Add members",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryTeal
                                )
                            }
                        }

                        val previewMembers = members.take(6)
                        previewMembers.forEach { member ->
                            val removable = canManageMembers && member.role != GroupRole.OWNER && member.id != "self"
                            val canOpenProfile = member.id != "self" && onMemberProfileClick != null
                            val isMemberBlocked = isGroupMemberBlocked(member, blockedIdentifiers)
                            MemberRowItem(
                                member = member,
                                canRemove = removable,
                                canViewProfile = canOpenProfile,
                                isBlocked = isMemberBlocked,
                                horizontalPadding = metrics.screenPaddingH,
                                onClick = if (canOpenProfile) {
                                    { onMemberProfileClick?.invoke(member) }
                                } else if (removable) {
                                    {
                                        rotateIconOnMemberRemove = !groupAvatarLocalPath.isNullOrBlank()
                                        memberPendingRemoval = member
                                    }
                                } else null,
                                onRemoveClick = if (removable) {
                                    {
                                        rotateIconOnMemberRemove = !groupAvatarLocalPath.isNullOrBlank()
                                        memberPendingRemoval = member
                                    }
                                } else null
                            )
                        }

                        if (members.size > 6) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        searchQuery = ""
                                        isSearchSheetOpen = true
                                    }
                                    .padding(horizontal = metrics.screenPaddingH, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(CircleShape)
                                            .background(surfaceMuted),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Search,
                                            contentDescription = "View all members",
                                            tint = primaryTeal,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column {
                                        Text(
                                            text = "View all members",
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = primaryTeal
                                        )
                                        Text(
                                            text = "See all ${members.size} people in this group",
                                            fontSize = 12.sp,
                                            color = textSecondary
                                        )
                                    }
                                }

                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = null,
                                    tint = textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = dividerSubtle)
                }

                // 5. Leave Group
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showLeaveConfirmation = true }
                            .padding(horizontal = metrics.screenPaddingH, vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                            contentDescription = "Leave group",
                            tint = dangerRed,
                            modifier = Modifier.size(21.dp)
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = "Leave group",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = dangerRed
                        )
                    }
                }
            }
        }

        // Search All Members Bottom Sheet
        if (isSearchSheetOpen) {
            ModalBottomSheet(
                onDismissRequest = { isSearchSheetOpen = false },
                containerColor = Color.White,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .then(
                            app.platform.client.ui.theme.lithoqMaxWidth(
                                app.platform.client.ui.theme.LithoqMetrics.maxSheetWidth
                            )
                        )
                        .fillMaxHeight(0.85f)
                        .then(app.platform.client.ui.theme.lithoqSheetInsets())
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = app.platform.client.ui.theme.LithoqMetrics.modalPaddingH),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Members (${members.size})",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )
                        IconButton(onClick = { isSearchSheetOpen = false }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = textSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = app.platform.client.ui.theme.LithoqMetrics.modalPaddingH)
                            .clip(CircleShape)
                            .background(surfaceMuted)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Search members",
                                    color = textMuted,
                                    fontSize = 14.sp
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                cursorBrush = SolidColor(primaryTeal),
                                textStyle = TextStyle(color = textPrimary, fontSize = 14.sp),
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

                    Spacer(modifier = Modifier.height(10.dp))

                    val filteredMembers = members.filter {
                        it.name.contains(searchQuery, ignoreCase = true) ||
                            it.username.contains(searchQuery, ignoreCase = true)
                    }

                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(filteredMembers, key = { it.id }) { member ->
                            val removable = canManageMembers && member.role != GroupRole.OWNER && member.id != "self"
                            val canOpenProfile = member.id != "self" && onMemberProfileClick != null
                            val isMemberBlocked = isGroupMemberBlocked(member, blockedIdentifiers)
                            MemberRowItem(
                                member = member,
                                canRemove = removable,
                                canViewProfile = canOpenProfile,
                                isBlocked = isMemberBlocked,
                                horizontalPadding = app.platform.client.ui.theme.LithoqMetrics.modalPaddingH,
                                onClick = if (canOpenProfile) {
                                    { onMemberProfileClick?.invoke(member) }
                                } else if (removable) {
                                    {
                                        rotateIconOnMemberRemove = !groupAvatarLocalPath.isNullOrBlank()
                                        memberPendingRemoval = member
                                    }
                                } else null,
                                onRemoveClick = if (removable) {
                                    {
                                        rotateIconOnMemberRemove = !groupAvatarLocalPath.isNullOrBlank()
                                        memberPendingRemoval = member
                                    }
                                } else null
                            )
                            HorizontalDivider(color = dividerSubtle)
                        }
                    }
                }
            }
        }

        // Leave Group Confirmation Sheet
        SettingsBottomSheet(
            isOpen = showLeaveConfirmation,
            onDismiss = { showLeaveConfirmation = false },
            title = "Leave group?",
            subtitle = groupName,
            icon = Icons.AutoMirrored.Filled.ExitToApp,
            iconTint = dangerRed,
            iconBgColor = dangerSoft
        ) {
            Text(
                text = "Leave \"$groupName\"? You won't receive new messages from this group.",
                fontSize = 13.5.sp,
                color = textSecondary,
                lineHeight = 20.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { showLeaveConfirmation = false },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = app.platform.client.ui.theme.LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        showLeaveConfirmation = false
                        onLeaveGroupClick()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = app.platform.client.ui.theme.LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = dangerRed)
                ) {
                    Text("Leave", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }

        GroupAvatarSourceBottomSheet(
            isOpen = showIconSourceSheet,
            hasExistingIcon = !groupAvatarLocalPath.isNullOrBlank(),
            onDismiss = { showIconSourceSheet = false },
            onPickGallery = {
                showIconSourceSheet = false
                iconGalleryLauncher.launch("image/*")
            },
            onTakePhoto = {
                showIconSourceSheet = false
                iconCameraLauncher.launch(null)
            },
            onRemoveIcon = {
                showIconSourceSheet = false
                onRemoveGroupAvatar()
            }
        )

        AvatarScrubPreviewSheet(
            isOpen = showIconPreviewSheet,
            title = "Group photo",
            cleanBytes = pendingIconBytes,
            outputMimeType = pendingIconMime,
            privacyShieldMode = false,
            rotateDays = pendingIconRotateDays,
            onRotateDaysChange = { pendingIconRotateDays = AvatarSyncManager.normalizeRotateDays(it) },
            isUploading = false,
            onDismiss = {
                pendingIconBytes?.let { SecureZeroizer.wipe(it) }
                pendingIconBytes = null
                showIconPreviewSheet = false
            },
            onConfirmUpload = {
                val copy = pendingIconBytes?.copyOf()
                pendingIconBytes?.let { SecureZeroizer.wipe(it) }
                pendingIconBytes = null
                showIconPreviewSheet = false
                if (copy != null) {
                    try {
                        onUploadGroupAvatar(copy, pendingIconRotateDays)
                    } finally {
                        SecureZeroizer.wipe(copy)
                    }
                }
            }
        )

        val removingTarget = memberPendingRemoval
        if (removingTarget != null) {
            SettingsBottomSheet(
                isOpen = true,
                onDismiss = { memberPendingRemoval = null },
                title = "Remove ${removingTarget.name}?",
                subtitle = removingTarget.username.ifBlank { removingTarget.id },
                icon = Icons.Default.PersonRemove,
                iconTint = dangerRed,
                iconBgColor = dangerSoft
            ) {
                Text(
                    text = "${removingTarget.name} will no longer receive messages or see updates in this group.",
                    fontSize = 13.5.sp,
                    color = textSecondary,
                    lineHeight = 19.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(surfaceMuted)
                        .clickable { rotateIconOnMemberRemove = !rotateIconOnMemberRemove }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Reset group photo key",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Text(
                            text = "Refresh encryption for the group photo after removal",
                            fontSize = 11.5.sp,
                            color = textSecondary
                        )
                    }
                    Switch(
                        checked = rotateIconOnMemberRemove,
                        onCheckedChange = { rotateIconOnMemberRemove = it }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { memberPendingRemoval = null },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = app.platform.client.ui.theme.LithoqMetrics.smallButtonMinHeight),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = {
                            val targetId = removingTarget.id
                            val rotate = rotateIconOnMemberRemove
                            memberPendingRemoval = null
                            isSearchSheetOpen = false
                            onRemoveMember(targetId, rotate)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = app.platform.client.ui.theme.LithoqMetrics.smallButtonMinHeight),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = dangerRed)
                    ) {
                        Text("Remove", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupQuickActionButton(
    icon: ImageVector,
    label: String,
    iconBg: Color,
    iconTint: Color,
    textColor: Color,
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
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun GroupSeamlessActionRow(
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
            imageVector = Icons.Default.ChevronRight,
            contentDescription = null,
            tint = trailingColor,
            modifier = Modifier.size(18.dp)
        )
    }
}

private fun formatMemberCount(count: Int): String {
    return if (count == 1) "1 member" else "$count members"
}

@Composable
private fun GroupAvatarSourceBottomSheet(
    isOpen: Boolean,
    hasExistingIcon: Boolean,
    onDismiss: () -> Unit,
    onPickGallery: () -> Unit,
    onTakePhoto: () -> Unit,
    onRemoveIcon: () -> Unit
) {
    if (!isOpen) return
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val dangerRed = Color(0xFFDC2626)

    SettingsBottomSheet(
        isOpen = true,
        onDismiss = onDismiss,
        title = "Group photo",
        subtitle = "Location and camera details are removed automatically",
        icon = Icons.Default.CameraAlt,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onPickGallery)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = primaryTeal, modifier = Modifier.size(20.dp))
                }
                Column {
                    Text("Choose from gallery", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, color = Color(0xFF0F172A))
                    Text("Pick an existing photo", fontSize = 12.sp, color = Color(0xFF64748B))
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onTakePhoto)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, tint = primaryTeal, modifier = Modifier.size(20.dp))
                }
                Column {
                    Text("Take photo", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, color = Color(0xFF0F172A))
                    Text("Capture a new group photo", fontSize = 12.sp, color = Color(0xFF64748B))
                }
            }
            if (hasExistingIcon) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onRemoveIcon)
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFFEF2F2)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null, tint = dangerRed, modifier = Modifier.size(20.dp))
                    }
                    Column {
                        Text("Remove photo", fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, color = dangerRed)
                        Text("Revert to group initials", fontSize = 12.sp, color = Color(0xFF64748B))
                    }
                }
            }
        }
    }
}

private fun isGroupMemberBlocked(
    member: GroupMemberItem,
    blockedIdentifiers: Set<String>
): Boolean {
    if (member.id == "self" || blockedIdentifiers.isEmpty()) return false
    val normId = member.id.trim().lowercase()
    val normHandle = member.username.trim().removePrefix("@").lowercase()
    return (normId.isNotBlank() && blockedIdentifiers.contains(normId)) ||
        (normHandle.isNotBlank() && blockedIdentifiers.contains(normHandle))
}

@Composable
private fun MemberRowItem(
    member: GroupMemberItem,
    canRemove: Boolean = false,
    canViewProfile: Boolean = false,
    isBlocked: Boolean = false,
    horizontalPadding: androidx.compose.ui.unit.Dp = 20.dp,
    onClick: (() -> Unit)? = null,
    onRemoveClick: (() -> Unit)? = null
) {
    val hasCustomBg = member.avatarBg != Color(0xFFE2E8F0)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = horizontalPadding, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            SovereignCircularAvatar(
                identifier = member.id,
                initials = member.initials.ifBlank { member.name.take(2).uppercase() },
                localPath = null,
                size = 42.dp,
                fontSize = 14.sp,
                isHidden = isBlocked,
                containerColor = when {
                    isBlocked -> Color(0xFFF1F5F9)
                    hasCustomBg -> member.avatarBg
                    else -> null
                },
                textColor = when {
                    isBlocked -> Color(0xFF64748B)
                    hasCustomBg -> member.avatarColor
                    else -> Color.White
                },
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column {
                Text(
                    text = member.name,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF0F172A),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = member.username,
                    fontSize = 12.sp,
                    color = Color(0xFF64748B),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isBlocked) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFFFEF2F2)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = "Blocked member",
                            tint = Color(0xFFDC2626),
                            modifier = Modifier.size(10.dp)
                        )
                        Text(
                            text = "Blocked",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFDC2626)
                        )
                    }
                }
            }
            if (member.role != GroupRole.MEMBER) {
                Surface(
                    shape = CircleShape,
                    color = if (member.role == GroupRole.OWNER) Color(0xFFE6F4F8) else Color(0xFFF1F5F9)
                ) {
                    Text(
                        text = if (member.role == GroupRole.OWNER) "Owner" else "Admin",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (member.role == GroupRole.OWNER) Color(0xFF1E758C) else Color(0xFF64748B),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            if (canRemove) {
                IconButton(
                    onClick = { (onRemoveClick ?: onClick)?.invoke() },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonRemove,
                        contentDescription = "Remove member",
                        tint = Color(0xFFDC2626),
                        modifier = Modifier.size(16.dp)
                    )
                }
            } else if (canViewProfile) {
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = "View profile",
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
fun GroupInfoModalPreview() {
    val sampleMembers = listOf(
        GroupMemberItem("1", "Alex Vance", "@alex", GroupRole.OWNER, "AV", Color(0xFFE0E7FF), Color(0xFF4338CA)),
        GroupMemberItem("2", "Sarah Connor", "@sarah", GroupRole.ADMIN, "SC", Color(0xFFEDE9FE), Color(0xFF6D28D9)),
        GroupMemberItem("3", "David Miller", "@david", GroupRole.ADMIN, "DM", Color(0xFFE0F2FE), Color(0xFF0369A1)),
        GroupMemberItem("4", "Marcus Kane", "@marcus", GroupRole.MEMBER, "MK"),
        GroupMemberItem("5", "Elena Rostova", "@elena", GroupRole.MEMBER, "ER"),
        GroupMemberItem("6", "John Locke", "@locke", GroupRole.MEMBER, "JL", Color(0xFFFEF3C7), Color(0xFF92400E)),
        GroupMemberItem("7", "Sophie Wang", "@sophie", GroupRole.MEMBER, "SW", Color(0xFFFCE7F3), Color(0xFF9D174D))
    )

    GroupInfoModal(
        isOpen = true,
        onDismiss = {},
        groupName = "Engineering Core",
        groupDescription = "Release planning and sprint updates.",
        members = sampleMembers
    )
}