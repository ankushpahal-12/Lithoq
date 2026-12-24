package app.platform.client.ui.screens.profile

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.ui.screens.chat.components.AvatarScrubPreviewSheet
import app.platform.client.ui.screens.chat.components.FileTransferErrorBottomSheet
import app.platform.client.ui.screens.chat.components.QrCodeCanvas
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel = viewModel(),
    onNavigateToSettings: () -> Unit = {},
    onLogoutClick: () -> Unit = {},
    onOpenScanQr: () -> Unit = {}
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    val avatarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { picked ->
            val mime = context.contentResolver.getType(picked) ?: "image/jpeg"
            viewModel.onAvatarUriPicked(context, picked, mime)
        }
    }

    val avatarCameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        bitmap?.let { viewModel.onAvatarCameraBitmapCaptured(context, it) }
    }

    val surfaceMuted = Color(0xFFF4F7F9)
    val dividerSubtle = Color(0xFFF1F5F9)
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val emeraldActive = Color(0xFF059669)
    val crimsonRed = Color(0xFFDC2626)

    var showVisibilitySheet by remember { mutableStateOf(false) }
    var showAutoRefreshSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.loadProfile(context)
        viewModel.observePrivacyState(context)
    }

    LaunchedEffect(uiState.feedbackMessage) {
        uiState.feedbackMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearFeedbackMessage()
        }
    }

    val initials = remember(uiState.displayName, uiState.username) {
        val parts = uiState.displayName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        when {
            parts.size >= 2 -> "${parts[0].first()}${parts[1].first()}".uppercase()
            parts.size == 1 && parts[0].length >= 2 -> parts[0].take(2).uppercase()
            parts.size == 1 -> parts[0].take(1).uppercase()
            uiState.username.removePrefix("@").isNotBlank() -> uiState.username.removePrefix("@").take(2).uppercase()
            else -> "LQ"
        }
    }

    val scrollState = rememberScrollState()
    val isScrolled by remember { derivedStateOf { scrollState.value > 12 } }
    val metrics = LithoqMetrics

    val visibilityLabel = when (uiState.avatarVisibility) {
        "EVERYONE" -> "Everyone"
        "NOBODY" -> "Nobody"
        else -> "Contacts only"
    }
    val autoRefreshLabel = when (uiState.avatarRotateDays) {
        7 -> "Every 7 days"
        30 -> "Every 30 days"
        else -> "Off"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Clean Flat Top Bar (Zero card elevation or heavy border at rest)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RectangleShape,
            color = Color.White,
            shadowElevation = if (isScrolled) 2.dp else 0.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = metrics.screenPaddingH),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Profile",
                    color = textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    IconButton(onClick = { viewModel.setQrSheetVisible(true) }) {
                        Icon(
                            imageVector = Icons.Default.QrCode2,
                            contentDescription = "My QR code",
                            tint = primaryTeal
                        )
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = textSecondary
                        )
                    }
                }
            }
        }

        // Seamless Cardless Pure-White Profile Content
        Column(
            modifier = Modifier
                .weight(1f)
                .responsiveMaxWidth(metrics.maxFormWidth)
                .verticalScroll(scrollState)
                .padding(bottom = 28.dp)
        ) {
            // ── Hero Avatar & Name (Matching Contact Info & Group Info) ──
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        top = 12.dp,
                        bottom = 22.dp,
                        start = metrics.screenPaddingH,
                        end = metrics.screenPaddingH
                    )
            ) {
                Box(
                    modifier = Modifier
                        .size(metrics.profileAvatarSize + 4.dp)
                        .clickable { viewModel.openAvatarSourceSheet() },
                    contentAlignment = Alignment.Center
                ) {
                    SovereignCircularAvatar(
                        identifier = uiState.accountId.ifBlank { uiState.username },
                        initials = initials,
                        localPath = uiState.avatarLocalPath,
                        size = metrics.profileAvatarSize,
                        fontSize = metrics.clampedSp(34f),
                        isHidden = uiState.isDuressHidden,
                        fontWeight = FontWeight.Bold
                    )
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
                            contentDescription = "Edit profile photo",
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = uiState.displayName.ifBlank { "Profile" },
                    color = textPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = buildString {
                        append(uiState.username.ifBlank { "@user" })
                        uiState.createdAtDisplay?.let {
                            append(" • Joined ")
                            append(it)
                        }
                    },
                    color = textSecondary,
                    fontSize = 13.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (uiState.isDemoMode) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = tealSoft,
                        shape = CircleShape
                    ) {
                        Text(
                            text = "Demo account",
                            color = primaryTeal,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SelfProfileQuickAction(
                        icon = Icons.Default.Edit,
                        label = "Edit name",
                        iconBg = tealSoft,
                        iconTint = primaryTeal,
                        textColor = textPrimary,
                        onClick = { viewModel.openEditNameDialog() }
                    )
                    SelfProfileQuickAction(
                        icon = Icons.Default.QrCode2,
                        label = "QR code",
                        iconBg = tealSoft,
                        iconTint = primaryTeal,
                        textColor = textPrimary,
                        onClick = { viewModel.setQrSheetVisible(true) }
                    )
                    SelfProfileQuickAction(
                        icon = Icons.Default.ContentCopy,
                        label = "Copy ID",
                        iconBg = tealSoft,
                        iconTint = primaryTeal,
                        textColor = textPrimary,
                        onClick = {
                            app.platform.client.core.security.privacy.SovereignClipboardManager
                                .copySensitiveText(
                                    context = context,
                                    label = "Lithoq Account ID",
                                    text = uiState.accountId,
                                    toastMessage = "Account ID copied"
                                )
                        }
                    )
                    SelfProfileQuickAction(
                        icon = Icons.Default.Settings,
                        label = "Settings",
                        iconBg = tealSoft,
                        iconTint = primaryTeal,
                        textColor = textPrimary,
                        onClick = onNavigateToSettings
                    )
                }
            }

            HorizontalDivider(color = dividerSubtle)

            // ── Section: Account Details (Borderless rows) ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 6.dp)
            ) {
                ProfileSectionHeader(
                    title = "ACCOUNT",
                    modifier = Modifier.padding(horizontal = metrics.screenPaddingH, vertical = 4.dp)
                )

                ProfileActionRow(
                    icon = Icons.Default.Person,
                    title = uiState.displayName.ifBlank { "Set display name" },
                    subtitle = "Display name",
                    iconTint = textSecondary,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { viewModel.openEditNameDialog() }
                )

                ProfileActionRow(
                    icon = Icons.Default.AlternateEmail,
                    title = uiState.username.ifBlank { "@user" },
                    subtitle = "Username",
                    iconTint = textSecondary,
                    horizontalPadding = metrics.screenPaddingH,
                    showChevron = false,
                    onClick = {
                        app.platform.client.core.security.privacy.SovereignClipboardManager
                            .copySensitiveText(
                                context = context,
                                label = "Lithoq Username",
                                text = uiState.username,
                                toastMessage = "Username copied"
                            )
                    }
                )

                ProfileActionRow(
                    icon = Icons.Default.Badge,
                    title = uiState.accountId.ifBlank { "Not available" },
                    subtitle = "Account ID • Tap to copy",
                    iconTint = textSecondary,
                    horizontalPadding = metrics.screenPaddingH,
                    isMonospaceTitle = true,
                    trailingIcon = Icons.Default.ContentCopy,
                    onClick = {
                        app.platform.client.core.security.privacy.SovereignClipboardManager
                            .copySensitiveText(
                                context = context,
                                label = "Lithoq Account ID",
                                text = uiState.accountId,
                                toastMessage = "Account ID copied"
                            )
                    }
                )

                ProfileActionRow(
                    icon = Icons.Default.Phone,
                    title = uiState.contactNumber,
                    subtitle = "Mobile number • Tap to change",
                    iconTint = textSecondary,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { viewModel.openContactMigrationSheet(context) }
                )

                ProfileActionRow(
                    icon = Icons.Default.MarkEmailRead,
                    title = uiState.emailId,
                    subtitle = "Recovery email",
                    iconTint = textSecondary,
                    titleColor = if (uiState.emailId == "Not configured") textMuted else textPrimary,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { viewModel.openRecoveryEmailDialog() }
                )
            }

            HorizontalDivider(color = dividerSubtle)

            // ── Section: Photo Privacy (No outlined chip cards) ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 6.dp)
            ) {
                ProfileSectionHeader(
                    title = "PHOTO PRIVACY",
                    modifier = Modifier.padding(horizontal = metrics.screenPaddingH, vertical = 4.dp)
                )

                ProfileActionRow(
                    icon = Icons.Default.Visibility,
                    title = "Who can see my photo",
                    subtitle = visibilityLabel,
                    iconTint = textSecondary,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { showVisibilitySheet = true }
                )

                ProfileActionRow(
                    icon = Icons.Default.Autorenew,
                    title = "Auto-refresh photo",
                    subtitle = autoRefreshLabel,
                    iconTint = textSecondary,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { showAutoRefreshSheet = true }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.togglePrivacyShield(context, !uiState.privacyShieldMode) }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = textSecondary,
                            modifier = Modifier.size(21.dp)
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column {
                            Text(
                                text = "Privacy shield",
                                color = textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Use a softer, lower-detail profile photo",
                                color = textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                    Switch(
                        checked = uiState.privacyShieldMode,
                        onCheckedChange = { viewModel.togglePrivacyShield(context, it) }
                    )
                }

                if (!uiState.avatarLocalPath.isNullOrBlank()) {
                    ProfileActionRow(
                        icon = Icons.Default.DeleteOutline,
                        title = "Remove profile photo",
                        subtitle = "Revert to your initials",
                        iconTint = crimsonRed,
                        titleColor = crimsonRed,
                        showChevron = false,
                        horizontalPadding = metrics.screenPaddingH,
                        onClick = {
                            if (!uiState.isSaving && !uiState.isUploadingAvatar) {
                                viewModel.removeAndShredUserAvatar(context)
                            }
                        }
                    )
                }
            }

            HorizontalDivider(color = dividerSubtle)

            // ── Section: Privacy & Discovery (@username Chat PIN + Phone Opt-In) ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 6.dp)
            ) {
                ProfileSectionHeader(
                    title = "PRIVACY & DISCOVERY",
                    modifier = Modifier.padding(horizontal = metrics.screenPaddingH, vertical = 4.dp)
                )

                ProfileActionRow(
                    icon = if (uiState.chatPinSet) Icons.Default.Lock else Icons.Default.LockOpen,
                    title = if (uiState.chatPinSet) "Change Chat PIN" else "Set a 4-digit Chat PIN",
                    subtitle = when {
                        !uiState.chatPinSet -> "Required so people can chat via @username or QR"
                        uiState.chatPinRequired -> "4-digit PIN required for @username & QR requests"
                        else -> "PIN saved • currently open to @username requests"
                    },
                    iconTint = if (uiState.chatPinSet) emeraldActive else primaryTeal,
                    titleColor = if (!uiState.chatPinSet) primaryTeal else textPrimary,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { viewModel.openChatPinSheet() }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (!uiState.isUpdatingDiscovery) {
                                viewModel.togglePhoneDiscovery(context, !uiState.phoneDiscoveryEnabled)
                            }
                        }
                        .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PersonSearch,
                            contentDescription = null,
                            tint = textSecondary,
                            modifier = Modifier.size(21.dp)
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Column {
                            Text(
                                text = "Find me by phone number",
                                color = textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = if (uiState.phoneDiscoveryEnabled) {
                                    "Contacts with your number can discover you"
                                } else {
                                    "Off — your mobile number stays completely hidden"
                                },
                                color = textSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                    Switch(
                        checked = uiState.phoneDiscoveryEnabled,
                        enabled = !uiState.isUpdatingDiscovery,
                        onCheckedChange = { viewModel.togglePhoneDiscovery(context, it) }
                    )
                }
            }

            HorizontalDivider(color = dividerSubtle)

            // ── Section: Session & App ──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
            ) {
                ProfileActionRow(
                    icon = Icons.Default.Settings,
                    title = "Settings",
                    subtitle = "Linked devices, privacy, and security",
                    iconTint = textSecondary,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = onNavigateToSettings
                )

                ProfileActionRow(
                    icon = Icons.AutoMirrored.Filled.Logout,
                    title = "Log out",
                    subtitle = "Sign out on this phone",
                    iconTint = crimsonRed,
                    titleColor = crimsonRed,
                    showChevron = false,
                    horizontalPadding = metrics.screenPaddingH,
                    onClick = { viewModel.logout(context, onLogoutClick) }
                )
            }
        }
    }

    // ── Photo Visibility Selector Bottom Sheet ──
    SettingsBottomSheet(
        isOpen = showVisibilitySheet,
        onDismiss = { showVisibilitySheet = false },
        title = "Who can see my photo",
        subtitle = "Choose who can view your profile photo",
        icon = Icons.Default.Visibility,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        val visibilityOptions = listOf(
            Triple("CONTACTS_ONLY", "Contacts only", "Only people saved in your contacts can see your photo"),
            Triple("EVERYONE", "Everyone", "Anyone on Lithoq can see your photo"),
            Triple("NOBODY", "Nobody", "Your profile shows initials instead of a photo")
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            visibilityOptions.forEach { (key, label, caption) ->
                val selected = uiState.avatarVisibility == key
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) tealSoft else Color.Transparent)
                        .clickable {
                            showVisibilitySheet = false
                            viewModel.updateAvatarVisibility(context, key)
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = label,
                            color = if (selected) primaryTeal else textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = caption,
                            color = textSecondary,
                            fontSize = 12.sp
                        )
                    }
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Selected",
                            tint = primaryTeal,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }

    // ── Photo Auto-Refresh Selector Bottom Sheet ──
    SettingsBottomSheet(
        isOpen = showAutoRefreshSheet,
        onDismiss = { showAutoRefreshSheet = false },
        title = "Auto-refresh photo",
        subtitle = "Periodically rotate your encrypted photo key",
        icon = Icons.Default.Autorenew,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        val refreshOptions = listOf(
            0 to "Off",
            7 to "Every 7 days",
            30 to "Every 30 days"
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            refreshOptions.forEach { (days, label) ->
                val selected = uiState.avatarRotateDays == days
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) tealSoft else Color.Transparent)
                        .clickable {
                            showAutoRefreshSheet = false
                            viewModel.updateAvatarRotateDays(context, days)
                        }
                        .padding(horizontal = 12.dp, vertical = 13.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = label,
                        color = if (selected) primaryTeal else textPrimary,
                        fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Selected",
                            tint = primaryTeal,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // 1. EDIT DISPLAY NAME SHEET
    // =========================================================================
    SettingsBottomSheet(
        isOpen = uiState.isEditNameDialogOpen,
        onDismiss = { viewModel.closeEditNameDialog() },
        title = "Edit display name",
        subtitle = "Shown to your contacts in chats",
        icon = Icons.Default.Edit,
        isDismissBlocked = uiState.isSaving
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(surfaceMuted)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (uiState.tempDisplayName.isEmpty()) {
                Text(
                    text = "Enter display name",
                    color = textMuted,
                    fontSize = 15.sp
                )
            }
            BasicTextField(
                value = uiState.tempDisplayName,
                onValueChange = { viewModel.onTempDisplayNameChange(it) },
                singleLine = true,
                cursorBrush = SolidColor(primaryTeal),
                textStyle = TextStyle(color = textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                modifier = Modifier.fillMaxWidth()
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.closeEditNameDialog() },
                enabled = !uiState.isSaving,
                modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Cancel", color = textSecondary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = { viewModel.saveDisplayName(context) },
                enabled = !uiState.isSaving,
                modifier = Modifier.weight(1f).heightIn(min = LithoqMetrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                Text(
                    text = if (uiState.isSaving) "Saving..." else "Save",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }

    // =========================================================================
    // 2. PIN-GATED MOBILE NUMBER CHANGE & AUTO SIM-BIND ISOLATED GATE
    // =========================================================================
    if (uiState.showContactMigrationSheet) {
        val isIsolatedGate = !uiState.contactMigrationPermitToken.isNullOrBlank() &&
            uiState.contactMigrationStep != ContactMigrationStep.PIN_VERIFY
        val gateExpiresAtMs by app.platform.client.core.security.sim.SimBindingManager.numberChangeExpiresAtMs.collectAsState()
        var gateRemainingSec by remember(gateExpiresAtMs, isIsolatedGate) {
            mutableLongStateOf(((gateExpiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L))
        }
        LaunchedEffect(gateExpiresAtMs, isIsolatedGate) {
            if (isIsolatedGate && gateExpiresAtMs > 0L) {
                while (true) {
                    val left = ((gateExpiresAtMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
                    gateRemainingSec = left
                    if (left <= 0L) break
                    kotlinx.coroutines.delay(1000L)
                }
            }
        }
        val sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { target -> target != SheetValue.Hidden || !isIsolatedGate }
        )

        ModalBottomSheet(
            onDismissRequest = { if (!isIsolatedGate) viewModel.closeContactMigrationSheet(context) },
            sheetState = sheetState,
            sheetGesturesEnabled = !isIsolatedGate,
            properties = ModalBottomSheetProperties(
                shouldDismissOnBackPress = !isIsolatedGate,
                shouldDismissOnClickOutside = !isIsolatedGate
            ),
            containerColor = Color.White,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(top = 10.dp, bottom = 2.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0xFFCBD5E1))
                )
            }
        ) {
            app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
            BackHandler(enabled = isIsolatedGate) {}
            val sheetMetrics = LithoqMetrics
            Column(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .responsiveMaxWidth(sheetMetrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = sheetMetrics.modalPaddingH)
                    .padding(top = 6.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when (uiState.contactMigrationStep) {
                                ContactMigrationStep.PIN_VERIFY -> "Confirm identity"
                                ContactMigrationStep.NEW_NUMBER_INPUT -> "Change mobile number"
                                ContactMigrationStep.OTP_VERIFY -> "Verify new number"
                            },
                            color = textPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when (uiState.contactMigrationStep) {
                                ContactMigrationStep.PIN_VERIFY ->
                                    "Enter your 8-digit Sovereign PIN while your current SIM is in this phone."
                                ContactMigrationStep.NEW_NUMBER_INPUT ->
                                    "Isolated Verification Gate: Chats & APIs are locked. Swap in your new SIM now if needed."
                                ContactMigrationStep.OTP_VERIFY ->
                                    "Enter the 6-digit SMS code sent to ${uiState.contactMigrationMaskedTarget.ifBlank { uiState.tempNewContactInput }}"
                            },
                            color = textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                    }

                    if (!isIsolatedGate) {
                        IconButton(
                            onClick = { viewModel.closeContactMigrationSheet(context) },
                            enabled = !uiState.isContactMigrating,
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(surfaceMuted)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                if (isIsolatedGate) {
                    val mins = gateRemainingSec / 60L
                    val secs = gateRemainingSec % 60L
                    val timeLabel = "%02d:%02d".format(mins, secs)
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFFFFBEB),
                        border = BorderStroke(1.dp, Color(0xFFFDE68A))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = Color(0xFFD97706),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "All chats & APIs are locked ($timeLabel remaining). Cancelling or timing out signs out immediately.",
                                color = Color(0xFF92400E),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                AnimatedContent(
                    targetState = uiState.contactMigrationStep,
                    transitionSpec = {
                        LithoqMotion.sharedAxisX(isForward = targetState.ordinal >= initialState.ordinal)
                    },
                    label = "ContactMigrationStep"
                ) { step ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        when (step) {
                            ContactMigrationStep.PIN_VERIFY -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "8-DIGIT SOVEREIGN PIN",
                                        color = textSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(surfaceMuted)
                                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Lock,
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Box(modifier = Modifier.weight(1f)) {
                                            if (uiState.tempMigrationPinInput.isEmpty()) {
                                                Text(
                                                    text = "Enter Sovereign PIN",
                                                    color = textMuted,
                                                    fontSize = 14.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            BasicTextField(
                                                value = uiState.tempMigrationPinInput,
                                                onValueChange = { viewModel.onMigrationPinChange(it) },
                                                singleLine = true,
                                                visualTransformation = if (uiState.isMigrationPinVisible) {
                                                    VisualTransformation.None
                                                } else {
                                                    PasswordVisualTransformation()
                                                },
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                                cursorBrush = SolidColor(primaryTeal),
                                                textStyle = TextStyle(
                                                    color = textPrimary,
                                                    fontSize = 15.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    letterSpacing = if (uiState.tempMigrationPinInput.isNotEmpty()) 3.sp else 0.sp
                                                ),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                        IconButton(onClick = { viewModel.toggleMigrationPinVisibility() }) {
                                            Icon(
                                                imageVector = if (uiState.isMigrationPinVisible) {
                                                    Icons.Default.VisibilityOff
                                                } else {
                                                    Icons.Default.Visibility
                                                },
                                                contentDescription = "Toggle PIN",
                                                tint = textSecondary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }

                                if (!uiState.contactMigrationError.isNullOrBlank()) {
                                    Text(
                                        text = uiState.contactMigrationError!!,
                                        color = crimsonRed,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                Button(
                                    onClick = { viewModel.verifyMigrationPin(context) },
                                    enabled = !uiState.isContactMigrating && uiState.tempMigrationPinInput.length >= 6,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                ) {
                                    if (uiState.isContactMigrating) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Text(
                                            text = "Verify PIN & continue",
                                            color = Color.White,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            ContactMigrationStep.NEW_NUMBER_INPUT -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "NEW MOBILE NUMBER",
                                        color = textSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(surfaceMuted)
                                            .padding(horizontal = 14.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Phone,
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Box(modifier = Modifier.weight(1f)) {
                                            if (uiState.tempNewContactInput.isEmpty()) {
                                                Text(
                                                    text = "+91 98765 43210",
                                                    color = textMuted,
                                                    fontSize = 14.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            BasicTextField(
                                                value = uiState.tempNewContactInput,
                                                onValueChange = { viewModel.onTempNewContactChange(it) },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                                                cursorBrush = SolidColor(primaryTeal),
                                                textStyle = TextStyle(color = textPrimary, fontSize = 14.5.sp),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }

                                if (!uiState.contactMigrationError.isNullOrBlank()) {
                                    Text(
                                        text = uiState.contactMigrationError!!,
                                        color = crimsonRed,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                Button(
                                    onClick = { viewModel.verifyContactMigrationViaSna(context) },
                                    enabled = !uiState.isContactMigrating && uiState.tempNewContactInput.isNotBlank(),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                ) {
                                    if (uiState.isContactMigrating) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.SimCard,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Spacer(modifier = Modifier.width(7.dp))
                                        Text(
                                            text = "Verify via Cellular & Auto-Bind SIM",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                Button(
                                    onClick = { viewModel.sendContactMigrationOtp(context) },
                                    enabled = !uiState.isContactMigrating,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 46.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = surfaceMuted,
                                        contentColor = primaryTeal
                                    ),
                                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
                                ) {
                                    Text(
                                        text = "Send 6-digit SMS code (Fallback)",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }

                            ContactMigrationStep.OTP_VERIFY -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "VERIFICATION CODE",
                                            color = textSecondary,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp
                                        )
                                        Text(
                                            text = "${uiState.tempContactOtpInput.length}/6",
                                            color = if (uiState.tempContactOtpInput.length == 6) emeraldActive else textMuted,
                                            fontSize = 11.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(surfaceMuted)
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (uiState.tempContactOtpInput.isEmpty()) {
                                            Text(
                                                text = if (uiState.isDemoMode) "Enter 123456" else "Enter 6-digit code",
                                                color = textMuted,
                                                fontSize = 14.sp
                                            )
                                        }
                                        BasicTextField(
                                            value = uiState.tempContactOtpInput,
                                            onValueChange = { viewModel.onTempContactOtpChange(it) },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                            cursorBrush = SolidColor(primaryTeal),
                                            textStyle = TextStyle(
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 16.sp,
                                                letterSpacing = if (uiState.tempContactOtpInput.isNotEmpty()) 4.sp else 0.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = textPrimary
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }

                                if (!uiState.contactMigrationError.isNullOrBlank()) {
                                    Text(
                                        text = uiState.contactMigrationError!!,
                                        color = crimsonRed,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                Button(
                                    onClick = { viewModel.confirmContactMigration(context) },
                                    enabled = !uiState.isContactMigrating && uiState.tempContactOtpInput.length == 6,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                ) {
                                    if (uiState.isContactMigrating) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Text(
                                            text = "Verify & bind SIM",
                                            color = Color.White,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                TextButton(
                                    onClick = { viewModel.resetContactMigrationToInput() },
                                    enabled = !uiState.isContactMigrating,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "Use a different mobile number",
                                        color = textSecondary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }
                }

                if (isIsolatedGate) {
                    OutlinedButton(
                        onClick = { viewModel.closeContactMigrationSheet(context) },
                        enabled = !uiState.isContactMigrating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, crimsonRed.copy(alpha = 0.45f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = crimsonRed)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Logout,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Cancel & Sign Out",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    // =========================================================================
    // 3. RECOVERY EMAIL SHEET
    // =========================================================================
    SettingsBottomSheet(
        isOpen = uiState.showRecoveryEmailDialog,
        onDismiss = { viewModel.closeRecoveryEmailDialog() },
        title = if (uiState.recoveryEmailOtpSent) "Verify recovery email" else "Recovery email",
        subtitle = if (uiState.recoveryEmailOtpSent) {
            "Enter the 6-digit code sent to ${uiState.tempEmailInput}"
        } else {
            "Used to verify your account if you lose access to this phone"
        },
        icon = Icons.Default.Email,
        isDismissBlocked = uiState.isSaving
    ) {
        if (!uiState.recoveryEmailOtpSent) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surfaceMuted)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (uiState.tempEmailInput.isEmpty()) {
                    Text(
                        text = "name@example.com",
                        color = textMuted,
                        fontSize = 14.5.sp
                    )
                }
                BasicTextField(
                    value = uiState.tempEmailInput,
                    onValueChange = { viewModel.onTempEmailChange(it) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    cursorBrush = SolidColor(primaryTeal),
                    textStyle = TextStyle(color = textPrimary, fontSize = 15.sp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (uiState.emailId != "Not configured") {
                TextButton(
                    onClick = { viewModel.removeRecoveryEmail(context) },
                    colors = ButtonDefaults.textButtonColors(contentColor = crimsonRed)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Remove recovery email", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(surfaceMuted)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (uiState.tempOtpInput.isEmpty()) {
                    Text(
                        text = if (uiState.isDemoMode) "Enter 123456" else "Enter 6-digit code",
                        color = textMuted,
                        fontSize = 14.5.sp
                    )
                }
                BasicTextField(
                    value = uiState.tempOtpInput,
                    onValueChange = { viewModel.onTempOtpChange(it) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    cursorBrush = SolidColor(primaryTeal),
                    textStyle = TextStyle(color = textPrimary, fontSize = 15.sp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.closeRecoveryEmailDialog() },
                enabled = !uiState.isSaving,
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Cancel", color = textSecondary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = {
                    if (!uiState.recoveryEmailOtpSent) {
                        viewModel.sendRecoveryEmailOtp(context)
                    } else {
                        viewModel.confirmRecoveryEmail(context)
                    }
                },
                enabled = !uiState.isSaving,
                modifier = Modifier.weight(1.2f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                Text(
                    text = if (!uiState.recoveryEmailOtpSent) "Send code" else "Verify",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }

    // =========================================================================
    // 4. MY QR CODE SHEET
    // =========================================================================
    val qrToken = uiState.qrInviteToken?.takeIf { it.isNotBlank() }
    val qrPayload = qrToken?.let { "LQQR1:$it" } ?: "LQQR1:PENDING:${uiState.accountId}"
    var revealMyChatPin by remember(uiState.showQrSheet) { mutableStateOf(false) }

    SettingsBottomSheet(
        isOpen = uiState.showQrSheet,
        onDismiss = { viewModel.setQrSheetVisible(false) },
        title = "My QR code",
        subtitle = uiState.username,
        icon = Icons.Default.QrCode2,
        isDismissBlocked = uiState.isResettingQr
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color.White,
                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                modifier = Modifier.padding(top = 4.dp)
            ) {
                Box(
                    modifier = Modifier.padding(16.dp),
                    contentAlignment = Alignment.TopEnd
                ) {
                    QrCodeCanvas(
                        payload = qrPayload,
                        modifier = Modifier
                            .padding(6.dp)
                            .size(180.dp),
                        darkColor = textPrimary,
                        lightColor = Color.White
                    )
                    if (qrToken != null) {
                        IconButton(
                            onClick = {
                                app.platform.client.core.security.privacy.SovereignClipboardManager
                                    .copySensitiveText(
                                        context = context,
                                        label = "Lithoq QR Invite",
                                        text = qrPayload,
                                        toastMessage = "QR invite copied"
                                    )
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy QR invite",
                                tint = textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            Text(
                text = uiState.displayName.ifBlank { uiState.username },
                color = textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Scan this code to chat via ${uiState.username} without sharing phone numbers",
                color = textSecondary,
                fontSize = 12.5.sp,
                textAlign = TextAlign.Center
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (!uiState.chatPinSet) tealSoft else surfaceMuted,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (uiState.chatPinSet) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = null,
                            tint = if (uiState.chatPinSet) emeraldActive else primaryTeal,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            val pinPreview = uiState.localChatPinPreview
                            Text(
                                text = when {
                                    !uiState.chatPinSet -> "No Chat PIN set yet"
                                    !uiState.chatPinRequired -> "Chat PIN not required"
                                    revealMyChatPin && !pinPreview.isNullOrBlank() -> "Chat PIN: $pinPreview"
                                    else -> "Chat PIN: ••••"
                                },
                                color = textPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = when {
                                    !uiState.chatPinSet -> "Set a 4-digit PIN to accept QR & @username chats"
                                    pinPreview.isNullOrBlank() && uiState.chatPinRequired -> "Active for incoming requests"
                                    else -> "Required for new QR & @username requests"
                                },
                                color = textSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (uiState.chatPinSet && uiState.chatPinRequired && !uiState.localChatPinPreview.isNullOrBlank()) {
                            IconButton(
                                onClick = { revealMyChatPin = !revealMyChatPin },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = if (revealMyChatPin) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (revealMyChatPin) "Hide PIN" else "Show PIN",
                                    tint = textSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                        TextButton(
                            onClick = { viewModel.openChatPinSheet() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (uiState.chatPinSet) "Change" else "Set PIN",
                                color = primaryTeal,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "Auto-reset QR code",
                    color = textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val schedules = listOf(0 to "Until reset", 24 to "24 hours", 168 to "7 days")
                    schedules.forEach { (hours, label) ->
                        val selected = uiState.qrAutoExpireHours == hours
                        Surface(
                            onClick = {
                                if (!uiState.isResettingQr && !selected) {
                                    viewModel.resetQrInvite(context, resetToken = false, autoExpireHours = hours)
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) tealSoft else surfaceMuted,
                            border = if (selected) BorderStroke(1.dp, primaryTeal) else null,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = label,
                                color = if (selected) primaryTeal else textSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        viewModel.setQrSheetVisible(false)
                        onOpenScanQr()
                    },
                    enabled = !uiState.isResettingQr,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Scan QR", color = primaryTeal, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { viewModel.resetQrInvite(context, resetToken = true) },
                    enabled = !uiState.isResettingQr,
                    modifier = Modifier.weight(1.25f).height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    if (uiState.isResettingQr) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = Color.White,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Reset QR code", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    // =========================================================================
    // 5. PROFILE PHOTO SOURCE SHEET & PREVIEW
    // =========================================================================
    SettingsBottomSheet(
        isOpen = uiState.showAvatarSourceSheet,
        onDismiss = { viewModel.dismissAvatarSourceSheet() },
        title = "Profile photo",
        subtitle = "Location and camera details are removed automatically",
        icon = Icons.Default.AccountCircle,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ProfileActionRow(
                icon = Icons.Default.PhotoLibrary,
                title = "Choose from gallery",
                subtitle = "Pick an existing photo",
                iconTint = primaryTeal,
                horizontalPadding = 6.dp,
                showChevron = false,
                onClick = {
                    viewModel.dismissAvatarSourceSheet()
                    avatarPickerLauncher.launch("image/*")
                }
            )
            ProfileActionRow(
                icon = Icons.Default.CameraAlt,
                title = "Take photo",
                subtitle = "Capture a new profile photo",
                iconTint = primaryTeal,
                horizontalPadding = 6.dp,
                showChevron = false,
                onClick = {
                    viewModel.dismissAvatarSourceSheet()
                    avatarCameraLauncher.launch(null)
                }
            )
            if (!uiState.avatarLocalPath.isNullOrBlank()) {
                ProfileActionRow(
                    icon = Icons.Default.DeleteForever,
                    title = "Remove photo",
                    subtitle = "Revert to your initials",
                    iconTint = crimsonRed,
                    titleColor = crimsonRed,
                    horizontalPadding = 6.dp,
                    showChevron = false,
                    onClick = { viewModel.removeAndShredUserAvatar(context) }
                )
            }
        }
    }

    AvatarScrubPreviewSheet(
        isOpen = uiState.showAvatarPreviewSheet,
        title = "Profile photo",
        cleanBytes = uiState.pendingAvatarCleanBytes,
        outputMimeType = uiState.pendingAvatarMimeType,
        privacyShieldMode = uiState.privacyShieldMode,
        rotateDays = uiState.avatarRotateDays,
        onRotateDaysChange = { viewModel.setRotateDaysSelection(it) },
        isUploading = uiState.isUploadingAvatar,
        onDismiss = { viewModel.dismissAvatarPreview() },
        onConfirmUpload = { viewModel.confirmAvatarUpload(context) },
        privacyShieldToggle = uiState.privacyShieldMode,
        onTogglePrivacyShield = { viewModel.togglePrivacyShield(context, it) }
    )

    app.platform.client.ui.screens.chat.components.ChatPinSetupBottomSheet(
        isOpen = uiState.showChatPinSheet,
        isAlreadySet = uiState.chatPinSet,
        isSaving = uiState.isSavingChatPin,
        errorMessage = uiState.chatPinError,
        resetToStep1Signal = uiState.chatPinResetToStep1Signal,
        onDismiss = { viewModel.dismissChatPinSheet() },
        onSubmit = { oldPin, newPin -> viewModel.submitChatPin(context, oldPin, newPin) }
    )

    FileTransferErrorBottomSheet(
        error = uiState.avatarUiError,
        onDismiss = { viewModel.dismissAvatarError() },
        onPrimaryAction = { err ->
            val reason = err.reason
            if (reason == FileTransferFailureReason.FILE_TOO_LARGE ||
                reason == FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA ||
                reason == FileTransferFailureReason.EMPTY_OR_UNREADABLE
            ) {
                viewModel.dismissAvatarError()
                avatarPickerLauncher.launch("image/*")
            } else {
                viewModel.retryAvatarAction(context)
            }
        }
    )
}

@Composable
private fun SelfProfileQuickAction(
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
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = textColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun ProfileSectionHeader(
    title: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = title,
        color = Color(0xFF64748B),
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = modifier
    )
}

@Composable
private fun ProfileActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    iconTint: Color,
    horizontalPadding: Dp,
    titleColor: Color = Color(0xFF0F172A),
    showChevron: Boolean = true,
    isMonospaceTitle: Boolean = false,
    trailingIcon: ImageVector? = null,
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

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = titleColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = if (isMonospaceTitle) FontFamily.Monospace else FontFamily.Default,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    color = Color(0xFF64748B),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = Color(0xFF1E758C),
                modifier = Modifier.size(18.dp)
            )
        } else if (showChevron) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = Color(0xFF94A3B8),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Preview(name = "Profile Screen", showSystemUi = true)
@Composable
fun ProfileScreenPreview() {
    ProfileScreen()
}
