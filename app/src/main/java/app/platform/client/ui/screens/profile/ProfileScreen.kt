package app.platform.client.ui.screens.profile

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.ui.screens.chat.components.AvatarScrubPreviewSheet
import app.platform.client.ui.screens.chat.components.FileTransferErrorBottomSheet
import app.platform.client.ui.screens.chat.components.QrCodeCanvas
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.chat.getSovereignGradient
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Real Sovereign Profile Tab.
 *
 * Focuses exclusively on genuine account identity & contact lifecycle:
 * - Zero hardcoded mock defaults or fake cover/preview placeholders
 * - Edge-to-edge zero-radius white top strip + Settings & QR triggers
 * - Editable Display Name, Sovereign Account ID + QR share, Recovery Email,
 *   and 2-step OTP Contact Number/Email Migration
 * - Direct routing to the dedicated SettingsScreen (which houses Linked Devices)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel = viewModel(),
    onNavigateToSettings: () -> Unit = {},
    onLogoutClick: () -> Unit = {}
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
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

    val bgScreen = Color(0xFFF8FAFC)
    val cardWhite = Color(0xFFFFFFFF)
    val fieldBg = Color(0xFFFAFAFA)
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val crimsonRed = Color(0xFFDC2626)

    LaunchedEffect(Unit) {
        viewModel.loadProfile(context)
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

    val metrics = LithoqMetrics

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgScreen),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ── 1. Edge-to-Edge White Sticky Top Strip (Zero Border Radius) ──
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RectangleShape,
            color = cardWhite,
            shadowElevation = 2.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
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
                        fontSize = metrics.clampedSp(19f),
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.3).sp
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(onClick = { viewModel.setQrSheetVisible(true) }) {
                            Icon(
                                imageVector = Icons.Default.QrCode2,
                                contentDescription = "My Identity QR",
                                tint = primaryTeal
                            )
                        }
                        IconButton(onClick = onNavigateToSettings) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Settings",
                                tint = textPrimary
                            )
                        }
                    }
                }
                HorizontalDivider(thickness = 1.dp, color = borderLight)
            }
        }

        // ── 2. Scrollable Real Identity Content ──
        Column(
            modifier = Modifier
                .weight(1f)
                .responsiveMaxWidth(metrics.maxFormWidth)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.screenPaddingH, vertical = metrics.sectionSpacing),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Identity Hero Card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = cardWhite,
                border = BorderStroke(1.dp, borderLight)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // Circular E2EE Avatar with Camera Badge (U2 — no cover banner)
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clickable { viewModel.openAvatarSourceSheet() },
                            contentAlignment = Alignment.Center
                        ) {
                            SovereignCircularAvatar(
                                identifier = uiState.accountId.ifBlank { uiState.username },
                                initials = initials,
                                localPath = uiState.avatarLocalPath,
                                size = 60.dp,
                                fontSize = 20.sp,
                                isHidden = uiState.isDuressHidden,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(primaryTeal)
                                    .border(2.dp, Color.White, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CameraAlt,
                                    contentDescription = "Edit circular profile photo",
                                    tint = Color.White,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = uiState.displayName.ifBlank { "Loading..." },
                                    color = textPrimary,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    color = if (uiState.isDemoMode) tealSoft else emeraldBg,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = if (uiState.isDemoMode) "TEST" else uiState.accountStatus,
                                        color = if (uiState.isDemoMode) primaryTeal else emeraldActive,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            Text(
                                text = buildString {
                                    append(uiState.username.ifBlank { "@user" })
                                    uiState.createdAtDisplay?.let {
                                        append(" • Joined ")
                                        append(it)
                                    }
                                },
                                color = textSecondary,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(
                            onClick = { viewModel.openEditNameDialog() },
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFF1F5F9))
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit Display Name",
                                tint = primaryTeal,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }

                    // Sovereign Account ID Strip
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                if (uiState.accountId.isNotBlank()) {
                                    clipboardManager.setText(AnnotatedString(uiState.accountId))
                                    Toast.makeText(context, "Account ID copied", Toast.LENGTH_SHORT).show()
                                }
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFF8FAFC),
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "SOVEREIGN ACCOUNT ID",
                                    color = textMuted,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.7.sp
                                )
                                Text(
                                    text = uiState.accountId.ifBlank { "Not available" },
                                    color = textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }

                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy Account ID",
                                tint = primaryTeal,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }

            // Section: Avatar Privacy (Circular Photo E2EE Controls)
            ProfileSectionHeader("AVATAR PRIVACY")

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = cardWhite,
                border = BorderStroke(1.dp, borderLight)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Who can receive your encrypted photo",
                            color = textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                "CONTACTS_ONLY" to "Contacts",
                                "EVERYONE" to "Everyone",
                                "NOBODY" to "Nobody"
                            ).forEach { (visKey, label) ->
                                val selected = uiState.avatarVisibility == visKey
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.updateAvatarVisibility(context, visKey) },
                                    label = {
                                        Text(
                                            text = label,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = primaryTeal,
                                        selectedLabelColor = Color.White,
                                        containerColor = fieldBg,
                                        labelColor = textSecondary
                                    )
                                )
                            }
                        }
                        Text(
                            text = when (uiState.avatarVisibility) {
                                "EVERYONE" -> "Blob ID discoverable, decryption key shared only inside E2EE chats."
                                "NOBODY" -> "Hidden for all peers with zero server pointer."
                                else -> "Zero server pointer on :8081; keys shared only with verified contacts."
                            },
                            color = textSecondary,
                            fontSize = 11.sp
                        )
                    }

                    RowDivider(borderLight)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.togglePrivacyShield(context, !uiState.privacyShieldMode) }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Privacy Shield (Low-Detail 320px)",
                                color = textPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Softens detail on next photo pick; EXIF/GPS always removed",
                                color = textSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = uiState.privacyShieldMode,
                            onCheckedChange = { viewModel.togglePrivacyShield(context, it) }
                        )
                    }

                    RowDivider(borderLight)

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Auto-Rotate & Crypto-Shred Old Photo",
                            color = textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(
                                0 to "Off",
                                7 to "Weekly (7d)",
                                30 to "Monthly (30d)"
                            ).forEach { (days, label) ->
                                val selected = uiState.avatarRotateDays == days
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.updateAvatarRotateDays(context, days) },
                                    label = {
                                        Text(
                                            text = label,
                                            fontSize = 11.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = primaryTeal,
                                        selectedLabelColor = Color.White,
                                        containerColor = fieldBg,
                                        labelColor = textSecondary
                                    )
                                )
                            }
                        }
                    }

                    if (!uiState.avatarLocalPath.isNullOrBlank()) {
                        RowDivider(borderLight)
                        OutlinedButton(
                            onClick = { viewModel.removeAndShredUserAvatar(context) },
                            enabled = !uiState.isSaving && !uiState.isUploadingAvatar,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, crimsonRed.copy(alpha = 0.35f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = crimsonRed)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Remove & Shred Photo",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Section: Account & Contacts
            ProfileSectionHeader("ACCOUNT & CONTACTS")

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = cardWhite,
                border = BorderStroke(1.dp, borderLight)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                ) {
                    ProfileDetailRow(
                        label = "Display Name",
                        value = uiState.displayName.ifBlank { "Not set" },
                        actionLabel = "Edit",
                        actionColor = primaryTeal,
                        onActionClick = { viewModel.openEditNameDialog() }
                    )

                    RowDivider(borderLight)

                    ProfileDetailRow(
                        label = "Username",
                        value = uiState.username.ifBlank { "Not set" }
                    )

                    RowDivider(borderLight)

                    ProfileDetailRow(
                        label = if (uiState.contactType.equals("EMAIL", ignoreCase = true)) {
                            "Primary Email"
                        } else {
                            "Primary Contact"
                        },
                        value = uiState.contactNumber,
                        actionLabel = "Change",
                        actionColor = primaryTeal,
                        onActionClick = { viewModel.openContactMigrationSheet() }
                    )

                    RowDivider(borderLight)

                    ProfileDetailRow(
                        label = "Recovery Email",
                        value = uiState.emailId,
                        valueColor = if (uiState.emailId == "Not configured") textMuted else textPrimary,
                        actionLabel = if (uiState.emailId == "Not configured") "Add" else "Edit",
                        actionColor = primaryTeal,
                        onActionClick = { viewModel.openRecoveryEmailDialog() }
                    )
                }
            }

            // Section: Preferences & Settings
            ProfileSectionHeader("ACCOUNT TOOLS")

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = cardWhite,
                border = BorderStroke(1.dp, borderLight)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                ) {
                    ProfileActionRow(
                        icon = Icons.Default.QrCode2,
                        title = "Identity QR Code",
                        subtitle = "Share your Account ID for verified encrypted chats",
                        iconTint = primaryTeal,
                        iconBg = tealSoft,
                        onClick = { viewModel.setQrSheetVisible(true) }
                    )

                    RowDivider(borderLight)

                    ProfileActionRow(
                        icon = Icons.Default.Settings,
                        title = "Settings",
                        subtitle = "Linked devices, encryption keys, watchdog & security",
                        iconTint = primaryTeal,
                        iconBg = Color(0xFFF1F5F9),
                        onClick = onNavigateToSettings
                    )

                    RowDivider(borderLight)

                    ProfileActionRow(
                        icon = Icons.AutoMirrored.Filled.Logout,
                        title = "Log Out",
                        subtitle = "End current session on this phone",
                        iconTint = crimsonRed,
                        iconBg = Color(0xFFFEF2F2),
                        titleColor = crimsonRed,
                        showChevron = false,
                        onClick = { viewModel.logout(context, onLogoutClick) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    // =========================================================================
    // 1. EDIT DISPLAY NAME SHEET (Bottom-to-Up)
    // =========================================================================
    SettingsBottomSheet(
        isOpen = uiState.isEditNameDialogOpen,
        onDismiss = { viewModel.closeEditNameDialog() },
        title = "Edit Display Name",
        subtitle = "Shown to your contacts inside encrypted chats",
        icon = Icons.Default.Edit,
        isDismissBlocked = uiState.isSaving
    ) {
        OutlinedTextField(
            value = uiState.tempDisplayName,
            onValueChange = { viewModel.onTempDisplayNameChange(it) },
            placeholder = {
                Text(
                    text = "Enter display name",
                    color = textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            singleLine = true,
            maxLines = 1,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = fieldBg,
                unfocusedContainerColor = fieldBg,
                focusedBorderColor = primaryTeal,
                unfocusedBorderColor = borderLight,
                focusedTextColor = textPrimary,
                unfocusedTextColor = textPrimary,
                cursorColor = primaryTeal
            )
        )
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
    // 2. CONTACT NUMBER / EMAIL MIGRATION MODAL SHEET (2-Step OTP)
    // =========================================================================
    if (uiState.showContactMigrationSheet) {
        ModalBottomSheet(
            onDismissRequest = { viewModel.closeContactMigrationSheet() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = cardWhite,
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
                            text = if (uiState.contactMigrationOtpSent) "Verify New Contact" else "Change Primary Contact",
                            color = textPrimary,
                            fontSize = 17.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (uiState.contactMigrationOtpSent) {
                                "Enter the 6-digit code sent to ${uiState.contactMigrationMaskedTarget.ifBlank { uiState.tempNewContactInput }}"
                            } else {
                                "Migrate your account to a new phone number or email address."
                            },
                            color = textSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp
                        )
                    }

                    IconButton(
                        onClick = { viewModel.closeContactMigrationSheet() },
                        enabled = !uiState.isContactMigrating,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFF1F5F9))
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                AnimatedContent(
                    targetState = uiState.contactMigrationOtpSent,
                    transitionSpec = { LithoqMotion.sharedAxisX(isForward = targetState) },
                    label = "ContactMigrationStep"
                ) { otpSent ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (!otpSent) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "NEW MOBILE NUMBER OR EMAIL",
                                    color = textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                                OutlinedTextField(
                                    value = uiState.tempNewContactInput,
                                    onValueChange = { viewModel.onTempNewContactChange(it) },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = {
                                        Text(
                                            text = "+91 98765 43210 or name@example.com",
                                            color = textMuted,
                                            fontSize = 13.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (uiState.tempNewContactInput.contains("@")) {
                                                Icons.Default.Email
                                            } else {
                                                Icons.Default.Phone
                                            },
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    singleLine = true,
                                    maxLines = 1,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = fieldBg,
                                        unfocusedContainerColor = fieldBg,
                                        focusedBorderColor = primaryTeal,
                                        unfocusedBorderColor = borderLight,
                                        focusedTextColor = textPrimary,
                                        unfocusedTextColor = textPrimary,
                                        cursorColor = primaryTeal
                                    )
                                )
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
                                onClick = { viewModel.sendContactMigrationOtp(context) },
                                enabled = !uiState.isContactMigrating,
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
                                        text = "Send Verification Code",
                                        color = Color.White,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "6-DIGIT VERIFICATION CODE",
                                        color = textSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    )
                                    Text(
                                        text = "${uiState.tempContactOtpInput.length}/6",
                                        color = if (uiState.tempContactOtpInput.length == 6) emeraldActive else textMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                OutlinedTextField(
                                    value = uiState.tempContactOtpInput,
                                    onValueChange = { viewModel.onTempContactOtpChange(it) },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = {
                                        Text(
                                            text = if (uiState.isDemoMode) "Enter 123456" else "Enter 6-digit code",
                                            color = textMuted,
                                            fontSize = 13.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    singleLine = true,
                                    maxLines = 1,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                                    textStyle = LocalTextStyle.current.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 16.sp,
                                        letterSpacing = if (uiState.tempContactOtpInput.isNotEmpty()) 4.sp else 0.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = fieldBg,
                                        unfocusedContainerColor = fieldBg,
                                        focusedBorderColor = primaryTeal,
                                        unfocusedBorderColor = borderLight,
                                        focusedTextColor = textPrimary,
                                        unfocusedTextColor = textPrimary,
                                        cursorColor = primaryTeal
                                    )
                                )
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
                                        text = "Verify & Migrate Contact",
                                        color = Color.White,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = { viewModel.resetContactMigrationToInput() },
                                enabled = !uiState.isContactMigrating,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, borderLight)
                            ) {
                                Text("Change Target Contact", color = textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }

    // =========================================================================
    // 3. RECOVERY EMAIL SHEET (Bottom-to-Up)
    // =========================================================================
    SettingsBottomSheet(
        isOpen = uiState.showRecoveryEmailDialog,
        onDismiss = { viewModel.closeRecoveryEmailDialog() },
        title = if (uiState.recoveryEmailOtpSent) "Verify Recovery Email" else "Emergency Recovery Email",
        subtitle = if (uiState.recoveryEmailOtpSent) {
            "Enter the 6-digit code sent to ${uiState.tempEmailInput}"
        } else {
            "Receive recovery verification codes if your primary device is lost"
        },
        icon = Icons.Default.Email,
        isDismissBlocked = uiState.isSaving
    ) {
        if (!uiState.recoveryEmailOtpSent) {
            OutlinedTextField(
                value = uiState.tempEmailInput,
                onValueChange = { viewModel.onTempEmailChange(it) },
                placeholder = {
                    Text(
                        text = "name@example.com",
                        color = textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                maxLines = 1,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = fieldBg,
                    unfocusedContainerColor = fieldBg,
                    focusedBorderColor = primaryTeal,
                    unfocusedBorderColor = borderLight,
                    focusedTextColor = textPrimary,
                    unfocusedTextColor = textPrimary,
                    cursorColor = primaryTeal
                )
            )

            if (uiState.emailId != "Not configured") {
                TextButton(
                    onClick = { viewModel.removeRecoveryEmail(context) },
                    colors = ButtonDefaults.textButtonColors(contentColor = crimsonRed)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Remove current recovery email", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            OutlinedTextField(
                value = uiState.tempOtpInput,
                onValueChange = { viewModel.onTempOtpChange(it) },
                placeholder = {
                    Text(
                        text = if (uiState.isDemoMode) "Enter 123456" else "Enter 6-digit OTP",
                        color = textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                singleLine = true,
                maxLines = 1,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = fieldBg,
                    unfocusedContainerColor = fieldBg,
                    focusedBorderColor = primaryTeal,
                    unfocusedBorderColor = borderLight,
                    focusedTextColor = textPrimary,
                    unfocusedTextColor = textPrimary,
                    cursorColor = primaryTeal
                )
            )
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
                    text = if (!uiState.recoveryEmailOtpSent) "Send Code" else "Verify & Link",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }

    // =========================================================================
    // 4. MY IDENTITY QR SHEET (Bottom-to-Up)
    // =========================================================================
    val qrPayload = "lithoq://identity?id=${uiState.accountId}&u=${uiState.username.removePrefix("@")}"
    SettingsBottomSheet(
        isOpen = uiState.showQrSheet,
        onDismiss = { viewModel.setQrSheetVisible(false) },
        title = "My Sovereign ID",
        subtitle = "${uiState.username} • ${uiState.accountId}",
        icon = Icons.Default.QrCode2
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color.White,
                border = BorderStroke(1.dp, borderLight)
            ) {
                QrCodeCanvas(
                    payload = qrPayload,
                    modifier = Modifier
                        .padding(14.dp)
                        .size(180.dp),
                    darkColor = textPrimary,
                    lightColor = Color.White
                )
            }
            Text(
                text = uiState.displayName.ifBlank { uiState.username },
                color = textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "${uiState.username} • ${uiState.accountId}",
                color = textSecondary,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.setQrSheetVisible(false) },
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Close", color = textSecondary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = {
                    clipboardManager.setText(AnnotatedString(uiState.accountId))
                    Toast.makeText(context, "Account ID copied", Toast.LENGTH_SHORT).show()
                    viewModel.setQrSheetVisible(false)
                },
                modifier = Modifier.weight(1.3f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                Text("Copy Account ID", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }

    // =========================================================================
    // 5. CIRCULAR AVATAR SOURCE SHEET & EXIF-STRIPPED PREVIEW + ERROR UX
    // =========================================================================
    SettingsBottomSheet(
        isOpen = uiState.showAvatarSourceSheet,
        onDismiss = { viewModel.dismissAvatarSourceSheet() },
        title = "Circular Profile Photo",
        subtitle = "EXIF, GPS & camera metadata are stripped immediately on pick",
        icon = Icons.Default.AccountCircle,
        iconTint = primaryTeal,
        iconBgColor = tealSoft
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileActionRow(
                icon = Icons.Default.PhotoLibrary,
                title = "Choose from Gallery",
                subtitle = "Crop 1:1 circle, scrub metadata & upload via Sphinx onion tunnel",
                iconTint = primaryTeal,
                iconBg = tealSoft,
                onClick = {
                    viewModel.dismissAvatarSourceSheet()
                    avatarPickerLauncher.launch("image/*")
                }
            )
            ProfileActionRow(
                icon = Icons.Default.CameraAlt,
                title = "Take Photo",
                subtitle = "Captured in memory cleanly — no raw EXIF file saved to gallery",
                iconTint = primaryTeal,
                iconBg = tealSoft,
                onClick = {
                    viewModel.dismissAvatarSourceSheet()
                    avatarCameraLauncher.launch(null)
                }
            )
            if (!uiState.avatarLocalPath.isNullOrBlank()) {
                ProfileActionRow(
                    icon = Icons.Default.DeleteForever,
                    title = "Remove & Shred Photo",
                    subtitle = "Permanently crypto-shred vault blob and clear contacts' caches",
                    iconTint = crimsonRed,
                    iconBg = Color(0xFFFEF2F2),
                    titleColor = crimsonRed,
                    showChevron = false,
                    onClick = { viewModel.removeAndShredUserAvatar(context) }
                )
            }
        }
    }

    AvatarScrubPreviewSheet(
        isOpen = uiState.showAvatarPreviewSheet,
        title = "Profile Photo Ready",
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
private fun ProfileSectionHeader(title: String) {
    Text(
        text = title,
        color = Color(0xFF64748B),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(start = 4.dp)
    )
}

@Composable
private fun ProfileDetailRow(
    label: String,
    value: String,
    valueColor: Color = Color(0xFF0F172A),
    actionLabel: String? = null,
    actionColor: Color = Color(0xFF1E758C),
    onActionClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = Color(0xFF64748B),
            fontSize = 13.sp,
            modifier = Modifier.weight(0.38f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            modifier = Modifier.weight(0.62f),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = value,
                color = valueColor,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )

            if (!actionLabel.isNullOrBlank() && onActionClick != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onActionClick),
                    color = actionColor.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = actionLabel,
                        color = actionColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    iconTint: Color,
    iconBg: Color,
    titleColor: Color = Color(0xFF0F172A),
    showChevron: Boolean = true,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp)
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = titleColor,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = Color(0xFF64748B),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (showChevron) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = Color(0xFF94A3B8),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun RowDivider(color: Color) {
    HorizontalDivider(color = color.copy(alpha = 0.7f), thickness = 0.8.dp)
}

@Preview(name = "Profile Screen", showSystemUi = true)
@Composable
fun ProfileScreenPreview() {
    ProfileScreen()
}
