package app.platform.client.ui.screens.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScheduleSend
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * WhatsApp-style Three-Dot Overflow Menu for direct and group chat screens.
 * Anchored to the top-right `⋮` icon, providing direct access to Search,
 * Starred Messages, Contact/Group Info, Media, Mute, and Clear Chat.
 */
@Composable
fun ThreeDotOverflowMenu(
    isExpanded: Boolean,
    onDismissRequest: () -> Unit,
    onToggleMenu: () -> Unit,
    onSearchClick: () -> Unit,
    onStarredMessagesClick: () -> Unit,
    onContactOrGroupInfoClick: () -> Unit,
    onMediaClick: () -> Unit = {},
    onMuteClick: () -> Unit = {},
    onClearChatClick: () -> Unit = {},
    isGroup: Boolean = false,
    isMuted: Boolean = false,
    isConfidential: Boolean = false,
    isBlocked: Boolean = false,
    peerDisplayName: String = "",
    onConfidentialClick: () -> Unit = {},
    onBlockToggleClick: () -> Unit = {},
    reminderCount: Int = 0,
    onRemindersClick: () -> Unit = {},
    scheduledCount: Int = 0,
    onScheduledMessagesClick: () -> Unit = {},
    primaryTeal: Color = Color(0xFF1E758C),
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    Box {
        IconButton(onClick = onToggleMenu) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "More options",
                tint = textPrimary
            )
        }

        MaterialTheme(
            shapes = MaterialTheme.shapes.copy(extraSmall = RoundedCornerShape(12.dp))
        ) {
            DropdownMenu(
                expanded = isExpanded,
                onDismissRequest = onDismissRequest,
                offset = DpOffset(x = 0.dp, y = 4.dp),
                modifier = Modifier.background(cardWhite)
            ) {
                app.platform.client.ui.screens.settings.components.TrackPopupWindowFocusEffect()
                // 1. Search in conversation
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Search",
                            fontSize = 14.sp,
                            color = textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search",
                            tint = textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onSearchClick()
                    }
                )

                // 2. Starred messages
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Starred messages",
                            fontSize = 14.sp,
                            color = textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = "Starred messages",
                            tint = Color(0xFFEAB308),
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onStarredMessagesClick()
                    }
                )

                // 2B. Saved message reminders
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (reminderCount > 0) "Reminders ($reminderCount)" else "Reminders",
                            fontSize = 14.sp,
                            color = if (reminderCount > 0) primaryTeal else textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Alarm,
                            contentDescription = "Reminders",
                            tint = if (reminderCount > 0) primaryTeal else textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onRemindersClick()
                    }
                )

                // 2C. Recurring Scheduled Messages
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (scheduledCount > 0) "Scheduled messages ($scheduledCount)" else "Scheduled messages",
                            fontSize = 14.sp,
                            color = if (scheduledCount > 0) primaryTeal else textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ScheduleSend,
                            contentDescription = "Scheduled messages",
                            tint = if (scheduledCount > 0) primaryTeal else textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onScheduledMessagesClick()
                    }
                )

                // 3. Contact or Group info
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isGroup) "Group info" else "User profile",
                            fontSize = 14.sp,
                            color = textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isGroup) Icons.Default.Groups else Icons.Default.Info,
                            contentDescription = "Info",
                            tint = textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onContactOrGroupInfoClick()
                    }
                )

                // 4. Media, links, and docs
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Media, links, and docs",
                            fontSize = 14.sp,
                            color = textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.PermMedia,
                            contentDescription = "Media",
                            tint = textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onMediaClick()
                    }
                )

                // 5. Mute notifications
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isMuted) "Unmute notifications" else "Mute notifications",
                            fontSize = 14.sp,
                            color = textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isMuted) Icons.Default.NotificationsActive else Icons.Default.NotificationsOff,
                            contentDescription = "Mute",
                            tint = textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onMuteClick()
                    }
                )

                // 6. Confidential chat
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isConfidential) "Confidential chat • On" else "Confidential chat",
                            fontSize = 14.sp,
                            color = if (isConfidential) primaryTeal else textPrimary
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Confidential chat",
                            tint = if (isConfidential) primaryTeal else textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onConfidentialClick()
                    }
                )

                HorizontalDivider(color = borderLight.copy(alpha = 0.8f))

                if (!isGroup) {
                    val blockLabel = if (isBlocked) {
                        "Unblock ${peerDisplayName.ifBlank { "user" }}"
                    } else {
                        "Block ${peerDisplayName.ifBlank { "user" }}"
                    }
                    val actionColor = if (isBlocked) primaryTeal else Color(0xFFDC2626)
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = blockLabel,
                                fontSize = 14.sp,
                                color = actionColor
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (isBlocked) Icons.Default.CheckCircle else Icons.Default.Block,
                                contentDescription = blockLabel,
                                tint = actionColor,
                                modifier = Modifier.size(19.dp)
                            )
                        },
                        onClick = {
                            onDismissRequest()
                            onBlockToggleClick()
                        }
                    )
                }

                // 6. Clear chat
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Clear chat",
                            fontSize = 14.sp,
                            color = Color(0xFFDC2626)
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Clear chat",
                            tint = Color(0xFFDC2626),
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    onClick = {
                        onDismissRequest()
                        onClearChatClick()
                    }
                )
            }
        }
    }
}
