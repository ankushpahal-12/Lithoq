package app.platform.client.ui.screens.chat.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.theme.LithoqMotion

/**
 * Animated in-chat search top bar replacing the conversation header during search mode.
 * Uses tactile arrow navigation, focus-reactive synthetic search capsule, animated match counter,
 * and Up/Down jumping through matched messages.
 */
@Composable
fun SearchMessageTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    matchCount: Int,
    currentMatchIndex: Int,
    onPreviousMatch: () -> Unit,
    onNextMatch: () -> Unit,
    onCloseSearch: () -> Unit,
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)

    LaunchedEffect(Unit) {
        try {
            focusRequester.requestFocus()
        } catch (_: Throwable) {}
    }

    val pillBg by animateColorAsState(
        targetValue = if (isFocused) Color.White else Color(0xFFF1F5F9),
        animationSpec = tween(220, easing = LithoqMotion.StandardEasing),
        label = "InChatSearchPillBg"
    )
    val pillBorder by animateColorAsState(
        targetValue = when {
            isFocused -> primaryTeal.copy(alpha = 0.72f)
            query.isNotEmpty() -> primaryTeal.copy(alpha = 0.35f)
            else -> borderLight.copy(alpha = 0.75f)
        },
        animationSpec = tween(220, easing = LithoqMotion.StandardEasing),
        label = "InChatSearchPillBorder"
    )
    val searchIconTint by animateColorAsState(
        targetValue = if (isFocused || query.isNotEmpty()) primaryTeal else textSecondary,
        animationSpec = tween(200),
        label = "InChatSearchIconTint"
    )
    val searchIconScale by animateFloatAsState(
        targetValue = if (isFocused) 1.08f else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "InChatSearchIconScale"
    )
    val barShadow by animateDpAsState(
        targetValue = if (isFocused || query.isNotEmpty()) 4.dp else 2.dp,
        animationSpec = tween(220),
        label = "InChatSearchBarShadow"
    )

    Surface(
        color = cardWhite,
        shadowElevation = barShadow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .heightIn(min = 64.dp)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Tactile Arrow Back Button
            IconButton(
                onClick = onCloseSearch,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFF1F5F9))
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = textPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Focus-Reactive Search Input Pill
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(pillBg)
                    .border(
                        width = if (isFocused) 1.25.dp else 0.8.dp,
                        color = pillBorder,
                        shape = RoundedCornerShape(999.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = searchIconTint,
                    modifier = Modifier
                        .size(17.dp)
                        .graphicsLayer {
                            scaleX = searchIconScale
                            scaleY = searchIconScale
                        }
                )

                Spacer(modifier = Modifier.width(7.dp))

                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search in conversation...",
                            fontSize = 13.5.sp,
                            color = textSecondary
                        )
                    }

                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            fontSize = 14.sp,
                            color = textPrimary,
                            fontWeight = FontWeight.Medium
                        ),
                        cursorBrush = SolidColor(primaryTeal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { isFocused = it.isFocused }
                            .focusRequester(focusRequester)
                    )
                }

                AnimatedVisibility(
                    visible = query.isNotEmpty(),
                    enter = fadeIn(tween(150)) + scaleIn(
                        initialScale = 0.72f,
                        animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                    ),
                    exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.72f)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(borderLight.copy(alpha = 0.85f))
                            .clickable { onQueryChange("") },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear search",
                            tint = textPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // Animated Match Counter & Up/Down Navigators
            AnimatedVisibility(
                visible = query.isNotBlank(),
                enter = fadeIn(tween(180)) + expandHorizontally(
                    animationSpec = tween(220, easing = LithoqMotion.EmphasizedDecelerate)
                ),
                exit = fadeOut(tween(140)) + shrinkHorizontally(
                    animationSpec = tween(180, easing = LithoqMotion.EmphasizedAccelerate)
                )
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 6.dp)
                ) {
                    val counterPillBg by animateColorAsState(
                        targetValue = if (matchCount > 0) tealSoft else Color(0xFFF1F5F9),
                        animationSpec = tween(200),
                        label = "MatchCounterBg"
                    )
                    val counterText = if (matchCount > 0) {
                        "${currentMatchIndex + 1}/$matchCount"
                    } else {
                        "0/0"
                    }

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(counterPillBg)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedContent(
                            targetState = counterText,
                            transitionSpec = {
                                (slideInVertically { -it / 2 } + fadeIn(tween(140))) togetherWith
                                    (slideOutVertically { it / 2 } + fadeOut(tween(100)))
                            },
                            label = "MatchCounterSlide"
                        ) { countLabel ->
                            Text(
                                text = countLabel,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (matchCount > 0) primaryTeal else textSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    IconButton(
                        onClick = onPreviousMatch,
                        enabled = matchCount > 0,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(
                                if (matchCount > 0) Color(0xFFF1F5F9) else Color.Transparent
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowUp,
                            contentDescription = "Previous match",
                            tint = if (matchCount > 0) textPrimary else textSecondary.copy(alpha = 0.38f),
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(3.dp))

                    IconButton(
                        onClick = onNextMatch,
                        enabled = matchCount > 0,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(
                                if (matchCount > 0) Color(0xFFF1F5F9) else Color.Transparent
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Next match",
                            tint = if (matchCount > 0) textPrimary else textSecondary.copy(alpha = 0.38f),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Helper to build an AnnotatedString with highlighted search substrings.
 */
fun buildSearchHighlightedText(
    fullText: String,
    query: String,
    isActiveMatch: Boolean = false,
    highlightColor: Color = Color(0xFFFEF08A),
    activeHighlightColor: Color = Color(0xFFFACC15),
    textColor: Color = Color(0xFF111B21)
): AnnotatedString {
    if (query.isBlank()) {
        return AnnotatedString(fullText)
    }

    return buildAnnotatedString {
        var startIndex = 0
        val lowerText = fullText.lowercase()
        val lowerQuery = query.lowercase()

        while (startIndex < fullText.length) {
            val matchIndex = lowerText.indexOf(lowerQuery, startIndex)
            if (matchIndex == -1) {
                append(fullText.substring(startIndex))
                break
            }

            if (matchIndex > startIndex) {
                append(fullText.substring(startIndex, matchIndex))
            }

            val endIndex = matchIndex + query.length
            withStyle(
                style = SpanStyle(
                    background = if (isActiveMatch) activeHighlightColor else highlightColor,
                    color = Color(0xFF713F12),
                    fontWeight = FontWeight.Bold
                )
            ) {
                append(fullText.substring(matchIndex, endIndex))
            }

            startIndex = endIndex
        }
    }
}
