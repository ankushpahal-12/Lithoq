package app.platform.client.ui.screens.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.text.LithoqMentionMatcher
import app.platform.client.core.text.LithoqMentionSpan
import app.platform.client.core.text.MentionSuggestion
import app.platform.client.core.text.MentionTargetType
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.chat.components.group.GroupRole
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet

data class BubbleMentionHitSpan(
    val start: Int,
    val end: Int,
    val targetType: MentionTargetType,
    val targetAccountId: String,
    val targetUsername: String
)

private data class MentionChipPalette(
    val textColor: Color,
    val backgroundColor: Color,
    val fontWeight: FontWeight
)

private fun resolveMentionChipPalette(
    targetType: MentionTargetType,
    targetsViewer: Boolean
): MentionChipPalette = when (targetType) {
    MentionTargetType.EVERYONE -> MentionChipPalette(
        textColor = Color(0xFF92400E),
        backgroundColor = Color(0xFFFEF3C7),
        fontWeight = FontWeight.Bold
    )
    MentionTargetType.OWNER,
    MentionTargetType.ADMINS -> if (targetsViewer) {
        MentionChipPalette(
            textColor = Color(0xFF0F766E),
            backgroundColor = Color(0xFFCCFBF1),
            fontWeight = FontWeight.Bold
        )
    } else {
        MentionChipPalette(
            textColor = Color(0xFF1E758C),
            backgroundColor = Color(0xFFE6F4F8),
            fontWeight = FontWeight.SemiBold
        )
    }
    MentionTargetType.USER -> if (targetsViewer) {
        MentionChipPalette(
            textColor = Color(0xFF0E7490),
            backgroundColor = Color(0xFFBAE6FD),
            fontWeight = FontWeight.Bold
        )
    } else {
        MentionChipPalette(
            textColor = Color(0xFF1E758C),
            backgroundColor = Color(0xFFE6F4F8),
            fontWeight = FontWeight.SemiBold
        )
    }
}

/**
 * Shared visual styler for `@mention` spans across both the live composer and rendered message bubbles.
 */
fun AnnotatedString.Builder.applyLithoqMentionSpans(
    mentions: List<LithoqMentionSpan>,
    textLength: Int,
    isGroup: Boolean = true,
    viewerAccountId: String? = null,
    viewerUsername: String? = null,
    viewerGroupRole: String? = null,
    highlightViewerMatches: Boolean = false
): List<BubbleMentionHitSpan> {
    if (mentions.isEmpty() || textLength <= 0) return emptyList()
    val hitSpans = ArrayList<BubbleMentionHitSpan>(mentions.size)
    for (mention in mentions) {
        val start = mention.start.coerceIn(0, textLength)
        val end = mention.end.coerceIn(0, textLength)
        if (end <= start) continue

        val targetsViewer = highlightViewerMatches && LithoqMentionMatcher.doesMentionTargetViewer(
            mentions = listOf(mention),
            viewerAccountId = viewerAccountId,
            viewerUsername = viewerUsername,
            viewerGroupRole = viewerGroupRole,
            isGroup = isGroup,
            isOutgoing = false
        )
        val palette = resolveMentionChipPalette(mention.targetType, targetsViewer)
        addStyle(
            style = SpanStyle(
                color = palette.textColor,
                background = palette.backgroundColor,
                fontWeight = palette.fontWeight
            ),
            start = start,
            end = end
        )
        hitSpans.add(
            BubbleMentionHitSpan(
                start = start,
                end = end,
                targetType = mention.targetType,
                targetAccountId = mention.targetAccountId,
                targetUsername = mention.targetUsername
            )
        )
    }
    return hitSpans
}

/**
 * Compact `@` autocomplete strip displayed above the chat composer when typing `@...` in groups.
 */
