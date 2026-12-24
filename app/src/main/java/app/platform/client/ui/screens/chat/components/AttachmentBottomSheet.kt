package app.platform.client.ui.screens.chat.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LooksOne
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.ui.screens.chat.PendingBatchAttachment
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * WhatsApp-Grade Attachment Modal Bottom Sheet for sharing Documents, Photos, Camera captures, and Audio.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AttachmentBottomSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onDocumentClick: () -> Unit,
    onGalleryClick: () -> Unit,
    onCameraClick: () -> Unit,
    onAudioClick: () -> Unit = {},
    onPollClick: () -> Unit = {},
    isViewOnceEnabled: Boolean = false,
    onViewOnceToggle: (Boolean) -> Unit = {},
    isStrictFlattenPdfEnabled: Boolean = false,
    onStrictFlattenPdfToggle: (Boolean) -> Unit = {},
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF0F172A),
    primaryTeal: Color = Color(0xFF1E758C)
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
        app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
        val metrics = LithoqMetrics
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(bottom = 24.dp)
            ) {
                Column(modifier = Modifier.padding(bottom = 16.dp)) {
                    Text(
                        text = "Attach",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Choose photos, videos, audio, polls, or up to 10 files",
                        fontSize = 12.5.sp,
                        color = Color(0xFF64748B)
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    maxItemsInEachRow = if (metrics.isNarrow) 3 else 5
                ) {
                    AttachmentOption(
                        icon = Icons.Default.Description,
                        title = "Document",
                        onClick = onDocumentClick,
                        accentTint = Color(0xFF6366F1),
                        textPrimary = textPrimary
                    )
                    AttachmentOption(
                        icon = Icons.Default.Image,
                        title = "Photos",
                        onClick = onGalleryClick,
                        accentTint = primaryTeal,
                        textPrimary = textPrimary
                    )
                    AttachmentOption(
                        icon = Icons.Default.CameraAlt,
                        title = "Camera",
                        onClick = onCameraClick,
                        accentTint = Color(0xFFE11D48),
                        textPrimary = textPrimary
                    )
                    AttachmentOption(
                        icon = Icons.Default.AudioFile,
                        title = "Audio",
                        onClick = onAudioClick,
                        accentTint = Color(0xFF059669),
                        textPrimary = textPrimary
                    )
                    AttachmentOption(
                        icon = Icons.Default.Poll,
                        title = "Poll",
                        onClick = onPollClick,
                        accentTint = Color(0xFF0F766E),
                        textPrimary = textPrimary
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                AttachmentSecurityToggleCard(
                    icon = Icons.Default.LooksOne,
                    title = "View once",
                    subtitle = "Recipient can open it once; screenshots & forwarding blocked",
                    checked = isViewOnceEnabled,
                    onCheckedChange = onViewOnceToggle,
                    activeColor = Color(0xFFD97706),
                    textPrimary = textPrimary
                )

                Spacer(modifier = Modifier.height(8.dp))

                AttachmentSecurityToggleCard(
                    icon = Icons.Default.Shield,
                    title = "Flatten PDF as images",
                    subtitle = "Strips interactive scripts & links (text won't be selectable)",
                    checked = isStrictFlattenPdfEnabled,
                    onCheckedChange = onStrictFlattenPdfToggle,
                    activeColor = primaryTeal,
                    textPrimary = textPrimary
                )
            }
        }
    }
}

@Composable
private fun AttachmentSecurityToggleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    activeColor: Color,
    textPrimary: Color
) {
    val bgColor by animateColorAsState(
        targetValue = if (checked) activeColor.copy(alpha = 0.09f) else Color(0xFFF8FAFC),
        animationSpec = tween(160),
        label = "AttachmentToggleBg"
    )
    Surface(
        onClick = { onCheckedChange(!checked) },
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(activeColor.copy(alpha = if (checked) 0.16f else 0.10f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = activeColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary
                )
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    color = Color(0xFF64748B),
                    lineHeight = 15.sp
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = activeColor
                )
            )
        }
    }
}

@Composable
private fun AttachmentOption(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    accentTint: Color,
    textPrimary: Color
) {
    val metrics = LithoqMetrics
    val circleSize = if (metrics.isNarrow) 50.dp else 56.dp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(if (metrics.isNarrow) 10.dp else 12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(circleSize)
                .clip(CircleShape)
                .background(accentTint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accentTint,
                modifier = Modifier.size(circleSize * 0.44f)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = title,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = textPrimary
        )
    }
}

