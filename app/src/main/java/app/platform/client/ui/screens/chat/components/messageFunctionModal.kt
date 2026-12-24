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
import androidx.compose.material.icons.automirrored.filled.Forward
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.screens.settings.components.SecureModalWindowEffect
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Clean Material 3 Modal Bottom Sheet for Message Actions (Reply, Forward, Copy, Star, Pin, Info, Delete).
 * Follows WhatsApp-style interaction design without emoji picker.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageFunctionModal(
    isOpen: Boolean,
    message: ChatMessage?,
    onDismiss: () -> Unit,
    onReply: (ChatMessage) -> Unit,
    onForward: (ChatMessage) -> Unit,
    onCopy: (ChatMessage) -> Unit,
    onStarToggle: (ChatMessage) -> Unit,
    onPinToggle: (ChatMessage) -> Unit,
    onInfo: (ChatMessage) -> Unit,
    onDeleteClick: (ChatMessage) -> Unit,
    isConfidentialChat: Boolean = false,
    hasReminder: Boolean = false,
    onRemindClick: (ChatMessage) -> Unit = {},
    primaryTeal: Color = Color(0xFF1E758C),
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781)
) {
    if (!isOpen || message == null) return

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cardWhite,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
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
        SecureModalWindowEffect()
        val metrics = LithoqMetrics
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .responsiveMaxWidth(metrics.maxSheetWidth)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.modalPaddingH)
                .padding(bottom = 28.dp)
        ) {
            // Quoted message preview card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFFF8FAFC),
                border = BorderStroke(0.6.dp, Color(0xFFE2E8F0))
            ) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    // Left vertical accent bar
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .background(primaryTeal)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = if (message.isFromMe) "You" else message.senderName,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = primaryTeal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (message.isPinned) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = primaryTeal.copy(alpha = 0.12f),
                                        modifier = Modifier.padding(end = 6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PushPin,
                                                contentDescription = "Pinned",
                                                tint = primaryTeal,
                                                modifier = Modifier.size(10.dp)
                                            )
                                            Spacer(modifier = Modifier.width(2.dp))
                                            Text(
                                                text = "PINNED",
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = primaryTeal
                                            )
                                        }
                                    }
                                }
                                if (message.isStarred) {
                                    Icon(
                                        imageVector = Icons.Default.Star,
                                        contentDescription = "Starred",
                                        tint = Color(0xFFEAB308),
                                        modifier = Modifier
                                            .size(13.dp)
                                            .padding(end = 4.dp)
                                    )
                                }
                                Text(
                                    text = message.timestamp,
                                    fontSize = 11.sp,
                                    color = textSecondary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        // Message content preview
                        val modalContext = androidx.compose.ui.platform.LocalContext.current
                        val previewContent = ChatFileHelper.formatMediaSnippet(
                            context = modalContext,
                            rawText = message.text,
                            isFromMe = message.isFromMe
                        )

                        Text(
                            text = previewContent,
                            fontSize = 13.5.sp,
                            color = textPrimary,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 18.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Action Grid: Row 1 — Reply & Star stay allowed inside Confidential chat; Copy & Forward hidden when locked
            val isViewOnce = app.platform.client.core.network.api.SovereignChunkCrypto
                .isViewOnceDescriptor(message.text)
            val isBurned = app.platform.client.core.network.api.SovereignChunkCrypto
                .isBurnedViewOnceText(message.text) || message.messageType == "VIEW_ONCE_BURNED"
            val isExpired = message.expiresAt in 1L..System.currentTimeMillis()
            val canRemind = !isViewOnce && !isBurned && !isExpired
            val isConfidentialLocked = isConfidentialChat || message.isConfidential
            val allowCopyAndForward = !isViewOnce && !isConfidentialLocked

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MessageActionButton(
                    icon = Icons.AutoMirrored.Filled.Reply,
                    label = "Reply",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        onDismiss()
                        onReply(message)
                    }
                )

                if (allowCopyAndForward) {
                    MessageActionButton(
                        icon = Icons.AutoMirrored.Filled.Forward,
                        label = "Forward",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onForward(message)
                        }
                    )

                    MessageActionButton(
                        icon = Icons.Default.ContentCopy,
                        label = "Copy",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onCopy(message)
                        }
                    )

                    MessageActionButton(
                        icon = if (message.isStarred) Icons.Default.Star else Icons.Default.StarBorder,
                        label = if (message.isStarred) "Unstar" else "Star",
                        iconTint = if (message.isStarred) Color(0xFFEAB308) else Color(0xFF334155),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onStarToggle(message)
                        }
                    )
                } else if (isConfidentialLocked && !isViewOnce) {
                    MessageActionButton(
                        icon = if (message.isStarred) Icons.Default.Star else Icons.Default.StarBorder,
                        label = if (message.isStarred) "Unstar" else "Star",
                        iconTint = if (message.isStarred) Color(0xFFEAB308) else Color(0xFF334155),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onStarToggle(message)
                        }
                    )
                    MessageActionButton(
                        icon = Icons.Default.PushPin,
                        label = if (message.isPinned) "Unpin" else "Pin",
                        iconTint = if (message.isPinned) primaryTeal else Color(0xFF334155),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onPinToggle(message)
                        }
                    )
                    MessageActionButton(
                        icon = Icons.Default.Info,
                        label = "Info",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onInfo(message)
                        }
                    )
                } else {
                    MessageActionButton(
                        icon = Icons.Default.Info,
                        label = "Info",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onInfo(message)
                        }
                    )
                    MessageActionButton(
                        icon = Icons.Default.DeleteOutline,
                        label = "Delete",
                        iconTint = Color(0xFFDC2626),
                        textColor = Color(0xFFDC2626),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onDeleteClick(message)
                        }
                    )
                    Spacer(modifier = Modifier.weight(1f))
                }
            }

            if (allowCopyAndForward) {
                Spacer(modifier = Modifier.height(16.dp))

                // Action Grid: Row 2 (Pin, Info, Delete)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    MessageActionButton(
                        icon = Icons.Default.PushPin,
                        label = if (message.isPinned) "Unpin" else "Pin",
                        iconTint = if (message.isPinned) primaryTeal else Color(0xFF334155),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onPinToggle(message)
                        }
                    )

                    MessageActionButton(
                        icon = Icons.Default.Info,
                        label = "Info",
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onInfo(message)
                        }
                    )

                    MessageActionButton(
                        icon = Icons.Default.DeleteOutline,
                        label = "Delete",
                        iconTint = Color(0xFFDC2626),
                        textColor = Color(0xFFDC2626),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onDeleteClick(message)
                        }
                    )

                    if (canRemind) {
                        MessageActionButton(
                            icon = Icons.Default.Alarm,
                            label = if (hasReminder) "Edit alert" else "Remind me",
                            iconTint = if (hasReminder) primaryTeal else Color(0xFF334155),
                            textColor = if (hasReminder) primaryTeal else Color(0xFF334155),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onDismiss()
                                onRemindClick(message)
                            }
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            } else if (isConfidentialLocked && !isViewOnce) {
                Spacer(modifier = Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    MessageActionButton(
                        icon = Icons.Default.DeleteOutline,
                        label = "Delete",
                        iconTint = Color(0xFFDC2626),
                        textColor = Color(0xFFDC2626),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onDismiss()
                            onDeleteClick(message)
                        }
                    )
                    if (canRemind) {
                        MessageActionButton(
                            icon = Icons.Default.Alarm,
                            label = if (hasReminder) "Edit alert" else "Remind me",
                            iconTint = if (hasReminder) primaryTeal else Color(0xFF334155),
                            textColor = if (hasReminder) primaryTeal else Color(0xFF334155),
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onDismiss()
                                onRemindClick(message)
                            }
                        )
                        Spacer(modifier = Modifier.weight(2f))
                    } else {
                        Spacer(modifier = Modifier.weight(3f))
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = textSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Confidential chat • Copying and forwarding are turned off",
                        fontSize = 11.5.sp,
                        color = textSecondary
                    )
                }
            }
        }
        }
    }
}

