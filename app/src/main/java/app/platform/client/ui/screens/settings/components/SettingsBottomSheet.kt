package app.platform.client.ui.screens.settings.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.privacy.WindowFocusPrivacyGuard

/**
 * Hardens the host Android [android.view.Window] of any Compose `ModalBottomSheet` or `Dialog`
 * with `FLAG_SECURE`, non-system overlay hiding (API 31+), `filterTouchesWhenObscured`,
 * obscured-touch window filtering, and window-focus tracking for the privacy curtain.
 */
@Composable
fun SecureModalWindowEffect() {
    val view = LocalView.current
    val dialogWindow = androidx.compose.runtime.remember(view) {
        generateSequence(view) { it.parent as? android.view.View }
            .firstNotNullOfOrNull { it as? DialogWindowProvider }
            ?.window
    }
    SideEffect {
        DisplayPrivacyShield.secureModalWindow(dialogWindow)
        WindowFocusPrivacyGuard.syncWindowFocus(dialogWindow)
    }
    androidx.compose.runtime.DisposableEffect(dialogWindow) {
        onDispose {
            DisplayPrivacyShield.releaseModalWindow(dialogWindow)
        }
    }
}

/**
 * Tracks window focus for Compose `DropdownMenu` / `Popup` containers so opening an in-app
 * overflow menu does not prematurely trigger [WindowFocusPrivacyGuard]'s external-focus curtain.
 */
@Composable
fun TrackPopupWindowFocusEffect() {
    val view = LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        WindowFocusPrivacyGuard.onPopupFocusChanged(view, view.hasWindowFocus())
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            WindowFocusPrivacyGuard.onPopupFocusChanged(view, hasFocus)
        }
        val initialObserver = view.viewTreeObserver
        if (initialObserver.isAlive) {
            initialObserver.addOnWindowFocusChangeListener(listener)
        }
        onDispose {
            val liveObserver = view.viewTreeObserver
            if (liveObserver.isAlive) {
                liveObserver.removeOnWindowFocusChangeListener(listener)
            } else if (initialObserver.isAlive) {
                initialObserver.removeOnWindowFocusChangeListener(listener)
            }
            WindowFocusPrivacyGuard.releasePopup(view)
        }
    }
}

/**
 * Shared sticky edge-to-edge white top header used across Settings and its dedicated sub-screens.
 */
@Composable
fun SettingsStickyTopBar(
    title: String,
    subtitle: String? = null,
    onBackClick: () -> Unit,
    trailingContent: @Composable RowScope.() -> Unit = {}
) {
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RectangleShape,
        color = Color.White,
        shadowElevation = 2.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBackClick) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = textPrimary
                    )
                }
                Spacer(modifier = Modifier.width(2.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = textPrimary,
                        fontSize = 18.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-0.3).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            color = textSecondary,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = trailingContent
                )
            }
            HorizontalDivider(thickness = 1.dp, color = borderLight)
        }
    }
}

/**
 * Shared bottom-to-up ModalBottomSheet container for all Settings dialogs and confirmations.
 * Guarantees full-expansion bottom-to-up entry, drag handle, consistent close affordance,
 * scrollability, navigation-bar clearance, and IME keyboard padding.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = Color(0xFF1E758C),
    iconBgColor: Color = Color(0xFFE6F4F8),
    isDismissBlocked: Boolean = false,
    containerColor: Color = Color.White,
    headerBackgroundColor: Color = containerColor,
    dividerColor: Color = Color(0xFFE2E8F0),
    titleColor: Color = Color(0xFF0F172A),
    subtitleColor: Color = Color(0xFF64748B),
    closeBgColor: Color = Color(0xFFF1F5F9),
    closeTint: Color = Color(0xFF475569),
    dragHandleColor: Color = Color(0xFFCBD5E1),
    headerBadgeText: String? = null,
    headerBadgeBg: Color = iconBgColor,
    headerBadgeTextColor: Color = iconTint,
    footerContent: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (!isOpen) return

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { targetValue -> targetValue != SheetValue.Hidden || !isDismissBlocked }
    )

    ModalBottomSheet(
        onDismissRequest = { if (!isDismissBlocked) onDismiss() },
        sheetState = sheetState,
        sheetGesturesEnabled = !isDismissBlocked,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !isDismissBlocked,
            shouldDismissOnClickOutside = !isDismissBlocked
        ),
        containerColor = containerColor,
        scrimColor = Color.Black.copy(alpha = 0.62f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(dragHandleColor)
            )
        }
    ) {
        SecureModalWindowEffect()
        val metrics = app.platform.client.ui.theme.LithoqMetrics
        Column(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .then(app.platform.client.ui.theme.lithoqMaxWidth(metrics.maxSheetWidth))
                .navigationBarsPadding()
                .imePadding()
        ) {
            Surface(
                color = headerBackgroundColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = metrics.modalPaddingH, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (icon != null) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(iconBgColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = iconTint,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = title,
                                fontSize = 17.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = titleColor,
                                letterSpacing = (-0.2).sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!headerBadgeText.isNullOrBlank()) {
                                Surface(
                                    color = headerBadgeBg,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        text = headerBadgeText,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = headerBadgeTextColor
                                    )
                                }
                            } else if (!subtitle.isNullOrBlank()) {
                                Text(
                                    text = subtitle,
                                    fontSize = 12.sp,
                                    color = subtitleColor,
                                    lineHeight = 16.sp
                                )
                            }
                        }

                        IconButton(
                            onClick = { if (!isDismissBlocked) onDismiss() },
                            enabled = !isDismissBlocked,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(closeBgColor)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = closeTint,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    HorizontalDivider(color = dividerColor, thickness = 1.dp)
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content
            )

            if (footerContent != null) {
                HorizontalDivider(color = dividerColor, thickness = 1.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = metrics.modalPaddingH, vertical = 12.dp),
                    content = footerContent
                )
            } else {
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

/**
 * Cardless inline status / error notice used inside Settings bottom sheets and sub-screens.
 */
@Composable
fun SettingsCalloutBanner(
    message: String,
    containerColor: Color,
    borderColor: Color,
    textColor: Color
) {
    Text(
        text = message,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        fontSize = 12.sp,
        color = textColor,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    )
}
