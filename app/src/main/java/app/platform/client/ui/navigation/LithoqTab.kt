package app.platform.client.ui.navigation

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Sovereign navigation tabs for Lithoq (WhatsApp-familiar structure).
 */
enum class LithoqTab(
    val title: String,
    val icon: ImageVector,
    val contentDescription: String
) {
    CHATS(
        title = "Chats",
        icon = Icons.AutoMirrored.Filled.Chat,
        contentDescription = "Post-Quantum Encrypted Conversations"
    ),
    CALLS(
        title = "Calls",
        icon = Icons.Default.Call,
        contentDescription = "Encrypted Voice and Video Calls"
    ),
    CONTACTS(
        title = "Contacts",
        icon = Icons.Default.People,
        contentDescription = "Zero-Knowledge OPRF Blinded Contacts"
    ),
    PROFILE(
        title = "Profile",
        icon = Icons.Default.Person,
        contentDescription = "Sovereign Identity and Account Profile"
    )
}

/**
 * Floating Island Navigation Bar.
 * Renders edge-to-edge floating pill with shadow, unread count badge, and animated tab selection.
 */
@Composable
fun LithoqBottomBar(
    selectedTab: LithoqTab,
    totalUnread: Int,
    onTabSelect: (LithoqTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)

    val metrics = LithoqMetrics

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = metrics.bottomBarPaddingH)
            .padding(top = 4.dp, bottom = if (metrics.isCompactHeight) 8.dp else 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .responsiveMaxWidth(metrics.maxFormWidth)
                .heightIn(min = metrics.bottomBarHeight)
                .shadow(12.dp, RoundedCornerShape(32.dp)),
            shape = RoundedCornerShape(32.dp),
            color = cardWhite,
            border = BorderStroke(0.8.dp, borderLight)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = if (metrics.isNarrow) 6.dp else 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                LithoqTab.entries.forEach { tab ->
                    val isSelected = selectedTab == tab
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (isSelected) primaryTeal.copy(alpha = 0.12f) else Color.Transparent
                            )
                            .animateContentSize(
                                spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            )
                            .clickable { onTabSelect(tab) }
                            .padding(
                                horizontal = if (metrics.isNarrow) 10.dp else 14.dp,
                                vertical = if (metrics.isNarrow) 7.dp else 8.dp
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (metrics.isNarrow) 4.dp else 6.dp)
                        ) {
                            BadgedBox(
                                badge = {
                                    if (tab == LithoqTab.CHATS && totalUnread > 0) {
                                        Badge(
                                            containerColor = primaryTeal,
                                            contentColor = Color.White
                                        ) {
                                            Text(
                                                text = totalUnread.toString(),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.contentDescription,
                                    tint = if (isSelected) primaryTeal else textSecondary,
                                    modifier = Modifier.size(if (metrics.isNarrow) 20.dp else 22.dp)
                                )
                            }

                            if (isSelected) {
                                Text(
                                    text = tab.title,
                                    fontSize = if (metrics.isNarrow) 12.sp else 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = primaryTeal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
