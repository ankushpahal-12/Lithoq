package app.platform.client.ui.screens.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.settings.components.SecureModalWindowEffect

/**
 * Shared explanation sheet for Confidential chat (opened from chat header badge or settings).
 * Uses everyday WhatsApp-style language while summarizing what is restricted and what still works.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfidentialChatInfoSheet(
    isOpen: Boolean,
    isConfidential: Boolean,
    isGroup: Boolean,
    canToggle: Boolean,
    onTurnOnRequested: () -> Unit = {},
    onTurnOffRequested: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!isOpen) return

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        SecureModalWindowEffect()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isConfidential) "Confidential chat is on" else "Confidential chat",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                    Text(
                        text = if (isConfidential) {
                            "Messages and media stay in this chat"
                        } else {
                            "New messages allow copying and saving"
                        },
                        fontSize = 13.sp,
                        color = textSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            ConfidentialRuleRow(
                icon = Icons.Default.VisibilityOff,
                text = "Copying text, forwarding, and saving media to your phone are turned off.",
                tint = primaryTeal,
                textColor = textPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))
            ConfidentialRuleRow(
                icon = Icons.Default.Star,
                text = "You can still reply to and star messages inside this chat.",
                tint = primaryTeal,
                textColor = textPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))
            ConfidentialRuleRow(
                icon = Icons.Default.Lock,
                text = "If turned off later, only new messages can be copied, forwarded, or saved — earlier ones stay protected.",
                tint = primaryTeal,
                textColor = textPrimary
            )

            if (isGroup && !canToggle) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Only group admins can change this setting.",
                    fontSize = 12.5.sp,
                    color = textSecondary
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            if (!isConfidential && canToggle) {
                Button(
                    onClick = {
                        onTurnOnRequested()
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Turn on Confidential chat",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                ) {
                    Text(
                        text = "Not now",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = textSecondary
                    )
                }
            } else {
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Got it",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (isConfidential && canToggle) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onTurnOffRequested()
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                    ) {
                        Text(
                            text = "Turn off for new messages",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFDC2626)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/**
 * Shared confirmation sheet shown before turning Confidential chat OFF.
 * Reinforces Opinion 1: unlocking applies only to future messages while past locked items stay protected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TurnOffConfidentialConfirmationSheet(
    isOpen: Boolean,
    onConfirmTurnOff: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!isOpen) return

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        SecureModalWindowEffect()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(tealSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "Turn off Confidential chat?",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Only new messages can be copied, forwarded, or saved. Earlier messages stay protected.",
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = textSecondary
            )

            Spacer(modifier = Modifier.height(22.dp))

            Button(
                onClick = {
                    onConfirmTurnOff()
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(
                    text = "Turn off for new messages",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                Text(
                    text = "Keep on",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = primaryTeal
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
        }
    }
}

@Composable
private fun ConfidentialRuleRow(
    icon: ImageVector,
    text: String,
    tint: Color,
    textColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .padding(top = 2.dp)
                .size(18.dp)
        )
        Text(
            text = text,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = textColor,
            modifier = Modifier.weight(1f)
        )
    }
}