@Composable
fun MentionSuggestionStrip(
    visible: Boolean,
    suggestions: List<MentionSuggestion>,
    onSelectSuggestion: (MentionSuggestion) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    primaryTeal: Color = Color(0xFF1E758C),
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF0F172A),
    textSecondary: Color = Color(0xFF64748B)
) {
    AnimatedVisibility(
        visible = visible && suggestions.isNotEmpty(),
        enter = fadeIn(tween(150)) + expandVertically(tween(180)),
        exit = fadeOut(tween(120)) + shrinkVertically(tween(140)),
        modifier = modifier
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = RoundedCornerShape(18.dp),
            color = cardWhite,
            border = BorderStroke(0.75.dp, Color(0xFFDCE7EE)),
            shadowElevation = 4.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "MENTION MEMBER OR ROLE",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.7.sp,
                        color = primaryTeal
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(26.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss mentions",
                            tint = textSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                HorizontalDivider(color = Color(0xFFF1F5F9), thickness = 0.7.dp)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 210.dp)
                ) {
                    items(suggestions, key = { it.id }) { suggestion ->
                        MentionSuggestionRow(
                            suggestion = suggestion,
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            onClick = { onSelectSuggestion(suggestion) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MentionSuggestionRow(
    suggestion: MentionSuggestion,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    onClick: () -> Unit
) {
    val isGroupBroadcast = suggestion.targetType != MentionTargetType.USER
    val badgeBg = Color(suggestion.avatarBgColor)
    val badgeFg = Color(suggestion.avatarTextColor)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!isGroupBroadcast && suggestion.targetAccountId.isNotBlank()) {
            SovereignCircularAvatar(
                identifier = suggestion.targetAccountId,
                initials = suggestion.initials.ifBlank { suggestion.targetUsername.take(2).uppercase() },
                localPath = null,
                size = 34.dp,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        } else {
            val icon = when (suggestion.targetType) {
                MentionTargetType.EVERYONE -> Icons.Default.Groups
                MentionTargetType.OWNER -> Icons.Default.VerifiedUser
                MentionTargetType.ADMINS -> Icons.Default.Shield
                MentionTargetType.USER -> Icons.Default.AlternateEmail
            }
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(badgeBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = badgeFg,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = suggestion.displayTitle,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = suggestion.subtitle,
                fontSize = 11.5.sp,
                color = textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (suggestion.roleLabel.isNotBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (suggestion.targetType == MentionTargetType.EVERYONE) {
                    Color(0xFFFEF3C7)
                } else {
                    Color(0xFFE6F4F8)
                }
            ) {
                Text(
                    text = suggestion.roleLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (suggestion.targetType == MentionTargetType.EVERYONE) {
                        Color(0xFF92400E)
                    } else {
                        primaryTeal
                    },
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
    }
}

/**
 * Floating `@` jump pill displayed in group chats whenever unread messages mention the viewer.
 */
@Composable
fun UnreadMentionJumpFab(
    unreadMentionCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primaryTeal: Color = Color(0xFF1E758C),
    cardWhite: Color = Color(0xFFFFFFFF)
) {
    AnimatedVisibility(
        visible = unreadMentionCount > 0,
        enter = scaleIn() + fadeIn(),
        exit = scaleOut() + fadeOut(),
        modifier = modifier
    ) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(999.dp),
            color = cardWhite,
            shadowElevation = 4.dp,
            border = BorderStroke(1.dp, primaryTeal.copy(alpha = 0.28f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = "@",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = primaryTeal
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(primaryTeal)
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (unreadMentionCount > 99) "99+" else unreadMentionCount.toString(),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

/**
 * Clean profile preview sheet shown when tapping an `@member` or `@owner` mention chip inside a bubble.
 */
@Composable
fun TappedMentionMemberSheet(
    member: GroupMemberItem?,
    viewerAccountId: String,
    isBlocked: Boolean,
    onDismiss: () -> Unit,
    onOpenProfile: (GroupMemberItem) -> Unit,
    primaryTeal: Color = Color(0xFF1E758C),
    textPrimary: Color = Color(0xFF0F172A),
    textSecondary: Color = Color(0xFF64748B)
) {
    val activeMember = member ?: return
    val isSelf = activeMember.id == "self" ||
        (viewerAccountId.isNotBlank() && activeMember.id.equals(viewerAccountId, ignoreCase = true))
    val cleanHandle = activeMember.username.trim().let {
        when {
            it.isBlank() -> ""
            it.startsWith("@") -> it
            else -> "@$it"
        }
    }
    val roleLabel = when (activeMember.role) {
        GroupRole.OWNER -> "Group Owner"
        GroupRole.ADMIN -> "Group Admin"
        GroupRole.MEMBER -> "Member"
    }

    SettingsBottomSheet(
        isOpen = true,
        onDismiss = onDismiss,
        title = activeMember.name,
        subtitle = listOfNotNull(cleanHandle.takeIf { it.isNotBlank() }, roleLabel).joinToString(" • "),
        icon = Icons.Default.AlternateEmail,
        iconTint = primaryTeal,
        iconBgColor = Color(0xFFE6F4F8),
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 46.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Close", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                if (!isSelf) {
                    Button(
                        onClick = {
                            onDismiss()
                            onOpenProfile(activeMember)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 46.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                    ) {
                        Text("View Profile", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SovereignCircularAvatar(
                identifier = activeMember.id,
                initials = activeMember.initials.ifBlank { activeMember.name.take(2).uppercase() },
                localPath = null,
                size = 48.dp,
                fontSize = 15.sp,
                isHidden = isBlocked,
                fontWeight = FontWeight.SemiBold
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isSelf) "This is you in this group" else activeMember.name,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary
                )
                if (cleanHandle.isNotBlank()) {
                    Text(
                        text = cleanHandle,
                        fontSize = 12.5.sp,
                        color = textSecondary
                    )
                }
            }
            if (isBlocked) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color(0xFFFEE2E2)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Block,
                            contentDescription = null,
                            tint = Color(0xFFB91C1C),
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "Blocked",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFB91C1C)
                        )
                    }
                }
            }
        }
    }
}