/**
 * Batch Multi-File Send confirmation sheet displaying up to 10 queued attachments,
 * size/bounds checks, privacy scrubbing banner, and View-Once / Strict-PDF toggles.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchMediaSendSheet(
    isOpen: Boolean,
    items: List<PendingBatchAttachment>,
    isViewOnceEnabled: Boolean,
    onViewOnceToggle: (Boolean) -> Unit,
    isStrictFlattenPdfEnabled: Boolean,
    onStrictFlattenPdfToggle: (Boolean) -> Unit,
    onRemoveItem: (String) -> Unit,
    onAddMorePhotos: () -> Unit,
    onAddMoreDocuments: () -> Unit,
    onDismiss: () -> Unit,
    onSendBatch: () -> Unit,
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    primaryTeal: Color = Color(0xFF1E758C)
) {
    if (!isOpen || items.isEmpty()) return

    val validItems = items.filter { it.validationError == null }
    val validBytes = validItems.sumOf { it.knownSizeBytes.coerceAtLeast(0L) }
    val hasPdf = items.any { SovereignFileSanitizer.isPdfMimeOrExtension(it.mimeType, it.fileName) }
    val sizeSummary = SovereignFileSanitizer.formatCompactFileSize(validBytes)
    val metrics = LithoqMetrics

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
        app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Send ${validItems.size} ${if (validItems.size == 1) "file" else "files"}",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )
                        Text(
                            text = buildString {
                                append("${items.size} of 10 selected")
                                if (sizeSummary.isNotBlank()) append(" · $sizeSummary")
                            },
                            fontSize = 12.sp,
                            color = Color(0xFF64748B)
                        )
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Clear", color = Color(0xFF64748B), fontWeight = FontWeight.SemiBold)
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFF0F8FA),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = primaryTeal,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Location and file metadata stripped before sending",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF334155)
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items.forEach { item ->
                        val isErr = item.validationError != null
                        val icon = when {
                            item.mimeType.startsWith("image/") -> Icons.Default.Image
                            item.mimeType.startsWith("video/") -> Icons.Default.Videocam
                            item.mimeType.startsWith("audio/") -> Icons.Default.AudioFile
                            SovereignFileSanitizer.isPdfMimeOrExtension(item.mimeType, item.fileName) -> Icons.Default.PictureAsPdf
                            else -> Icons.Default.Description
                        }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isErr) Color(0xFFFEF2F2) else Color(0xFFF8FAFC),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background((if (isErr) Color(0xFFDC2626) else primaryTeal).copy(alpha = 0.12f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (isErr) Color(0xFFDC2626) else primaryTeal,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.fileName,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sub = item.validationError ?: SovereignFileSanitizer.formatCompactFileSize(item.knownSizeBytes)
                                        .ifBlank { item.mimeType }
                                    Text(
                                        text = sub,
                                        fontSize = 11.sp,
                                        color = if (isErr) Color(0xFFDC2626) else Color(0xFF64748B),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveItem(item.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove from batch",
                                        tint = Color(0xFF64748B),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (items.size < 10) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onAddMorePhotos,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Photos", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onAddMoreDocuments,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Files", fontSize = 12.sp)
                        }
                    }
                }

                AttachmentSecurityToggleCard(
                    icon = Icons.Default.LooksOne,
                    title = "View once",
                    subtitle = "Recipient can open these files once",
                    checked = isViewOnceEnabled,
                    onCheckedChange = onViewOnceToggle,
                    activeColor = Color(0xFFD97706),
                    textPrimary = textPrimary
                )

                if (hasPdf) {
                    AttachmentSecurityToggleCard(
                        icon = Icons.Default.Shield,
                        title = "Flatten PDF as images",
                        subtitle = "Strips interactive scripts & links (text won't be selectable)",
                        checked = isStrictFlattenPdfEnabled,
                        onCheckedChange = onStrictFlattenPdfToggle,
                        activeColor = primaryTeal,
                        textPrimary = textPrimary
                    )
                }

                Button(
                    onClick = onSendBatch,
                    enabled = validItems.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LithoqMetrics.buttonMinHeight),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(17.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (validItems.isNotEmpty()) {
                            "Send ${validItems.size} ${if (validItems.size == 1) "file" else "files"}"
                        } else {
                            "Remove invalid files to send"
                        },
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
