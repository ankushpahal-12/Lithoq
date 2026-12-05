package app.platform.client.ui.screens.chat.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.chat.ChatUiState
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * WhatsApp-Grade Safety Number Verification Bottom Sheet.
 * Features:
 * 1. 25x25 QR Canvas generation with quiet zone.
 * 2. 60-digit numbers formatted in 12 blocks of 5 digits with monospace font.
 * 3. One-tap clipboard copy button.
 * 4. Tab switcher between "Show Code" and "Scan Code".
 * 5. Camera scanner launch trigger.
 * 6. Code input comparator.
 * 7. Plausible deniability disclosed MAC keys audit banner.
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
    bgCream: Color = Color(0xFFF7F8FA),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781),
    primaryTeal: Color = Color(0xFF00A884),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    if (!isOpen) return

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cardWhite,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFFCBD5E1))
            )
        }
    ) {
        var isScanMode by remember { mutableStateOf(false) }
        var manualInput by remember { mutableStateOf("") }
        var isCopied by remember { mutableStateOf(false) }
        var scanError by remember { mutableStateOf<String?>(null) }
        var scanSuccess by remember { mutableStateOf<String?>(null) }
        val clipboardManager = LocalClipboardManager.current
        val metrics = LithoqMetrics

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .responsiveMaxWidth(metrics.maxSheetWidth)
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.modalPaddingH)
                .padding(bottom = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top Icon Badge
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(
                        if (uiState.isSafetyNumberVerified) primaryTeal.copy(alpha = 0.12f)
                        else Color(0xFFF1F5F9)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (uiState.isSafetyNumberVerified) Icons.Default.Check else Icons.Default.Shield,
                    contentDescription = null,
                    tint = if (uiState.isSafetyNumberVerified) primaryTeal else Color(0xFF475569),
                    modifier = Modifier.size(28.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = if (isScanMode) "Scan Safety Code" else "Verify Safety Number",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = textPrimary
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = if (isScanMode)
                    "Scan the QR code on ${uiState.peerName}'s phone to verify that end-to-end encryption is untampered."
                else
                    "Compare this 60-digit code with ${uiState.peerName}, or scan the QR code to verify end-to-end encryption.",
                fontSize = 12.sp,
                color = textSecondary,
                lineHeight = 17.sp,
                modifier = Modifier.padding(horizontal = 12.dp),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(16.dp))

            if (uiState.ktGossipAlert != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFFEF2F2),
                    border = BorderStroke(1.dp, Color(0xFFFECACA))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(18.dp))
                        Text(
                            text = uiState.ktGossipAlert,
                            fontSize = 11.5.sp,
                            color = Color(0xFF991B1B),
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            if (uiState.keyChangeWarning != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFFFFBEB),
                    border = BorderStroke(1.dp, Color(0xFFFDE68A))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = Color(0xFFD97706), modifier = Modifier.size(18.dp))
                        Text(
                            text = uiState.keyChangeWarning,
                            fontSize = 11.5.sp,
                            color = Color(0xFF92400E),
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            } else if (uiState.continuityNotice != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFF0FDF4),
                    border = BorderStroke(1.dp, Color(0xFFBBF7D0))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Color(0xFF16A34A), modifier = Modifier.size(18.dp))
                        Text(
                            text = uiState.continuityNotice,
                            fontSize = 11.5.sp,
                            color = Color(0xFF166534),
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // Tab Switcher between "Show Code" and "Scan Code"
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFFF1F5F9))
                    .padding(4.dp)
            ) {
                Surface(
                    onClick = {
                        isScanMode = false
                        scanError = null
                        scanSuccess = null
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = if (!isScanMode) Color.White else Color.Transparent,
                    shadowElevation = if (!isScanMode) 2.dp else 0.dp
                ) {
                    Text(
                        text = "Show Code",
                        fontWeight = if (!isScanMode) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 13.sp,
                        color = if (!isScanMode) textPrimary else textSecondary,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 7.dp)
                    )
                }
                Surface(
                    onClick = {
                        isScanMode = true
                        scanError = null
                        scanSuccess = null
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = if (isScanMode) Color.White else Color.Transparent,
                    shadowElevation = if (isScanMode) 2.dp else 0.dp
                ) {
                    Text(
                        text = "Scan Code",
                        fontWeight = if (isScanMode) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 13.sp,
                        color = if (isScanMode) textPrimary else textSecondary,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 7.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            if (!isScanMode) {
                val qrBox = metrics.qrCodeSize
                // QR Code Surface Card
                Surface(
                    modifier = Modifier.size(qrBox),
                    shape = RoundedCornerShape(18.dp),
                    color = Color.White,
                    shadowElevation = 3.dp,
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        if (uiState.isSafetyNumberLoading) {
                            CircularProgressIndicator(
                                color = primaryTeal,
                                modifier = Modifier.size(36.dp),
                                strokeWidth = 3.dp
                            )
                        } else {
                            val qrPayload = uiState.qrCodePayload.ifBlank { uiState.safetyNumber }
                            QrCodeCanvas(
                                payload = qrPayload,
                                modifier = Modifier
                                    .size(qrBox * 0.87f)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 60-digit fingerprint card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = bgCream,
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val chunks = uiState.safetyNumber.split(" ").filter { it.isNotBlank() }.chunked(4)
                        chunks.forEach { lineChunks ->
                            Text(
                                text = lineChunks.joinToString("   "),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary,
                                letterSpacing = 1.sp,
                                modifier = Modifier.padding(vertical = 2.5.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Copy Code button
                        OutlinedButton(
                            onClick = {
                                clipboardManager.setText(AnnotatedString(uiState.safetyNumber))
                                isCopied = true
                            },
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = primaryTeal),
                            border = BorderStroke(1.dp, primaryTeal.copy(alpha = 0.35f)),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (isCopied) Icons.Default.Check else Icons.Default.Share,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isCopied) "Copied to Clipboard" else "Copy Code",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                if (uiState.disclosedMacKeysCount > 0) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(primaryTeal.copy(alpha = 0.08f))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = primaryTeal,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Plausible Deniability: ${uiState.disclosedMacKeysCount} Disclosed MAC Keys",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = primaryTeal
                        )
                    }
                }

                if (uiState.isSafetyNumberVerified) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFFE8F5E9))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Color(0xFF2E7D32), modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Verified with ${uiState.peerName}",
                            color = Color(0xFF2E7D32),
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.5.sp
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                // Action Button: Mark as Verified / Verified
                Button(
                    onClick = onVerifyClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = metrics.smallButtonMinHeight),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (uiState.isSafetyNumberVerified) Color(0xFF2E7D32) else primaryTeal
                    ),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (uiState.isSafetyNumberVerified) "Verified" else "Mark as Verified",
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            } else {
                // SCAN MODE VIEW
                Surface(
                    modifier = Modifier.size(metrics.qrScanFrameSize),
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xFF111B21),
                    border = BorderStroke(2.dp, primaryTeal)
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CameraAlt,
                                contentDescription = "Scan",
                                tint = primaryTeal,
                                modifier = Modifier.size(44.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Point camera at contact's QR code",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = onScanQrClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open Camera to Scan", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Manual Verification Input
                OutlinedTextField(
                    value = manualInput,
                    onValueChange = {
                        manualInput = it
                        scanError = null
                    },
                    placeholder = { Text("Or paste scanned payload / code", fontSize = 12.5.sp, color = textSecondary) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primaryTeal,
                        unfocusedBorderColor = borderLight
                    )
                )

                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = {
                        if (manualInput.isNotBlank()) {
                            val success = onVerifyScannedCode(manualInput)
                            if (success) {
                                scanSuccess = "✓ Verification code matched successfully!"
                                scanError = null
                            } else {
                                scanError = "Code does not match contact's safety number."
                                scanSuccess = null
                            }
                        }
                    },
                    enabled = manualInput.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = metrics.smallButtonMinHeight),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal),
                    shape = RoundedCornerShape(22.dp)
                ) {
                    Text("Compare & Verify", fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                }

                if (scanSuccess != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = scanSuccess!!,
                        color = Color(0xFF2E7D32),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (scanError != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = scanError!!,
                        color = Color(0xFFD32F2F),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Close", color = textSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        }
    }
}
