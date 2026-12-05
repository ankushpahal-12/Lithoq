package app.platform.client.ui.screens.chat.components.group

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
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
        val cardWhite = Color(0xFFFFFFFF)
        val bgCanvas = Color(0xFFF8FAFC)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val borderLight = Color(0xFFE2E8F0)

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
                    color = cardWhite,
                    shadowElevation = 1.dp,
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 60.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Contacts",
                                tint = textPrimary
                            )
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        Column {
                            Text(
                                text = "New group",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                            Text(
                                text = "Group info",
                                fontSize = 12.sp,
                                color = textSecondary
                            )
                        }
                    }
                }
            },
            containerColor = bgCanvas
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Photo Picker & Name Inputs Card
                Surface(
                    color = cardWhite,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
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
                                    .background(primaryTeal)
                                    .border(3.dp, Color.White, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (confirmedPreviewBitmap != null) {
                                    Image(
                                        bitmap = confirmedPreviewBitmap,
                                        contentDescription = "Scrubbed circular group icon",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(CircleShape)
                                    )
                                } else {
                                    Text(
                                        text = dynamicInitials,
                                        fontSize = metrics.clampedSp(36f),
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }

                            // Camera Badge
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(textPrimary)
                                    .border(2.dp, Color.White, CircleShape)
                                    .align(Alignment.BottomEnd),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CameraAlt,
                                    contentDescription = "Pick circular group icon",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        if (confirmedPreviewBitmap != null) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "EXIF/GPS stripped • Ready for E2EE upload",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF059669)
                            )
                        }

                        Spacer(modifier = Modifier.height(18.dp))

                        // Group Name Field (Required)
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Group name (required)",
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textSecondary
                                )
                                Text(
                                    text = "${groupName.length} / 50",
                                    fontSize = 12.sp,
                                    color = textSecondary
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            OutlinedTextField(
                                value = groupName,
                                onValueChange = {
                                    if (it.length <= 50) groupName = it
                                },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text("e.g. Engineering Core") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = primaryTeal,
                                    unfocusedBorderColor = borderLight,
                                    focusedContainerColor = Color(0xFFF8FAFC),
                                    unfocusedContainerColor = Color(0xFFF8FAFC)
                                )
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        // Group Description Field (Optional)
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "Group description (optional)",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textSecondary
                            )

                            Spacer(modifier = Modifier.height(6.dp))

                            OutlinedTextField(
                                value = groupDesc,
                                onValueChange = { groupDesc = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 90.dp),
                                placeholder = { Text("What is this group about?") },
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = primaryTeal,
                                    unfocusedBorderColor = borderLight,
                                    focusedContainerColor = Color(0xFFF8FAFC),
                                    unfocusedContainerColor = Color(0xFFF8FAFC)
                                )
                            )
                        }
                    }
                }

                // Selected Participants Summary Card
                Surface(
                    color = cardWhite,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Text(
                            text = "Members (${selectedMembers.size + 1})",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            // First Chip: You (Owner)
                            item {
                                Surface(
                                    color = Color(0xFFF1F5F9),
                                    shape = RoundedCornerShape(24.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(textPrimary),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "ME",
                                                color = Color.White,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "You (Owner)",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary
                                        )
                                    }
                                }
                            }

                            // Chosen Contacts
                            items(selectedMembers, key = { it.id }) { member ->
                                Surface(
                                    color = Color(0xFFF1F5F9),
                                    shape = RoundedCornerShape(24.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 4.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(member.avatarBg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = member.initials.ifBlank { member.name.take(2).uppercase() },
                                                color = member.avatarColor,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = member.name,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Full-Width Create Group Button
                Button(
                    onClick = {
                        isCreatingSheetOpen = true
                    },
                    enabled = groupName.trim().isNotBlank(),
                    shape = RoundedCornerShape(25.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryTeal,
                        contentColor = Color.White,
                        disabledContainerColor = Color(0xFFCBD5E1)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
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

        // =====================================================================
        // BOTTOM-TO-UP "CREATING GROUP..." MODAL BOTTOM SHEET
        // =====================================================================
        if (isCreatingSheetOpen) {
            ModalBottomSheet(
                onDismissRequest = { /* Prevent accidental cancel during crypto derivation */ },
                containerColor = cardWhite,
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp)
                        .padding(bottom = 36.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Header with Spinner & Status
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (creationPhase < 4) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(36.dp),
                                color = primaryTeal,
                                strokeWidth = 3.dp
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF059669)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Ready",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        Column {
                            Text(
                                text = if (creationPhase < 4) "Creating group..." else "Group Ready!",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                            Text(
                                text = "Setting up group",
                                fontSize = 12.sp,
                                color = textSecondary
                            )
                        }
                    }

                    // 3-Phase Step Progression Card
                    Surface(
                        color = Color(0xFFF8FAFC),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, borderLight),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            PhaseStepItem(
                                stepNumber = 1,
                                label = "Deriving group encryption keys...",
                                isCurrent = creationPhase == 1,
                                isDone = creationPhase > 1,
                                primaryTeal = primaryTeal
                            )
                            PhaseStepItem(
                                stepNumber = 2,
                                label = "Sharing encrypted keys with members...",
                                isCurrent = creationPhase == 2,
                                isDone = creationPhase > 2,
                                primaryTeal = primaryTeal
                            )
                            PhaseStepItem(
                                stepNumber = 3,
                                label = "Setting up sovereign blind rendezvous...",
                                isCurrent = creationPhase == 3,
                                isDone = creationPhase > 3,
                                primaryTeal = primaryTeal
                            )
                        }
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
            title = "Group Icon Ready",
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
    groupDescription: String = "Official group for sovereign coordination and secure project updates.",
    members: List<GroupMemberItem> = emptyList(),
    onAddMemberClick: () -> Unit = {},
    onOpenGroupSettings: () -> Unit = {},
    isMuted: Boolean = false,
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
        val primaryTealLight = Color(0xFF2B8EA6)
        val cardWhite = Color(0xFFFFFFFF)
        val bgCanvas = Color(0xFFF8FAFC)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val borderLight = Color(0xFFE2E8F0)
        val dangerRed = Color(0xFFDC2626)

        val tealGradient = Brush.linearGradient(
            colors = listOf(primaryTeal, primaryTealLight)
        )

        val displayInitials = groupInitials.ifBlank {
            groupName.take(2).uppercase()
        }

        Scaffold(
            topBar = {
                Surface(
                    color = cardWhite,
                    shadowElevation = if (isScrolled) 2.dp else 0.dp,
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 60.dp)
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
                                    contentDescription = "Back to Chat",
                                    tint = textPrimary
                                )
                            }

                            // Animated Top-Left Icon + Group Name pinned in the same line on scroll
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
                                        size = 38.dp,
                                        fontSize = 14.sp,
                                        containerColor = primaryTeal,
                                        textColor = Color.White,
                                        fontWeight = FontWeight.Bold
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
                                            text = "${members.size} members",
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
                                    contentDescription = "More Options",
                                    tint = textSecondary
                                )
                            }
                            DropdownMenu(
                                expanded = isOverflowMenuOpen,
                                onDismissRequest = { isOverflowMenuOpen = false },
                                containerColor = cardWhite
                            ) {
                                if (canAddMembers) {
                                    DropdownMenuItem(
                                        text = { Text("Add member", color = textPrimary, fontSize = 14.sp) },
                                        leadingIcon = {
                                            Icon(Icons.Default.Add, contentDescription = null, tint = primaryTeal)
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
                                            tint = if (isMuted) Color(0xFFD97706) else textSecondary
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
                                        Icon(Icons.Default.PermMedia, contentDescription = null, tint = textSecondary)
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
                                HorizontalDivider(color = Color(0xFFF1F5F9))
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
            containerColor = bgCanvas
        ) { paddingValues ->
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(bottom = 60.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 1. Center Hero Avatar Box (Smoothly scrolls & hides under sticky top bar)
                item {
                    Surface(
                        color = cardWhite,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(vertical = 24.dp, horizontal = 20.dp)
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
                                    containerColor = primaryTeal,
                                    textColor = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                                if (canEditGroupAvatar) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(28.dp)
                                            .clip(CircleShape)
                                            .background(textPrimary)
                                            .border(2.dp, Color.White, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CameraAlt,
                                            contentDescription = "Edit circular group icon",
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            Text(
                                text = groupName,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )

                            Spacer(modifier = Modifier.height(3.dp))

                            Text(
                                text = "${members.size} members",
                                fontSize = 13.sp,
                                color = textSecondary
                            )
                        }
                    }
                }

                // 2. Clean Group Description Card
                item {
                    Surface(
                        color = cardWhite,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "Description",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textSecondary
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = groupDescription,
                                fontSize = 14.sp,
                                color = textPrimary,
                                lineHeight = 20.sp
                            )
                        }
                    }
                }

                // 3. Media, Links & Docs Card
                item {
                    Surface(
                        color = cardWhite,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenMediaLinks() },
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Media, links, and docs",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = textPrimary
                            )
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // 4. Members Section (Up to 6 members preview + View all members with Search icon)
                item {
                    Surface(
                        color = cardWhite,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Column {
                            // Section Header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${members.size} members",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                            }

                            HorizontalDivider(color = Color(0xFFF1F5F9))

                            if (canAddMembers) {
                                // Add Member Row
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onAddMemberClick() }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(primaryTeal),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = "Add Member",
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Text(
                                        text = "Add member",
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = primaryTeal
                                    )
                                }

                                HorizontalDivider(color = Color(0xFFF1F5F9))
                            }

                            // Render first 6 members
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
                                HorizontalDivider(color = Color(0xFFF8FAFC))
                            }

                            // View All Members row with integrated Search Icon
                            if (members.size > 6) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            searchQuery = ""
                                            isSearchSheetOpen = true
                                        }
                                        .background(Color(0xFFF8FAFC))
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFFE2E8F0)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Search,
                                                contentDescription = "Search Members",
                                                tint = primaryTeal,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(12.dp))

                                        Column {
                                            Text(
                                                text = "View all members",
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = primaryTeal
                                            )
                                            Text(
                                                text = "Search and view all ${members.size} members",
                                                fontSize = 11.5.sp,
                                                color = textSecondary
                                            )
                                        }
                                    }

                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 5. Chat Notifications & Group Settings Buttons
                item {
                    Spacer(modifier = Modifier.height(2.dp))

                    Surface(
                        color = cardWhite,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenGroupNotifications() },
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isMuted) Color(0xFFFFFBEB) else Color(0xFFF1F5F9))
                                        .border(1.dp, borderLight, RoundedCornerShape(12.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isMuted) Icons.Default.NotificationsOff else Icons.Default.Notifications,
                                        contentDescription = "Chat Notifications",
                                        tint = if (isMuted) Color(0xFFD97706) else textPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Column {
                                    Text(
                                        text = "Mute notifications",
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    )
                                    Text(
                                        text = if (isMuted) "Muted • Manage group notifications" else "Manage group alerts & privacy",
                                        fontSize = 12.sp,
                                        color = if (isMuted) Color(0xFFD97706) else textSecondary
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Surface(
                        color = cardWhite,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenGroupSettings() },
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFFF1F5F9))
                                        .border(1.dp, borderLight, RoundedCornerShape(12.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Group Settings",
                                        tint = textPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Column {
                                    Text(
                                        text = "Group settings",
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    )
                                    Text(
                                        text = "Edit group permissions and admin controls",
                                        fontSize = 12.sp,
                                        color = textSecondary
                                    )
                                }
                            }

                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // 6. Danger Zone: Leave Group Button
                item {
                    Surface(
                        color = cardWhite,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showLeaveConfirmation = true },
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                contentDescription = "Leave Group",
                                tint = dangerRed,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Leave group",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = dangerRed
                            )
                        }
                    }
                }
            }
        }

        // Search All Members Bottom Sheet
        if (isSearchSheetOpen) {
            ModalBottomSheet(
                onDismissRequest = { isSearchSheetOpen = false },
                containerColor = cardWhite,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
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
                        .padding(horizontal = app.platform.client.ui.theme.LithoqMetrics.modalPaddingH)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "All Members (${members.size})",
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

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Search by name or @username...") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = textSecondary
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = primaryTeal,
                            unfocusedBorderColor = borderLight
                        )
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    val filteredMembers = members.filter {
                        it.name.contains(searchQuery, ignoreCase = true) ||
                        it.username.contains(searchQuery, ignoreCase = true)
                    }

                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(filteredMembers) { member ->
                            val removable = canManageMembers && member.role != GroupRole.OWNER && member.id != "self"
                            val canOpenProfile = member.id != "self" && onMemberProfileClick != null
                            val isMemberBlocked = isGroupMemberBlocked(member, blockedIdentifiers)
                            MemberRowItem(
                                member = member,
                                canRemove = removable,
                                canViewProfile = canOpenProfile,
                                isBlocked = isMemberBlocked,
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
                            HorizontalDivider(color = Color(0xFFF8FAFC))
                        }
                    }
                }
            }
        }

        // Leave Group Confirmation Sheet (Bottom-to-Up)
        SettingsBottomSheet(
            isOpen = showLeaveConfirmation,
            onDismiss = { showLeaveConfirmation = false },
            title = "Leave group?",
            subtitle = "\"$groupName\"",
            icon = Icons.AutoMirrored.Filled.ExitToApp,
            iconTint = dangerRed,
            iconBgColor = Color(0xFFFEF2F2)
        ) {
            Text(
                text = "Are you sure you want to leave \"$groupName\"? You will stop receiving messages.",
                fontSize = 13.5.sp,
                color = Color(0xFF64748B),
                lineHeight = 19.sp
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
            title = "Group Icon Ready",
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
                iconBgColor = Color(0xFFFEF2F2)
            ) {
                Text(
                    text = "Removing this member advances the TreeKEM epoch so future messages cannot be read by them.",
                    fontSize = 13.sp,
                    color = textSecondary,
                    lineHeight = 18.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF8FAFC))
                        .border(1.dp, borderLight, RoundedCornerShape(12.dp))
                        .clickable { rotateIconOnMemberRemove = !rotateIconOnMemberRemove }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Rotate Group Icon & Shred Old Key",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Text(
                            text = "Mint fresh E2EE group avatar key and shred the old vault blob",
                            fontSize = 11.sp,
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
        title = "Circular Group Icon",
        subtitle = "EXIF, GPS & camera metadata are removed before upload",
        icon = Icons.Default.CameraAlt,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = primaryTeal)
                }
                Column {
                    Text("Choose from Gallery", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("1:1 circle crop • 524,304 B Sphinx onion upload", fontSize = 11.5.sp, color = Color(0xFF64748B))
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
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, tint = primaryTeal)
                }
                Column {
                    Text("Take Photo", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("Scrubbed cleanly in RAM before upload", fontSize = 11.5.sp, color = Color(0xFF64748B))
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
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFFFEF2F2)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null, tint = dangerRed)
                    }
                    Column {
                        Text("Remove & Shred Group Icon", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = dangerRed)
                        Text("Destroys vault blob & clears members' icon caches", fontSize = 11.5.sp, color = Color(0xFF64748B))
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
    onClick: (() -> Unit)? = null,
    onRemoveClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(if (isBlocked) Color(0xFFF1F5F9) else member.avatarBg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = member.initials.ifBlank { member.name.take(2).uppercase() },
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = if (isBlocked) Color(0xFF64748B) else member.avatarColor
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column {
                Text(
                    text = member.name,
                    fontSize = 14.5.sp,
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

        // Subtle unhighlighted role tag + blocked chip when applicable
        val tagBorderColor = Color(0xFFCBD5E1)
        val tagBg = Color(0xFFF8FAFC)
        val tagTextColor = Color(0xFF64748B)

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isBlocked) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xFFFEF2F2),
                    border = BorderStroke(0.6.dp, Color(0xFFFECACA))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = "Blocked member",
                            tint = Color(0xFFDC2626),
                            modifier = Modifier.size(10.dp)
                        )
                        Text(
                            text = "Blocked",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFDC2626)
                        )
                    }
                }
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = tagBg,
                border = BorderStroke(1.dp, tagBorderColor)
            ) {
                Text(
                    text = when (member.role) {
                        GroupRole.OWNER -> "Owner"
                        GroupRole.ADMIN -> "Admin"
                        GroupRole.MEMBER -> "Member"
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = tagTextColor,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
            if (canRemove) {
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(
                    onClick = { (onRemoveClick ?: onClick)?.invoke() },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PersonRemove,
                        contentDescription = "Manage or remove member",
                        tint = Color(0xFFDC2626),
                        modifier = Modifier.size(16.dp)
                    )
                }
            } else if (canViewProfile) {
                Spacer(modifier = Modifier.width(6.dp))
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
        members = sampleMembers
    )
}