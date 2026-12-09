package app.platform.client.ui.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
 * Primary navigation tabs for Lithoq.
 */
enum class LithoqTab(
    val title: String,
    val icon: ImageVector,
    val contentDescription: String
) {
    CHATS(
        title = "Chats",
        icon = Icons.AutoMirrored.Filled.Chat,
        contentDescription = "Chats"
    ),
    CALLS(
        title = "Calls",
        icon = Icons.Default.Call,
        contentDescription = "Calls"
    ),
    CONTACTS(
        title = "Contacts",
        icon = Icons.Default.People,
        contentDescription = "Contacts"
    ),
    PROFILE(
        title = "Profile",
        icon = Icons.Default.Person,
        contentDescription = "Profile"
    )
}

/**
 * Floating Island Navigation Bar.
 * Equal-width stable tab slots keep icons anchored cleanly across selection changes.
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
            .padding(top = 4.dp, bottom = if (metrics.isCompactHeight) 8.dp else 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier
                .responsiveMaxWidth(metrics.maxFormWidth)
                .heightIn(min = metrics.bottomBarHeight)
                .shadow(6.dp, RoundedCornerShape(28.dp)),
            shape = RoundedCornerShape(28.dp),
            color = cardWhite,
            border = BorderStroke(0.6.dp, borderLight)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LithoqTab.entries.forEach { tab ->
                    val isSelected = selectedTab == tab
                    val pillBg by animateColorAsState(
                        targetValue = if (isSelected) Color(0xFFE6F4F8) else Color.Transparent,
                        animationSpec = tween(durationMillis = 160),
                        label = "BottomTabPill"
                    )
                    val tintColor by animateColorAsState(
                        targetValue = if (isSelected) primaryTeal else textSecondary,
                        animationSpec = tween(durationMillis = 160),
                        label = "BottomTabTint"
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(22.dp))
                            .background(pillBg)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { onTabSelect(tab) }
                            )
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            BadgedBox(
                                badge = {
                                    if (tab == LithoqTab.CHATS && totalUnread > 0) {
                                        Badge(
                                            containerColor = primaryTeal,
                                            contentColor = Color.White
                                        ) {
                                            Text(
                                                text = if (totalUnread > 99) "99+" else totalUnread.toString(),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 9.5.sp
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = tab.icon,
                                    contentDescription = tab.contentDescription,
                                    tint = tintColor,
                                    modifier = Modifier.size(if (metrics.isNarrow) 20.dp else 21.dp)
                                )
                            }

                            Text(
                                text = tab.title,
                                fontSize = if (metrics.isNarrow) 10.5.sp else 11.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = tintColor,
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
