package app.platform.client.ui.screens.settings.chatBackup.sheets

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner
import app.platform.client.ui.theme.LithoqMetrics

@Composable
fun DeleteCloudBackupSheet(
    isOpen: Boolean,
    isShredding: Boolean,
    error: String?,
    onConfirmDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val crimson = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val tileSurface = Color(0xFFF6F8FA)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Delete cloud backup?",
        subtitle = "Permanent cryptographic erasure",
        icon = Icons.Default.DeleteForever,
        iconTint = crimson,
        iconBgColor = crimsonBg,
        isDismissBlocked = isShredding
    ) {
        Text(
            text = "This permanently erases your Google Drive / WebDAV backup file and destroys server recovery keys. Chats currently on this phone stay untouched.",
            fontSize = 13.sp,
            color = Color(0xFF64748B),
            lineHeight = 18.5.sp
        )

        error?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = crimsonBg,
                borderColor = Color(0xFFFECACA),
                textColor = crimson
            )
        }

        Button(
            onClick = onConfirmDelete,
            enabled = !isShredding,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = crimson)
        ) {
            Text(
                text = if (isShredding) "Deleting..." else "Delete Permanently",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        Button(
            onClick = onDismiss,
            enabled = !isShredding,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp),
            shape = RoundedCornerShape(11.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = tileSurface,
                contentColor = Color(0xFF64748B)
            ),
            elevation = null
        ) {
            Text("Cancel", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun NarrowHistoryConfirmSheet(
    isOpen: Boolean,
    warningMessage: String,
    onConfirmNarrow: () -> Unit,
    onKeepCurrent: () -> Unit
) {
    val amberText = Color(0xFFB45309)
    val amberBg = Color(0xFFFFFBEB)
    val tileSurface = Color(0xFFF6F8FA)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onKeepCurrent,
        title = "Replace full cloud history?",
        subtitle = "Older backed-up chats will be dropped",
        icon = Icons.Default.WarningAmber,
        iconTint = amberText,
        iconBgColor = amberBg
    ) {
        Text(
            text = warningMessage,
            fontSize = 13.sp,
            color = Color(0xFF475569),
            lineHeight = 18.5.sp
        )

        Button(
            onClick = onConfirmNarrow,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = amberText)
        ) {
            Text(
                text = "Confirm Narrower History",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        Button(
            onClick = onKeepCurrent,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp),
            shape = RoundedCornerShape(11.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = tileSurface,
                contentColor = Color(0xFF64748B)
            ),
            elevation = null
        ) {
            Text("Keep Current History", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
