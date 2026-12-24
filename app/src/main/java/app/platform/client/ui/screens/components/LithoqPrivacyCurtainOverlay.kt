package app.platform.client.ui.screens.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.security.privacy.PrivacyCurtainReason

/**
 * Full-screen hardware/OS-level Privacy Curtain rendered immediately whenever Lithoq detects
 * unauthorized split-screen/multi-window sharing or external window focus loss (such as
 * notification shade pull-down, assistant overlays, or floating system panels).
 */
@Composable
fun LithoqPrivacyCurtainOverlay(
    reason: PrivacyCurtainReason,
    modifier: Modifier = Modifier
) {
    if (reason == PrivacyCurtainReason.NONE) return

    val interactionSource = remember { MutableInteractionSource() }
    val bgBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                Color(0xFF0A1220),
                Color(0xFF102238),
                Color(0xFF09111E)
            )
        )
    }

    val isSplitScreen = reason == PrivacyCurtainReason.MULTI_WINDOW_SPLIT_SCREEN
    val title = if (isSplitScreen) {
        "Split-Screen & Multi-Window Blocked"
    } else {
        "Lithoq Privacy Curtain Active"
    }
    val subtitle = if (isSplitScreen) {
        "For your security, Lithoq conceals all screens when sharing display space with another app. Return Lithoq to full screen to continue."
    } else {
        "Sensitive chats and encrypted screens automatically conceal while an external overlay or notification panel holds focus."
    }
    val badgeText = if (isSplitScreen) {
        "MULTI-WINDOW LOCK ENFORCED"
    } else {
        "WINDOW FOCUS SHIELD ACTIVE"
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(bgBrush)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {}
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF14B8A6).copy(alpha = 0.14f))
                    .border(1.dp, Color(0xFF2DD4BF).copy(alpha = 0.38f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = title,
                    tint = Color(0xFF5EEAD4),
                    modifier = Modifier.size(32.dp)
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0xFF1E758C).copy(alpha = 0.22f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    Color(0xFF38BDF8).copy(alpha = 0.30f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = Color(0xFF5EEAD4),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = badgeText,
                        color = Color(0xFFCCFBF1),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = title,
                color = Color(0xFFF8FAFC),
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = subtitle,
                color = Color(0xFFCBD5E1),
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                textAlign = TextAlign.Center
            )
        }
    }
}
