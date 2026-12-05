package app.platform.client.ui.screens.chat.components

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import app.platform.client.core.security.antiforensic.SecureZeroizer
import app.platform.client.ui.screens.chat.getSovereignGradient
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Shared Circular Avatar component enforcing Lithoq's circular-only boundary:
 * - Decodes only verified magic-header & bounds-checked (<= 256 KB, <= 512x512) app-private files.
 * - Crossfades smoothly into deterministic [getSovereignGradient] initials when unset, blocked, or under duress.
 */
@Composable
fun SovereignCircularAvatar(
    identifier: String,
    initials: String,
    localPath: String?,
    size: Dp,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    isHidden: Boolean = false,
    backgroundBrush: Brush? = null,
    containerColor: Color? = null,
    textColor: Color = Color.White,
    fontWeight: FontWeight = FontWeight.Bold
) {
    val context = LocalContext.current
    val fileMtime = remember(localPath, isHidden) {
        if (isHidden || localPath.isNullOrBlank()) 0L else runCatching { File(localPath).lastModified() }.getOrDefault(0L)
    }

    val verifiedBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = localPath,
        key2 = isHidden,
        key3 = fileMtime
    ) {
        value = if (isHidden || localPath.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    val decrypted = ChatFileHelper.readVerifiedAvatarCacheBytes(context, localPath)
                        ?: return@runCatching null
                    try {
                        ChatFileHelper.decodeVerifiedAvatarBytes(decrypted)?.asImageBitmap()
                    } finally {
                        SecureZeroizer.wipe(decrypted)
                    }
                }.getOrNull()
            }
        }
    }

    val safeInitials = initials.ifBlank {
        identifier.trim().take(2).uppercase().ifBlank { "LQ" }
    }

    val fallbackBgModifier = when {
        containerColor != null -> Modifier.background(containerColor)
        backgroundBrush != null -> Modifier.background(backgroundBrush)
        else -> Modifier.background(getSovereignGradient(identifier))
    }

    Crossfade(
        targetState = verifiedBitmap,
        animationSpec = tween(durationMillis = 200),
        modifier = modifier
            .size(size)
            .clip(CircleShape),
        label = "SovereignAvatarCrossfade"
    ) { bitmap ->
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = "Circular avatar",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .then(fallbackBgModifier),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = safeInitials,
                    color = textColor,
                    fontSize = fontSize,
                    fontWeight = fontWeight
                )
            }
        }
    }
}

/**
 * Shared Bottom-to-Up confirmation preview after immediate on-pick EXIF/GPS removal:
 * shows scrubbed circular preview, exact dimension/metadata assurance, and rotation toggle before upload.
 */
@Composable
fun AvatarScrubPreviewSheet(
    isOpen: Boolean,
    title: String,
    cleanBytes: ByteArray?,
    outputMimeType: String,
    privacyShieldMode: Boolean,
    rotateDays: Int,
    onRotateDaysChange: (Int) -> Unit,
    isUploading: Boolean,
    onDismiss: () -> Unit,
    onConfirmUpload: () -> Unit,
    privacyShieldToggle: Boolean? = null,
    onTogglePrivacyShield: ((Boolean) -> Unit)? = null
) {
    if (!isOpen || cleanBytes == null) return

    val previewBitmap = remember(cleanBytes) {
        ChatFileHelper.decodeVerifiedAvatarBytes(cleanBytes)?.asImageBitmap()
    }
    val dimLabel = if (privacyShieldMode) "320×320 Low-Detail" else "512×512 E2EE"
    val sizeKb = ((cleanBytes.size + 1023) / 1024).coerceAtLeast(1)
    val formatLabel = if (outputMimeType.equals("image/png", ignoreCase = true)) "PNG" else "JPEG"

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)

    SettingsBottomSheet(
        isOpen = true,
        onDismiss = { if (!isUploading) onDismiss() },
        title = title,
        subtitle = "Circular icon preview • Scrubbed cleanly on device",
        icon = Icons.Default.VerifiedUser,
        iconTint = primaryTeal,
        iconBgColor = tealSoft,
        isDismissBlocked = isUploading
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(104.dp)
                    .clip(CircleShape)
                    .border(3.dp, primaryTeal.copy(alpha = 0.25f), CircleShape)
                    .background(Color(0xFFF1F5F9)),
                contentAlignment = Alignment.Center
            ) {
                if (previewBitmap != null) {
                    Image(
                        bitmap = previewBitmap,
                        contentDescription = "Stripped circular preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFFECFDF5),
                border = BorderStroke(1.dp, Color(0xFFA7F3D0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = Color(0xFF059669),
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "EXIF, GPS & camera metadata removed • $dimLabel",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF065F46)
                        )
                        Text(
                            text = "$sizeKb KB $formatLabel • Uniform 524,304 B Sphinx onion upload",
                            fontSize = 11.sp,
                            color = Color(0xFF047857)
                        )
                    }
                }
            }

            if (privacyShieldToggle != null && onTogglePrivacyShield != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF8FAFC))
                        .border(1.dp, borderLight, RoundedCornerShape(12.dp))
                        .clickable(enabled = !isUploading) { onTogglePrivacyShield(!privacyShieldToggle) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Privacy Shield (Low-Detail 320px)",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Text(
                            text = "Downscales & softens image against high-res scraping",
                            fontSize = 11.sp,
                            color = textSecondary
                        )
                    }
                    androidx.compose.material3.Switch(
                        checked = privacyShieldToggle,
                        onCheckedChange = { if (!isUploading) onTogglePrivacyShield(it) }
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Autorenew,
                        contentDescription = null,
                        tint = primaryTeal,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Auto-Rotate & Shred Old Blob",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textSecondary
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0 to "Off", 7 to "Weekly (7d)", 30 to "30 Days").forEach { (days, label) ->
                        val selected = rotateDays == days
                        FilterChip(
                            selected = selected,
                            onClick = { if (!isUploading) onRotateDaysChange(days) },
                            label = {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    textAlign = TextAlign.Center
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = primaryTeal,
                                selectedLabelColor = Color.White,
                                containerColor = Color(0xFFF8FAFC),
                                labelColor = textSecondary
                            )
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isUploading,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Cancel", color = textSecondary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = onConfirmUpload,
                    enabled = !isUploading,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    Text(
                        text = if (isUploading) "Encrypting..." else "Save & Encrypt",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
