package app.platform.client.ui.screens.components

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.network.api.ActiveSessionResponse
import app.platform.client.ui.screens.settings.components.SecureModalWindowEffect
import app.platform.client.ui.screens.settings.components.SovereignPinConfirmationField
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * LITHOQ Linked Devices Screen.
 *
 * Compact, structured light-theme layout (#F8FAFC) with:
 * - Zero-border-radius white sticky top strip + crisp bottom divider
 * - Proportional primary and companion device cards backed by real session telemetry
 * - Single proportional bottom sheet transitioning cleanly between Details -> Revoke -> Wipe
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkedDevicesScreen(
    onBackClick: () -> Unit,
    viewModel: LinkedDevicesViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    val surfaceMuted = Color(0xFFF4F7F9)
    val dividerSubtle = Color(0xFFF1F5F9)
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 12
        }
    }

    LaunchedEffect(Unit) {
        viewModel.loadSessions(context)
    }

    LaunchedEffect(uiState.feedbackMessage) {
        uiState.feedbackMessage?.let { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            viewModel.clearFeedback()
        }
    }

    BackHandler {
        when {
            uiState.isSubmittingAction -> Unit
            uiState.showCompanionLinkSheet -> {
                viewModel.dismissCompanionLinkSheet()
            }
            uiState.selectedSession != null && uiState.sheetStep != DeviceSheetStep.DETAILS -> {
                viewModel.navigateSheetStep(DeviceSheetStep.DETAILS)
            }
            uiState.selectedSession != null -> {
                viewModel.dismissSheet()
            }
            else -> onBackClick()
        }
    }

    val currentSession = uiState.sessions.firstOrNull { it.isCurrent }
    val companionSessions = uiState.sessions.filter { !it.isCurrent }
    val activeCount = uiState.sessions.size.coerceAtLeast(1)

    val metrics = LithoqMetrics

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Flat White Top Bar (elevates subtly on scroll, zero box border)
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
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(onClick = onBackClick) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = textPrimary
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Linked devices",
                            color = textPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        Surface(
                            color = tealSoft,
                            shape = CircleShape
                        ) {
                            Text(
                                text = "$activeCount active",
                                color = primaryTeal,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                        IconButton(
                            onClick = { viewModel.loadSessions(context) },
                            enabled = !uiState.isLoading,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh devices",
                                tint = textSecondary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }

            // Clean Cardless Device List
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .responsiveMaxWidth(metrics.maxFormWidth)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 32.dp)
            ) {
                item {
                    Text(
                        text = "Use Lithoq on your computer or browser alongside this phone. Tap any device to see details or sign out.",
                        color = textSecondary,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(horizontal = metrics.screenPaddingH, vertical = 8.dp)
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    // Link a Device Action Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.openCompanionLinkSheet(context) }
                            .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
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
                                imageVector = Icons.Default.QrCode2,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Link a device",
                                color = primaryTeal,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Pair Lithoq Desktop or Web",
                                color = textSecondary,
                                fontSize = 12.sp
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    // Sync Chats & Calls Row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !uiState.isSyncingHistory) {
                                viewModel.syncEncryptedHistoryNow(context)
                            }
                            .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(surfaceMuted),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = null,
                                tint = primaryTeal,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sync recent chats",
                                color = textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = uiState.lastSyncSummary ?: "Keep messages and calls in sync across devices",
                                color = textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            )
                        }
                        if (uiState.isSyncingHistory) {
                            CircularProgressIndicator(
                                color = primaryTeal,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = "Sync",
                                color = primaryTeal,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    HorizontalDivider(color = dividerSubtle)
                }

                // Section 1: This Device
                item {
                    SectionLabel(
                        text = "THIS DEVICE",
                        modifier = Modifier.padding(
                            start = metrics.screenPaddingH,
                            end = metrics.screenPaddingH,
                            top = 16.dp,
                            bottom = 4.dp
                        )
                    )
                }

                if (currentSession != null) {
                    item {
                        DeviceSessionRow(
                            session = currentSession,
                            isCurrent = true,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = { viewModel.openSessionSheet(currentSession) }
                        )
                    }
                }

                item {
                    HorizontalDivider(
                        color = dividerSubtle,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                // Section 2: Linked Devices
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = metrics.screenPaddingH,
                                end = metrics.screenPaddingH,
                                top = 16.dp,
                                bottom = 4.dp
                            ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionLabel(text = "OTHER LINKED DEVICES")
                        if (!uiState.isLoading && companionSessions.isNotEmpty()) {
                            Text(
                                text = "${companionSessions.size} linked",
                                color = textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (!uiState.errorMessage.isNullOrBlank()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = metrics.screenPaddingH, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.WifiOff,
                                    contentDescription = null,
                                    tint = Color(0xFFD97706),
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Couldn't refresh other devices right now.",
                                    color = Color(0xFF92400E),
                                    fontSize = 12.5.sp,
                                    lineHeight = 16.sp
                                )
                            }
                            TextButton(
                                onClick = { viewModel.loadSessions(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Retry",
                                    color = primaryTeal,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                if (uiState.isLoading) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = primaryTeal,
                                modifier = Modifier.size(26.dp),
                                strokeWidth = 2.5.dp
                            )
                        }
                    }
                } else if (companionSessions.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = metrics.screenPaddingH, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Devices,
                                contentDescription = null,
                                tint = textMuted,
                                modifier = Modifier.size(30.dp)
                            )
                            Text(
                                text = "No other devices linked",
                                color = textPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Only this phone is currently signed into your account.",
                                color = textSecondary,
                                fontSize = 12.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    items(companionSessions, key = { it.sessionId }) { session ->
                        DeviceSessionRow(
                            session = session,
                            isCurrent = false,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = { viewModel.openSessionSheet(session) }
                        )
                    }
                }
            }
        }
    }

    if (uiState.showCompanionLinkSheet) {
        ModalBottomSheet(
            onDismissRequest = { viewModel.dismissCompanionLinkSheet() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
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
            SecureModalWindowEffect()
            Column(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(top = 6.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Link a device",
                    color = textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Paste the pairing link from Lithoq Desktop or Web. Your messages stay end-to-end encrypted.",
                    color = textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(surfaceMuted)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (uiState.companionUriInput.isEmpty()) {
                        Text(
                            text = "lithoq://link?...",
                            color = textMuted,
                            fontSize = 14.sp
                        )
                    }
                    BasicTextField(
                        value = uiState.companionUriInput,
                        onValueChange = { viewModel.onCompanionUriChanged(it) },
                        maxLines = 4,
                        cursorBrush = SolidColor(primaryTeal),
                        textStyle = TextStyle(color = textPrimary, fontSize = 14.sp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                uiState.parsedCompanionPreview?.let { parsed ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(surfaceMuted)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = "Device", color = textSecondary, fontSize = 12.5.sp)
                            Text(
                                text = "${parsed.companionDeviceName} (${parsed.companionPlatform})",
                                color = textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = "Verification code", color = textSecondary, fontSize = 12.5.sp)
                            Text(
                                text = parsed.verificationCode,
                                color = primaryTeal,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }

                    SovereignPinConfirmationField(
                        pin = uiState.companionPinInput,
                        isPinVisible = uiState.isCompanionPinVisible,
                        enabled = !uiState.isSubmittingAction,
                        placeholder = "Enter Sovereign PIN to pair device",
                        onPinChange = { viewModel.onCompanionPinChanged(it) },
                        onToggleVisibility = { viewModel.toggleCompanionPinVisibility() }
                    )
                }
                uiState.companionLinkError?.let { errText ->
                    Text(
                        text = errText,
                        color = crimsonRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                Button(
                    onClick = { viewModel.approveCompanionLink(context) },
                    enabled = uiState.parsedCompanionPreview != null &&
                        uiState.companionPinInput.length >= 6 &&
                        !uiState.isSubmittingAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    if (uiState.isSubmittingAction) {
                        CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text(
                            text = "Link device",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    // ── 3. Single Unified Bottom Sheet (Details / Confirm Revoke / Remote Wipe) ──
    uiState.selectedSession?.let { session ->
        ModalBottomSheet(
            onDismissRequest = { viewModel.dismissSheet() },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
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
            SecureModalWindowEffect()
            Column(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(top = 6.dp, bottom = 22.dp)
            ) {
                AnimatedContent(
                    targetState = uiState.sheetStep,
                    transitionSpec = {
                        LithoqMotion.sharedAxisX(isForward = targetState.ordinal >= initialState.ordinal)
                    },
                    label = "DeviceSheetStepTransition"
                ) { step ->
                    when (step) {
                        DeviceSheetStep.DETAILS -> {
                            DeviceDetailsSheetContent(
                                session = session,
                                primaryTeal = primaryTeal,
                                tealSoft = tealSoft,
                                surfaceMuted = surfaceMuted,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                textMuted = textMuted,
                                emeraldActive = emeraldActive,
                                emeraldBg = emeraldBg,
                                crimsonRed = crimsonRed,
                                crimsonBg = crimsonBg,
                                onDismiss = { viewModel.dismissSheet() },
                                onCopySessionId = {
                                    app.platform.client.core.security.privacy.SovereignClipboardManager
                                        .copySensitiveText(
                                            context = context,
                                            label = "Lithoq Session ID",
                                            text = session.sessionId,
                                            toastMessage = "Session ID copied"
                                        )
                                },
                                onRequestRevoke = { viewModel.navigateSheetStep(DeviceSheetStep.CONFIRM_REVOKE) },
                                onRequestWipe = { viewModel.navigateSheetStep(DeviceSheetStep.CONFIRM_WIPE) }
                            )
                        }

                        DeviceSheetStep.CONFIRM_REVOKE -> {
                            DeviceConfirmRevokeContent(
                                session = session,
                                isSubmitting = uiState.isSubmittingAction,
                                surfaceMuted = surfaceMuted,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                crimsonRed = crimsonRed,
                                crimsonBg = crimsonBg,
                                onConfirm = { viewModel.confirmRevokeSelected(context) },
                                onBack = { viewModel.navigateSheetStep(DeviceSheetStep.DETAILS) }
                            )
                        }

                        DeviceSheetStep.CONFIRM_WIPE -> {
                            DeviceConfirmWipeContent(
                                session = session,
                                pin = uiState.wipePinInput,
                                isPinVisible = uiState.isWipePinVisible,
                                wipeError = uiState.wipeError,
                                isSubmitting = uiState.isSubmittingAction,
                                surfaceMuted = surfaceMuted,
                                primaryTeal = primaryTeal,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                crimsonRed = crimsonRed,
                                crimsonBg = crimsonBg,
                                onPinChange = { viewModel.onWipePinChanged(it) },
                                onTogglePinVisibility = { viewModel.toggleWipePinVisibility() },
                                onConfirm = { viewModel.confirmRemoteWipeSelected(context) },
                                onBack = { viewModel.navigateSheetStep(DeviceSheetStep.DETAILS) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        color = Color(0xFF64748B),
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = modifier
    )
}

@Composable
private fun DeviceSessionRow(
    session: ActiveSessionResponse,
    isCurrent: Boolean,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit
) {
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)

    val displayName = session.deviceName?.takeIf { it.isNotBlank() }
        ?: if (isCurrent) "This Android Phone" else "Linked device"

    val platformLabel = formatPlatformName(session.platform)
    val activityLabel = if (isCurrent) {
        "Active now"
    } else {
        formatSessionTime(session.lastActiveAt, fallback = "Recently active")
    }
    val subtitleText = "$platformLabel • $activityLabel"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(if (isCurrent) emeraldBg else tealSoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = resolveDeviceIcon(session),
                contentDescription = null,
                tint = if (isCurrent) emeraldActive else primaryTeal,
                modifier = Modifier.size(21.dp)
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = displayName,
                    color = textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isCurrent) {
                    Surface(
                        color = emeraldBg,
                        shape = CircleShape
                    ) {
                        Text(
                            text = "This device",
                            color = emeraldActive,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Text(
                text = subtitleText,
                color = textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Icon(
            imageVector = Icons.Default.ChevronRight,
            contentDescription = "Details",
            tint = textMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun DeviceDetailsSheetContent(
    session: ActiveSessionResponse,
    primaryTeal: Color,
    tealSoft: Color,
    surfaceMuted: Color,
    textPrimary: Color,
    textSecondary: Color,
    textMuted: Color,
    emeraldActive: Color,
    emeraldBg: Color,
    crimsonRed: Color,
    crimsonBg: Color,
    onDismiss: () -> Unit,
    onCopySessionId: () -> Unit,
    onRequestRevoke: () -> Unit,
    onRequestWipe: () -> Unit
) {
    val deviceName = session.deviceName?.takeIf { it.isNotBlank() }
        ?: if (session.isCurrent) "This Android Phone" else "Linked device"
    val platformLabel = formatPlatformName(session.platform)
    val shortDeviceId = formatShortId(session.deviceId ?: session.sessionId)
    val shortSessionId = if (session.sessionId.length > 14) {
        "${session.sessionId.take(8)}…${session.sessionId.takeLast(4)}"
    } else {
        session.sessionId
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (session.isCurrent) emeraldBg else tealSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = resolveDeviceIcon(session),
                    contentDescription = null,
                    tint = if (session.isCurrent) emeraldActive else primaryTeal,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = deviceName,
                    color = textPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (session.isCurrent) "$platformLabel • This device" else "$platformLabel • Linked device",
                    color = textSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onDismiss,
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

        Column(modifier = Modifier.fillMaxWidth()) {
            DetailRow(
                label = "Status",
                value = "Active",
                valueColor = emeraldActive
            )
            DetailRow(
                label = "Platform",
                value = buildString {
                    append(platformLabel)
                    session.deviceType?.takeIf { it.isNotBlank() }?.let {
                        append(" · ")
                        append(it.lowercase().replaceFirstChar { ch -> ch.uppercase() })
                    }
                }
            )
            DetailRow(
                label = "Device ID",
                value = shortDeviceId,
                isMono = true
            )
            session.ipAddress?.takeIf { it.isNotBlank() }?.let { ip ->
                DetailRow(
                    label = "IP address",
                    value = ip,
                    isMono = true
                )
            }
            DetailRow(
                label = "Last active",
                value = if (session.isCurrent) {
                    "Active now"
                } else {
                    formatSessionTime(session.lastActiveAt, fallback = "Recently active")
                }
            )
            if (!session.createdAt.isNullOrBlank()) {
                DetailRow(
                    label = "Signed in",
                    value = formatSessionTime(session.createdAt, fallback = session.createdAt)
                )
            }
            DetailRow(
                label = "Security",
                value = when {
                    session.dpopBound && session.hardwareBound -> "Hardware-backed key"
                    session.dpopBound -> "Device-bound key"
                    else -> "Encrypted session"
                },
                valueColor = if (session.dpopBound) emeraldActive else textPrimary
            )
            if (!session.riskAlertReason.isNullOrBlank()) {
                DetailRow(
                    label = "Security Alert",
                    value = session.riskAlertReason,
                    valueColor = Color(0xFFF59E0B)
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onCopySessionId)
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Session ID",
                    color = textSecondary,
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(0.40f)
                )
                Row(
                    modifier = Modifier.weight(0.60f),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = shortSessionId,
                        color = textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy Session ID",
                        tint = textMuted,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        if (session.isCurrent) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = emeraldActive,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "You're using Lithoq on this phone right now.",
                    color = Color(0xFF065F46),
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onRequestRevoke,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = crimsonRed)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Log out device",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Button(
                    onClick = onRequestWipe,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = crimsonBg,
                        contentColor = crimsonRed
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteForever,
                        contentDescription = null,
                        tint = crimsonRed,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Erase & log out remotely",
                        color = crimsonRed,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceConfirmRevokeContent(
    session: ActiveSessionResponse,
    isSubmitting: Boolean,
    surfaceMuted: Color,
    textPrimary: Color,
    textSecondary: Color,
    crimsonRed: Color,
    crimsonBg: Color,
    onConfirm: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(crimsonBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Logout,
                contentDescription = null,
                tint = crimsonRed,
                modifier = Modifier.size(23.dp)
            )
        }

        Text(
            text = "Log out device?",
            color = textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Text(
            text = "${session.deviceName ?: "This device"} will be signed out right away and won't receive new messages.",
            color = textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = onConfirm,
            enabled = !isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = crimsonRed)
        ) {
            if (isSubmitting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Text("Logging out...", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Text("Log out", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }

        Button(
            onClick = onBack,
            enabled = !isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = surfaceMuted,
                contentColor = textPrimary
            ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
        ) {
            Text("Cancel", color = textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun DeviceConfirmWipeContent(
    session: ActiveSessionResponse,
    pin: String,
    isPinVisible: Boolean,
    wipeError: String?,
    isSubmitting: Boolean,
    surfaceMuted: Color,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    crimsonRed: Color,
    crimsonBg: Color,
    onPinChange: (String) -> Unit,
    onTogglePinVisibility: () -> Unit,
    onConfirm: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(crimsonBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.DeleteForever,
                contentDescription = null,
                tint = crimsonRed,
                modifier = Modifier.size(23.dp)
            )
        }

        Text(
            text = "Erase device remotely?",
            color = textPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Text(
            text = "${session.deviceName ?: "This device"} will delete its local messages and keys the next time it comes online. This phone won't be affected.",
            color = textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "8-DIGIT PIN",
                    color = textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "${pin.length}/8",
                    color = if (pin.length == 8) Color(0xFF059669) else Color(0xFF94A3B8),
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (wipeError != null) crimsonBg else surfaceMuted)
                    .padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = if (wipeError != null) crimsonRed else primaryTeal,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (pin.isEmpty()) {
                        Text(
                            text = "Enter 8-digit PIN",
                            color = Color(0xFF94A3B8),
                            fontSize = 14.sp
                        )
                    }
                    BasicTextField(
                        value = pin,
                        onValueChange = onPinChange,
                        singleLine = true,
                        visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        cursorBrush = SolidColor(primaryTeal),
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 15.5.sp,
                            letterSpacing = if (pin.isNotEmpty() && !isPinVisible) 4.sp else 0.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                IconButton(onClick = onTogglePinVisibility) {
                    Icon(
                        imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = if (isPinVisible) "Hide PIN" else "Show PIN",
                        tint = textSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }

            if (!wipeError.isNullOrBlank()) {
                Text(
                    text = wipeError,
                    color = crimsonRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Button(
            onClick = onConfirm,
            enabled = !isSubmitting && pin.length == 8,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = crimsonRed)
        ) {
            if (isSubmitting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Text("Scheduling wipe...", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Text("Erase device", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }

        Button(
            onClick = onBack,
            enabled = !isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = surfaceMuted,
                contentColor = textPrimary
            ),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
        ) {
            Text("Back", color = textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun DetailRow(
    label: String,
    value: String,
    isMono: Boolean = false,
    valueColor: Color = Color(0xFF0F172A)
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = Color(0xFF64748B),
            fontSize = 12.5.sp,
            modifier = Modifier.weight(0.40f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = if (isMono) FontFamily.Monospace else FontFamily.Default,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.60f)
        )
    }
}

private fun formatShortId(rawId: String): String {
    val clean = rawId.filter { it.isLetterOrDigit() }.uppercase()
    return if (clean.length >= 8) "${clean.take(4)}-${clean.takeLast(4)}" else clean.ifBlank { "UNKNOWN" }
}

private fun formatPlatformName(platform: String?): String {
    return when (platform?.uppercase()) {
        "ANDROID" -> "Android"
        "IOS" -> "iOS"
        "WEB" -> "Web Browser"
        "MACOS" -> "macOS"
        "WINDOWS" -> "Windows"
        "LINUX" -> "Linux"
        else -> platform?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "Device"
    }
}

private fun formatSessionTime(raw: String?, fallback: String): String {
    if (raw.isNullOrBlank()) return fallback
    return try {
        val instant = Instant.parse(raw)
        val formatter = DateTimeFormatter.ofPattern("MMM d, hh:mm a")
            .withZone(ZoneId.systemDefault())
        formatter.format(instant)
    } catch (_: Exception) {
        raw
    }
}

private fun resolveDeviceIcon(session: ActiveSessionResponse): ImageVector {
    val platform = session.platform?.uppercase() ?: ""
    val deviceType = session.deviceType?.uppercase() ?: ""
    return when {
        platform.contains("WEB") || deviceType.contains("WEB") -> Icons.Default.Language
        platform.contains("MAC") || platform.contains("WIN") || platform.contains("LINUX") ||
            deviceType.contains("DESKTOP") || deviceType.contains("LAPTOP") -> Icons.Default.Laptop
        platform.contains("IPAD") || deviceType.contains("TABLET") -> Icons.Default.TabletAndroid
        else -> Icons.Default.PhoneAndroid
    }
}

@Preview(name = "Linked Devices", showSystemUi = true)
@Composable
fun LinkedDevicesScreenPreview() {
    LinkedDevicesScreen(onBackClick = {})
}
