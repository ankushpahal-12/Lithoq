package app.platform.client.ui.screens.settings.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion.smoothContentResize
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Cardless flat Settings section header + rows rendered directly on white canvas (zero cards/borders).
 */
@Composable
fun SettingsCategoryCard(
    title: String,
    borderColor: Color = Color(0xFFE2E8F0),
    containerColor: Color = Color.Transparent,
    content: @Composable ColumnScope.() -> Unit
) {
    val metrics = LithoqMetrics
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth)) {
            Text(
                text = title,
                color = Color(0xFF64748B),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                modifier = Modifier.padding(bottom = 4.dp)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .smoothContentResize(),
                content = content
            )
        }
    }
}
