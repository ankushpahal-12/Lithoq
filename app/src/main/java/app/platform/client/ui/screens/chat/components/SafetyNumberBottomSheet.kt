package app.platform.client.ui.screens.chat.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.platform.client.ui.screens.settings.components.SecureModalWindowEffect
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.chat.ChatUiState
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.delay

/**
 * Safety Number & Encryption Verification Sheet.
 * Supports grounded peer header with status seal, flip-in-place QR / Camera Scan view,
 * 3-column tap-to-copy 60-digit safety number, manual comparison, and calm key-change notices.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafetyNumberBottomSheet(
    isOpen: Boolean,
    uiState: ChatUiState,
    onDismiss: () -> Unit,
    onVerifyClick: () -> Unit,
    onScanQrClick: () -> Unit,
    onVerifyScannedCode: (String) -> Boolean,
    cardWhite: Color = Color(0xFFFFFFFF),
    bgCream: Color = Color(0xFFF4F7F9),
    textPrimary: Color = Color(0xFF0F172A),
    textSecondary: Color = Color(0xFF64748B),
    primaryTeal: Color = Color(0xFF1E758C),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    if (!isOpen) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cardWhite,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFCBD5E1))
            )
        }
    ) {
        SecureModalWindowEffect()
        var isScanMode by remember(uiState.peerId, isOpen) { mutableStateOf(false) }
        var manualInput by remember(uiState.peerId, isOpen) { mutableStateOf("") }
        var isCopied by remember { mutableStateOf(false) }
        var scanError by remember { mutableStateOf<String?>(null) }
        var scanSuccess by remember { mutableStateOf<String?>(null) }
        val context = androidx.compose.ui.platform.LocalContext.current
        val metrics = LithoqMetrics

        LaunchedEffect(isCopied) {
            if (isCopied) {
                delay(1600)
                isCopied = false
            }
        }

        val surfaceMuted = Color(0xFFF4F7F9)
        val emeraldAccent = Color(0xFF059669)
        val emeraldSoft = Color(0xFFECFDF5)
        val amberAccent = Color(0xFFD97706)
        val amberSoft = Color(0xFFFFFBEB)
        val crimsonAccent = Color(0xFFDC2626)
        val crimsonSoft = Color(0xFFFEF2F2)
        val textMuted = Color(0xFF94A3B8)

        val peerFirstName = remember(uiState.peerName) {
            uiState.peerName.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotBlank() }
                ?: "this contact"
        }
        val peerSubline = remember(uiState.peerName, uiState.peerUsername) {
            buildString {
                append(uiState.peerName.ifBlank { "Contact" })
                if (uiState.peerUsername.isNotBlank()) {
                    append(" • ")
                    append(uiState.peerUsername)
                }
            }
        }

        val hasAlert = uiState.ktGossipAlert != null
        val hasKeyChange = uiState.keyChangeWarning != null
        val sealBg = when {
            hasAlert -> crimsonAccent
            hasKeyChange -> amberAccent
            uiState.isSafetyNumberVerified -> emeraldAccent
            else -> primaryTeal
        }
        val sealIcon = when {
            hasAlert || hasKeyChange -> Icons.Default.Warning
            uiState.isSafetyNumberVerified -> Icons.Default.Check
            else -> Icons.Default.Lock
        }
        val (statusLabel, statusBg, statusText) = when {
            hasAlert -> Triple("Check key", crimsonSoft, crimsonAccent)
            hasKeyChange -> Triple("Changed", amberSoft, Color(0xFFB45309))
            uiState.isSafetyNumberVerified -> Triple("Verified", emeraldSoft, emeraldAccent)
            else -> Triple("Not verified", surfaceMuted, textSecondary)
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(top = 4.dp, bottom = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // ── Grounded Peer Context Header ──
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(modifier = Modifier.size(44.dp)) {
                            SovereignCircularAvatar(
                                identifier = uiState.peerId.ifBlank { uiState.peerName },
                                initials = uiState.peerInitials.ifBlank { uiState.peerName.take(2).uppercase() },
                                localPath = uiState.peerAvatarUrl,
                                size = 42.dp,
                                fontSize = 15.sp,
                                isHidden = uiState.isBlocked
                            )
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(sealBg)
                                    .border(2.dp, Color.White, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = sealIcon,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Safety number",
                                    fontSize = 17.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary,
                                    maxLines = 1
                                )
                                Surface(
                                    shape = CircleShape,
                                    color = statusBg
                                ) {
                                    Text(
                                        text = statusLabel,
                                        color = statusText,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = peerSubline,
                                fontSize = 12.5.sp,
                                color = textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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

                Spacer(modifier = Modifier.height(14.dp))

                // ── Calm Status / Warning Banners (Borderless) ──
                if (uiState.ktGossipAlert != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = crimsonSoft
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = crimsonAccent,
                                modifier = Modifier.padding(top = 1.dp).size(17.dp)
                            )
                            Text(
                                text = uiState.ktGossipAlert,
                                fontSize = 12.sp,
                                color = Color(0xFF991B1B),
                                lineHeight = 17.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (uiState.keyChangeWarning != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = amberSoft
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = amberAccent,
                                modifier = Modifier.padding(top = 1.dp).size(17.dp)
                            )
                            Text(
                                text = uiState.keyChangeWarning,
                                fontSize = 12.sp,
                                color = Color(0xFF92400E),
                                lineHeight = 17.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                } else if (uiState.continuityNotice != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = emeraldSoft
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = emeraldAccent,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = uiState.continuityNotice,
                                fontSize = 12.sp,
                                color = Color(0xFF065F46),
                                lineHeight = 17.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // ── Main Animated Content: Show QR / Code <-> Flip-to-Scan ──
                AnimatedContent(
                    targetState = isScanMode,
                    transitionSpec = {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                    },
                    label = "SafetyNumberScanFlip"
                ) { scanning ->
                    if (!scanning) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // QR Code Centerpiece + In-Place Scan Pill
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(surfaceMuted)
                                    .padding(horizontal = 16.dp, vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                val qrSide = (metrics.qrCodeSize * 0.88f).coerceAtLeast(156.dp)
                                Surface(
                                    modifier = Modifier.size(qrSide),
                                    shape = RoundedCornerShape(18.dp),
                                    color = Color.White,
                                    shadowElevation = 1.dp
                                ) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (uiState.isSafetyNumberLoading) {
                                            CircularProgressIndicator(
                                                color = primaryTeal,
                                                modifier = Modifier.size(32.dp),
                                                strokeWidth = 2.5.dp
                                            )
                                        } else {
                                            val qrPayload = uiState.qrCodePayload.ifBlank { uiState.safetyNumber }
                                            QrCodeCanvas(
                                                payload = qrPayload,
                                                darkColor = textPrimary,
                                                lightColor = Color.White,
                                                modifier = Modifier
                                                    .size(qrSide * 0.86f)
                                                    .clip(RoundedCornerShape(8.dp))
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(12.dp))

                                Surface(
                                    onClick = {
                                        isScanMode = true
                                        scanError = null
                                        scanSuccess = null
                                    },
                                    shape = CircleShape,
                                    color = Color.White,
                                    shadowElevation = 1.dp
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.QrCode2,
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "Scan $peerFirstName's QR",
                                            color = primaryTeal,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            // Tap-to-Copy 60-Digit Grid (4 clean rows of 3 large blocks)
                            val blocks = remember(uiState.safetyNumber) {
                                uiState.safetyNumber.split(" ").filter { it.isNotBlank() }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(surfaceMuted)
                                    .clickable(enabled = uiState.safetyNumber.isNotBlank()) {
                                        app.platform.client.core.security.privacy.SovereignClipboardManager
                                            .copySensitiveText(
                                                context = context,
                                                label = "Lithoq Safety Number",
                                                text = uiState.safetyNumber,
                                                toastMessage = "Safety number copied"
                                            )
                                        isCopied = true
                                    }
                                    .padding(horizontal = 18.dp, vertical = 14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "60-DIGIT CODE",
                                        color = textSecondary,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    )
                                    Text(
                                        text = if (isCopied) "Copied" else "Tap to copy",
                                        color = if (isCopied) emeraldAccent else primaryTeal,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                if (blocks.isEmpty()) {
                                    Text(
                                        text = if (uiState.isSafetyNumberLoading) "Loading safety number..." else "Unavailable",
                                        color = textMuted,
                                        fontSize = 13.sp
                                    )
                                } else {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        blocks.chunked(3).forEach { rowBlocks ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceEvenly
                                            ) {
                                                for (i in 0 until 3) {
                                                    val chunk = rowBlocks.getOrNull(i).orEmpty()
                                                    Text(
                                                        text = chunk,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 14.5.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = textPrimary,
                                                        letterSpacing = 1.sp,
                                                        textAlign = TextAlign.Center,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (uiState.disclosedMacKeysCount > 0) {
                                Spacer(modifier = Modifier.height(10.dp))
                                val count = uiState.disclosedMacKeysCount
                                Text(
                                    text = "$count older session ${if (count == 1) "key" else "keys"} rotated safely",
                                    fontSize = 11.5.sp,
                                    color = textMuted,
                                    textAlign = TextAlign.Center
                                )
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            // Clean Split Footer: Copy + Mark Verified
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = {
                                        if (uiState.safetyNumber.isNotBlank()) {
                                            app.platform.client.core.security.privacy.SovereignClipboardManager
                                                .copySensitiveText(
                                                    context = context,
                                                    label = "Lithoq Safety Number",
                                                    text = uiState.safetyNumber,
                                                    toastMessage = "Safety number copied"
                                                )
                                            isCopied = true
                                        }
                                    },
                                    enabled = uiState.safetyNumber.isNotBlank(),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = surfaceMuted,
                                        contentColor = textPrimary
                                    ),
                                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                                        contentDescription = null,
                                        tint = if (isCopied) emeraldAccent else textPrimary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isCopied) "Copied" else "Copy",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                Button(
                                    onClick = onVerifyClick,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (uiState.isSafetyNumberVerified) emeraldSoft else primaryTeal,
                                        contentColor = if (uiState.isSafetyNumberVerified) emeraldAccent else Color.White
                                    ),
                                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (uiState.isSafetyNumberVerified) "Verified" else "Mark as verified",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                }
                            }
                        }
                    } else {
                        // ── Flip-to-Scan QR Viewfinder & Code Comparison ──
                        val sweepTransition = rememberInfiniteTransition(label = "QrScanSweep")
                        val sweepFraction by sweepTransition.animateFloat(
                            initialValue = 0.16f,
                            targetValue = 0.84f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(durationMillis = 2200, easing = LinearEasing),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "QrScanLineY"
                        )

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(216.dp)
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(Color(0xFF0F172A)),
                                contentAlignment = Alignment.Center
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val inset = 20.dp.toPx()
                                    val bracketLen = 22.dp.toPx()
                                    val strokePx = 2.8.dp.toPx()
                                    val bracketColor = Color(0xFF38BDF8)

                                    // Top-left
                                    drawLine(bracketColor, Offset(inset, inset), Offset(inset + bracketLen, inset), strokePx, StrokeCap.Round)
                                    drawLine(bracketColor, Offset(inset, inset), Offset(inset, inset + bracketLen), strokePx, StrokeCap.Round)
                                    // Top-right
                                    drawLine(bracketColor, Offset(size.width - inset, inset), Offset(size.width - inset - bracketLen, inset), strokePx, StrokeCap.Round)
                                    drawLine(bracketColor, Offset(size.width - inset, inset), Offset(size.width - inset, inset + bracketLen), strokePx, StrokeCap.Round)
                                    // Bottom-left
                                    drawLine(bracketColor, Offset(inset, size.height - inset), Offset(inset + bracketLen, size.height - inset), strokePx, StrokeCap.Round)
                                    drawLine(bracketColor, Offset(inset, size.height - inset), Offset(inset, size.height - inset - bracketLen), strokePx, StrokeCap.Round)
                                    // Bottom-right
                                    drawLine(bracketColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset - bracketLen, size.height - inset), strokePx, StrokeCap.Round)
                                    drawLine(bracketColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset, size.height - inset - bracketLen), strokePx, StrokeCap.Round)

                                    val lineY = size.height * sweepFraction
                                    drawLine(
                                        brush = Brush.horizontalGradient(
                                            listOf(Color.Transparent, Color(0xFF38BDF8), Color.Transparent)
                                        ),
                                        start = Offset(inset + 8.dp.toPx(), lineY),
                                        end = Offset(size.width - inset - 8.dp.toPx(), lineY),
                                        strokeWidth = 2.dp.toPx()
                                    )
                                }

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(horizontal = 24.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CameraAlt,
                                        contentDescription = "Camera scanner",
                                        tint = textMuted,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = "Point camera at $peerFirstName's QR code",
                                        color = Color(0xFFE2E8F0),
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Surface(
                                        onClick = onScanQrClick,
                                        shape = CircleShape,
                                        color = primaryTeal
                                    ) {
                                        Text(
                                            text = "Open camera",
                                            color = Color.White,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            // Borderless Manual Compare Bar
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(surfaceMuted)
                                        .padding(horizontal = 14.dp, vertical = 13.dp),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (manualInput.isEmpty()) {
                                        Text(
                                            text = "Or paste code to compare",
                                            color = textMuted,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = manualInput,
                                        onValueChange = {
                                            manualInput = it
                                            scanError = null
                                            scanSuccess = null
                                        },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(
                                            autoCorrectEnabled = false,
                                            keyboardType = KeyboardType.Ascii
                                        ),
                                        cursorBrush = SolidColor(primaryTeal),
                                        textStyle = TextStyle(color = textPrimary, fontSize = 13.5.sp),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }

                                Button(
                                    onClick = {
                                        if (manualInput.isNotBlank()) {
                                            val success = onVerifyScannedCode(manualInput)
                                            if (success) {
                                                scanSuccess = "Code matches $peerFirstName's safety number."
                                                scanError = null
                                            } else {
                                                scanError = "Code doesn't match $peerFirstName's safety number."
                                                scanSuccess = null
                                            }
                                        }
                                    },
                                    enabled = manualInput.isNotBlank(),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = Color(0xFFE6F4F8),
                                        contentColor = primaryTeal,
                                        disabledContainerColor = surfaceMuted,
                                        disabledContentColor = textMuted
                                    ),
                                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                                    modifier = Modifier.heightIn(min = 46.dp)
                                ) {
                                    Text("Check", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            if (scanSuccess != null) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = emeraldSoft
                                ) {
                                    Text(
                                        text = scanSuccess!!,
                                        color = emeraldAccent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }

                            if (scanError != null) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = crimsonSoft
                                ) {
                                    Text(
                                        text = scanError!!,
                                        color = crimsonAccent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))

                            Button(
                                onClick = {
                                    isScanMode = false
                                    scanError = null
                                    scanSuccess = null
                                },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = surfaceMuted,
                                    contentColor = textPrimary
                                ),
                                elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 46.dp)
                            ) {
                                Text("Show my QR instead", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

