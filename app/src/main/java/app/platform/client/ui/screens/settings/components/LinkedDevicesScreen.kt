package app.platform.client.ui.screens.components

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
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
    val clipboardManager = LocalClipboardManager.current
    val uiState by viewModel.uiState.collectAsState()

    val bgScreen = Color(0xFFF8FAFC)
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val crimsonBorder = Color(0xFFFECACA)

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
            .background(bgScreen)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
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
                            Spacer(modifier = Modifier.width(2.dp))
                            Text(
                                text = "Linked Devices",
                                color = textPrimary,
                                fontSize = metrics.clampedSp(18f),
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.3).sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(end = 4.dp)
                        ) {
                            Surface(
                                color = tealSoft,
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Text(
                                    text = "$activeCount active",
                                    color = primaryTeal,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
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
                                    contentDescription = "Refresh Devices",
                                    tint = textSecondary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = borderLight)
                }
            }

            // ── 2. Clean Scrollable Device List ──
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .responsiveMaxWidth(metrics.maxFormWidth)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(
                    horizontal = metrics.screenPaddingH,
                    vertical = metrics.sectionSpacing
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Text(
                        text = "Manage phones, browsers, and desktop sessions signed into your account. Tap any device to view details or remove access.",
                        color = textSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(horizontal = 2.dp)
                    )
                }

                if (uiState.isDemoMode) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = tealSoft,
                            border = BorderStroke(1.dp, primaryTeal.copy(alpha = 0.2f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "UI test mode: showing sample companion devices alongside this phone.",
                                    color = primaryTeal,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                // Section 1: Current Device
                item {
                    SectionLabel(text = "THIS DEVICE")
                }

                if (currentSession != null) {
                    item {
                        DeviceSessionCard(
                            session = currentSession,
                            isCurrent = true,
                            onClick = { viewModel.openSessionSheet(currentSession) }
                        )
                    }
                }

                // Section 2: Companion Devices
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionLabel(text = "OTHER LINKED DEVICES")
                        if (!uiState.isLoading && companionSessions.isNotEmpty()) {
                            Text(
                                text = "${companionSessions.size} linked",
                                color = textSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (!uiState.errorMessage.isNullOrBlank()) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = Color(0xFFFFFBEB),
                            border = BorderStroke(1.dp, Color(0xFFFDE68A))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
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
                                        text = "Could not sync companion devices from server.",
                                        color = Color(0xFF92400E),
                                        fontSize = 12.sp,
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
                                        fontWeight = FontWeight.Bold
                                    )
                                }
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
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = cardWhite,
                            border = BorderStroke(1.dp, borderLight)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 22.dp),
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
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Your account is active only on this phone right now.",
                                    color = textSecondary,
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    items(companionSessions, key = { it.sessionId }) { session ->
                        DeviceSessionCard(
                            session = session,
                            isCurrent = false,
                            onClick = { viewModel.openSessionSheet(session) }
                        )
                    }
                }

                item {
                    Text(
                        text = "Companion desktop and web QR pairing will be added in a future update.",
                        color = textMuted,
                        fontSize = 11.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 16.dp)
                    )
                }
            }
        }
    }

    // ── 3. Single Unified Bottom Sheet (Details / Confirm Revoke / Remote Wipe) ──
    uiState.selectedSession?.let { session ->
        ModalBottomSheet(
            onDismissRequest = { viewModel.dismissSheet() },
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
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                textMuted = textMuted,
                                borderLight = borderLight,
                                emeraldActive = emeraldActive,
                                emeraldBg = emeraldBg,
                                crimsonRed = crimsonRed,
                                onDismiss = { viewModel.dismissSheet() },
                                onCopySessionId = {
                                    clipboardManager.setText(AnnotatedString(session.sessionId))
                                    Toast.makeText(context, "Session ID copied", Toast.LENGTH_SHORT).show()
                                },
                                onRequestRevoke = { viewModel.navigateSheetStep(DeviceSheetStep.CONFIRM_REVOKE) },
                                onRequestWipe = { viewModel.navigateSheetStep(DeviceSheetStep.CONFIRM_WIPE) }
                            )
                        }

                        DeviceSheetStep.CONFIRM_REVOKE -> {
                            DeviceConfirmRevokeContent(
                                session = session,
                                isSubmitting = uiState.isSubmittingAction,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                borderLight = borderLight,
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
                                primaryTeal = primaryTeal,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                borderLight = borderLight,
                                crimsonRed = crimsonRed,
                                crimsonBg = crimsonBg,
                                crimsonBorder = crimsonBorder,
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
private fun SectionLabel(text: String) {
    Text(
        text = text,
        color = Color(0xFF64748B),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
private fun DeviceSessionCard(
    session: ActiveSessionResponse,
    isCurrent: Boolean,
    onClick: () -> Unit
) {
    val cardWhite = Color(0xFFFFFFFF)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val borderLight = Color(0xFFE2E8F0)
    val primaryTeal = Color(0xFF1E758C)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)

    val displayName = session.deviceName?.takeIf { it.isNotBlank() }
        ?: if (isCurrent) "This Android Phone" else "Companion Device"

    val platformLabel = formatPlatformName(session.platform)
    val activityLabel = if (isCurrent) {
        "Active now"
    } else {
        formatSessionTime(session.lastActiveAt, fallback = "Recently active")
    }
    val subtitleText = buildString {
        append(platformLabel)
        append(" • ")
        append(activityLabel)
        if (session.dpopBound) {
            append(" • DPoP")
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = cardWhite,
        border = BorderStroke(1.dp, borderLight)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isCurrent) emeraldBg else Color(0xFFF1F5F9)),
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
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = displayName,
                        color = textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isCurrent) {
                        Surface(
                            color = emeraldBg,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "CURRENT",
                                color = emeraldActive,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.4.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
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
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun DeviceDetailsSheetContent(
    session: ActiveSessionResponse,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    textMuted: Color,
    borderLight: Color,
    emeraldActive: Color,
    emeraldBg: Color,
    crimsonRed: Color,
    onDismiss: () -> Unit,
    onCopySessionId: () -> Unit,
    onRequestRevoke: () -> Unit,
    onRequestWipe: () -> Unit
) {
    val deviceName = session.deviceName?.takeIf { it.isNotBlank() }
        ?: if (session.isCurrent) "This Android Phone" else "Companion Device"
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
        // Compact Single-Row Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (session.isCurrent) emeraldBg else Color(0xFFE6F4F8)),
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
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (session.isCurrent) "$platformLabel • Current device" else "$platformLabel • Companion session",
                    color = textSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onDismiss,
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

        // Single Clean Metadata Card (Aligned 42% / 58% Columns — zero collisions)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = Color(0xFFF8FAFC),
            border = BorderStroke(1.dp, borderLight)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
            ) {
                DetailRow(
                    label = "Status",
                    value = if (session.isCurrent) "Active (Current)" else "Active",
                    valueColor = emeraldActive
                )
                RowDivider(borderLight)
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
                RowDivider(borderLight)
                DetailRow(
                    label = "Device ID",
                    value = shortDeviceId,
                    isMono = true
                )
                RowDivider(borderLight)
                DetailRow(
                    label = "IP Address",
                    value = session.ipAddress?.takeIf { it.isNotBlank() } ?: "Unavailable",
                    isMono = !session.ipAddress.isNullOrBlank()
                )
                RowDivider(borderLight)
                DetailRow(
                    label = "Last Active",
                    value = if (session.isCurrent) {
                        "Active now"
                    } else {
                        formatSessionTime(session.lastActiveAt, fallback = "Recently active")
                    }
                )
                if (!session.createdAt.isNullOrBlank()) {
                    RowDivider(borderLight)
                    DetailRow(
                        label = "Signed In",
                        value = formatSessionTime(session.createdAt, fallback = session.createdAt)
                    )
                }
                RowDivider(borderLight)
                DetailRow(
                    label = "Auth Binding",
                    value = when {
                        session.dpopBound && session.hardwareBound -> "DPoP + Hardware Attested"
                        session.dpopBound -> "RFC 9449 DPoP"
                        else -> "Session Token"
                    },
                    valueColor = if (session.dpopBound) emeraldActive else textPrimary
                )
                RowDivider(borderLight)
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
        }

        // Clean Proportional Actions
        if (session.isCurrent) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = emeraldBg,
                border = BorderStroke(1.dp, emeraldActive.copy(alpha = 0.25f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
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
                        text = "This is your current mobile session. Sign out from Profile or Settings.",
                        color = Color(0xFF065F46),
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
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
                        imageVector = Icons.Default.Logout,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Log Out This Device",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                OutlinedButton(
                    onClick = onRequestWipe,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, crimsonRed.copy(alpha = 0.45f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = crimsonRed)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteForever,
                        contentDescription = null,
                        tint = crimsonRed,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Remote Hardware Wipe",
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
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color,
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
                .clip(RoundedCornerShape(14.dp))
                .background(crimsonBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Logout,
                contentDescription = null,
                tint = crimsonRed,
                modifier = Modifier.size(24.dp)
            )
        }

        Text(
            text = "Log Out Companion Device?",
            color = textPrimary,
            fontSize = 17.5.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Text(
            text = "'${session.deviceName ?: "Companion Device"}' will be signed out immediately and disconnected from your account.",
            color = textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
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
                    Text("Removing...", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Text("Yes, Log Out", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }

        OutlinedButton(
            onClick = onBack,
            enabled = !isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, borderLight)
        ) {
            Text("Back", color = textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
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
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color,
    crimsonRed: Color,
    crimsonBg: Color,
    crimsonBorder: Color,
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
                .clip(RoundedCornerShape(14.dp))
                .background(crimsonBg)
                .clip(RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.DeleteForever,
                contentDescription = null,
                tint = crimsonRed,
                modifier = Modifier.size(24.dp)
            )
        }

        Text(
            text = "Arm Remote Hardware Wipe?",
            color = textPrimary,
            fontSize = 17.5.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Text(
            text = "'${session.deviceName ?: "This device"}' will erase its local vault and keys next time it connects. Your current phone stays active.",
            color = textSecondary,
            fontSize = 12.5.sp,
            lineHeight = 17.5.sp,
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
                    text = "8-DIGIT SOVEREIGN PIN",
                    color = textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "${pin.length}/8",
                    color = if (pin.length == 8) Color(0xFF059669) else Color(0xFF94A3B8),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }

            OutlinedTextField(
                value = pin,
                onValueChange = onPinChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        text = "Enter 8-digit PIN",
                        color = Color(0xFF94A3B8),
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    IconButton(onClick = onTogglePinVisibility) {
                        Icon(
                            imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (isPinVisible) "Hide PIN" else "Show PIN",
                            tint = textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                },
                isError = wipeError != null,
                singleLine = true,
                maxLines = 1,
                visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp,
                    letterSpacing = if (pin.isNotEmpty() && !isPinVisible) 4.sp else 0.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary
                ),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFFFAFAFA),
                    unfocusedContainerColor = Color(0xFFFAFAFA),
                    focusedBorderColor = if (wipeError != null) crimsonRed else primaryTeal,
                    unfocusedBorderColor = if (wipeError != null) crimsonBorder else borderLight,
                    focusedTextColor = textPrimary,
                    unfocusedTextColor = textPrimary,
                    cursorColor = primaryTeal
                )
            )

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
                    Text("Arming Wipe...", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Text("Arm Remote Wipe", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }

        OutlinedButton(
            onClick = onBack,
            enabled = !isSubmitting,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, borderLight)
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

@Composable
private fun RowDivider(color: Color) {
    HorizontalDivider(color = color.copy(alpha = 0.7f), thickness = 0.8.dp)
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
