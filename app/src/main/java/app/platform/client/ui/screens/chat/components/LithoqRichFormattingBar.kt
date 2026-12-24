package app.platform.client.ui.screens.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.text.LithoqMentionSpan
import app.platform.client.core.text.LithoqStyleFlag
import app.platform.client.core.text.LithoqTextSpan

/**
 * Applies Lithoq Bold / Italic / Bold+Italic spans onto an AnnotatedString.Builder.
 */
fun AnnotatedString.Builder.applyLithoqRichSpans(
    spans: List<LithoqTextSpan>,
    textLength: Int
) {
    if (spans.isEmpty() || textLength <= 0) return
    for (span in spans) {
        val start = span.start.coerceIn(0, textLength)
        val end = span.end.coerceIn(0, textLength)
        if (end <= start) continue
        val isBold = (span.flags and LithoqStyleFlag.BOLD) != 0
        val isItalic = (span.flags and LithoqStyleFlag.ITALIC) != 0
        if (!isBold && !isItalic) continue
        addStyle(
            style = SpanStyle(
                fontWeight = if (isBold) FontWeight.Bold else null,
                fontStyle = if (isItalic) FontStyle.Italic else null
            ),
            start = start,
            end = end
        )
    }
}

/**
 * Renders Bold, Italic, and `@mention` spans live inside the composer input without altering character offsets.
 */
class LithoqRichVisualTransformation(
    private val spans: List<LithoqTextSpan>,
    private val mentions: List<LithoqMentionSpan> = emptyList()
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if ((spans.isEmpty() && mentions.isEmpty()) || text.isEmpty()) {
            return TransformedText(text, OffsetMapping.Identity)
        }
        val styled = buildAnnotatedString {
            append(text.text)
            applyLithoqRichSpans(spans, text.text.length)
            applyLithoqMentionSpans(mentions = mentions, textLength = text.text.length)
        }
        return TransformedText(styled, OffsetMapping.Identity)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LithoqRichVisualTransformation) return false
        return spans == other.spans && mentions == other.mentions
    }

    override fun hashCode(): Int = 31 * spans.hashCode() + mentions.hashCode()
}

/**
 * Short, borderless 2-spot selection strip (Bold and Italic; tap both for Bold + Italic).
 * Shown strictly while text is highlighted inside the chat composer.
 */
@Composable
fun LithoqSelectionFormatStrip(
    visible: Boolean,
    isBoldActive: Boolean,
    isItalicActive: Boolean,
    onToggleBold: () -> Unit,
    onToggleItalic: () -> Unit,
    modifier: Modifier = Modifier,
    primaryTeal: Color = Color(0xFF1E758C)
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(140)) + slideInVertically(tween(160)) { it / 3 },
        exit = fadeOut(tween(110)) + slideOutVertically(tween(120)) { it / 3 },
        modifier = modifier
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color.White.copy(alpha = 0.86f),
            shadowElevation = 0.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StripStyleIconButton(
                    label = "B",
                    description = "Bold",
                    active = isBoldActive,
                    primaryTeal = primaryTeal,
                    fontWeight = FontWeight.ExtraBold,
                    fontStyle = FontStyle.Normal,
                    fontFamily = FontFamily.SansSerif,
                    onClick = onToggleBold
                )
                StripStyleIconButton(
                    label = "I",
                    description = "Italic",
                    active = isItalicActive,
                    primaryTeal = primaryTeal,
                    fontWeight = FontWeight.Bold,
                    fontStyle = FontStyle.Italic,
                    fontFamily = FontFamily.Serif,
                    onClick = onToggleItalic
                )
            }
        }
    }
}

@Composable
private fun StripStyleIconButton(
    label: String,
    description: String,
    active: Boolean,
    primaryTeal: Color,
    fontWeight: FontWeight,
    fontStyle: FontStyle,
    fontFamily: FontFamily,
    onClick: () -> Unit
) {
    val bgColor by animateColorAsState(
        targetValue = if (active) primaryTeal.copy(alpha = 0.16f) else Color.Transparent,
        animationSpec = tween(140),
        label = "FormatBtnBg"
    )
    val textColor by animateColorAsState(
        targetValue = if (active) primaryTeal else Color(0xFF334155),
        animationSpec = tween(140),
        label = "FormatBtnFg"
    )

    Box(
        modifier = Modifier
            .size(width = 34.dp, height = 30.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(bgColor)
            .semantics { contentDescription = description }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 15.5.sp,
            fontWeight = fontWeight,
            fontStyle = fontStyle,
            fontFamily = fontFamily
        )
    }
}