/**
 * Individual action button card inside the message action modal.
 */
@Composable
private fun MessageActionButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    iconTint: Color = Color(0xFF334155),
    textColor: Color = Color(0xFF334155),
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Surface(
            modifier = Modifier.size(44.dp),
            shape = CircleShape,
            color = Color(0xFFF1F5F9)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = iconTint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * WhatsApp-Style Delete Message Confirmation Dialog.
 * Offers "Delete for everyone" vs "Delete for me" if outgoing, or "Delete for me" if incoming.
 */
@Composable
fun DeleteMessageConfirmationDialog(
    isOpen: Boolean,
    message: ChatMessage?,
    onDismiss: () -> Unit,
    onDeleteForMe: (ChatMessage) -> Unit,
    onDeleteForEveryone: (ChatMessage) -> Unit
) {
    val activeMessage = message ?: return
    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Delete message?",
        subtitle = if (activeMessage.isFromMe) {
            "Choose whether to remove for everyone or only on this device"
        } else {
            "Remove this message from your local chat history"
        },
        icon = Icons.Default.Delete,
        iconTint = Color(0xFFDC2626),
        iconBgColor = Color(0xFFFEF2F2)
    ) {
        val metrics = LithoqMetrics
        if (activeMessage.isFromMe) {
            Button(
                onClick = {
                    onDismiss()
                    onDeleteForEveryone(activeMessage)
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = metrics.smallButtonMinHeight),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
            ) {
                Text("Delete for everyone", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
        OutlinedButton(
            onClick = {
                onDismiss()
                onDeleteForMe(activeMessage)
            },
            modifier = Modifier.fillMaxWidth().heightIn(min = metrics.smallButtonMinHeight),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, Color(0xFF1E758C))
        ) {
            Text("Delete for me", color = Color(0xFF1E758C), fontWeight = FontWeight.Bold)
        }
        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = metrics.smallButtonMinHeight),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text("Cancel", color = Color(0xFF64748B), fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * Message Information Bottom Sheet showing delivery timestamps and encryption status.
 */
@Composable
fun MessageInfoDialog(
    isOpen: Boolean,
    message: ChatMessage?,
    onDismiss: () -> Unit
) {
    val activeMessage = message ?: return
    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Message Info",
        icon = Icons.Default.Info
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFFF8FAFC),
            border = BorderStroke(0.8.dp, Color(0xFFE2E8F0)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = app.platform.client.ui.screens.chat.components.ChatFileHelper.formatMediaSnippet(
                    context = androidx.compose.ui.platform.LocalContext.current,
                    rawText = activeMessage.text,
                    isFromMe = activeMessage.isFromMe
                ),
                fontSize = 13.sp,
                color = Color(0xFF1E293B),
                modifier = Modifier.padding(12.dp),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }

        InfoRow(
            label = "Sent",
            value = activeMessage.timestamp,
            icon = Icons.Default.Done,
            tint = Color(0xFF64748B)
        )

        InfoRow(
            label = "Status",
            value = if (activeMessage.isRead) "Read" else if (activeMessage.isDelivered) "Delivered" else "Sent",
            icon = if (activeMessage.isDelivered) Icons.Default.DoneAll else Icons.Default.Done,
            tint = if (activeMessage.isRead) Color(0xFF38BDF8) else Color(0xFF64748B)
        )

        InfoRow(
            label = "Encryption",
            value = "Post-Quantum E2EE (ML-KEM-1024)",
            icon = Icons.Default.Lock,
            tint = Color(0xFF059669)
        )

        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.smallButtonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E758C))
        ) {
            Text("Close", color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
    icon: ImageVector,
    tint: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 12.5.sp,
                color = Color(0xFF64748B)
            )
        }
        Text(
            text = value,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF0F172A)
        )
    }
}
