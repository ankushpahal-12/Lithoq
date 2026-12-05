package app.platform.client.ui.screens.chat.components

import android.content.ActivityNotFoundException
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.network.api.FileTransferException
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.core.network.api.TransferDirection
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.GeneralSecurityException

/**
 * Plain-language UI model displayed inside the bottom-to-up [FileTransferErrorBottomSheet].
 *
 * Covers the complete taxonomy of file selection, voice recording, upload, download,
 * network, server, storage, expiry, safety verification, and file viewer errors without
 * exposing internal technical jargon.
 */
@Immutable
data class FileTransferUiError(
    val reason: FileTransferFailureReason,
    val direction: TransferDirection,
    val toneIsError: Boolean,
    val title: String,
    val subtitle: String,
    val calloutMessage: String,
    val tips: List<String>,
    val primaryActionLabel: String,
    val secondaryActionLabel: String,
    val fileName: String = "",
    val fileSizeLabel: String = "",
    val transferKey: String? = null,
    val rawDescriptor: String? = null,
    val localFilePath: String? = null,
    val mimeType: String = "",
    val isVoiceRecordingError: Boolean = false,
    val retryAfterSeconds: Int? = null
)

/**
 * Classifies exceptions, HTTP failures, and validation conditions into [FileTransferUiError].
 */
object FileTransferErrorMapper {

    fun fromThrowable(
        throwable: Throwable?,
        direction: TransferDirection,
        fileName: String = "",
        transferredBytes: Long = 0L,
        totalBytes: Long = 0L,
        transferKey: String? = null,
        rawDescriptor: String? = null,
        mimeType: String = "",
        isMicPermissionDenied: Boolean = false
    ): FileTransferUiError {
        val transferException = generateSequence(throwable) { it.cause }
            .firstOrNull { it is FileTransferException } as? FileTransferException
        val reason = classifyThrowable(
            throwable = throwable,
            direction = direction,
            isMicPermissionDenied = isMicPermissionDenied
        )
        return buildUiError(
            reason = reason,
            direction = direction,
            fileName = fileName,
            transferredBytes = transferredBytes,
            totalBytes = totalBytes,
            transferKey = transferKey,
            rawDescriptor = rawDescriptor,
            mimeType = mimeType,
            isMicPermissionDenied = isMicPermissionDenied,
            retryAfterSeconds = transferException?.retryAfterSeconds
        )
    }

    /**
     * Tailored bottom-sheet error mapping for circular User Profile & Group Avatar operations:
     * preserves onion fail-closed wording, 256 KB scrubbed-size limits, 429 cooldown timers, and ML-DSA checks.
     */
    fun fromAvatarThrowable(
        throwable: Throwable?,
        direction: TransferDirection = TransferDirection.UPLOAD,
        fileLabel: String = "Circular avatar photo"
    ): FileTransferUiError {
        val msg = throwable?.message.orEmpty().lowercase()
        val base = fromThrowable(
            throwable = throwable,
            direction = direction,
            fileName = fileLabel
        )
        return when {
            msg.contains("256 kb") || msg.contains("stripped safety cap") -> base.copy(
                reason = FileTransferFailureReason.FILE_TOO_LARGE,
                toneIsError = true,
                title = "Avatar Image Too Large",
                subtitle = "Clean stripped avatar must fit 256 KB",
                calloutMessage = "After removing EXIF/GPS metadata and resizing to 512×512, this photo still exceeded the 256 KB avatar limit.",
                tips = listOf("Choose a standard JPG or PNG photo and try again."),
                primaryActionLabel = "Choose Another Photo"
            )
            msg.contains("onion") || msg.contains("sphinx") -> base.copy(
                reason = FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                title = "Sphinx Onion Tunnel Required",
                subtitle = "Strict fail-closed privacy protection active",
                calloutMessage = "Lithoq refused to send your avatar over direct clearnet because no Sphinx onion relay circuit was available.",
                tips = listOf("Check your connection or enable Sphinx Onion Routing in Network Settings, then retry.")
            )
            base.reason == FileTransferFailureReason.SAFETY_CHECK_FAILED || msg.contains("signature") || msg.contains("mldsa") -> base.copy(
                reason = FileTransferFailureReason.SAFETY_CHECK_FAILED,
                title = "Avatar Verification Failed",
                subtitle = "Post-quantum signature or key missing",
                calloutMessage = "The avatar signature or identity keys could not be verified safely, so the change was blocked.",
                tips = listOf("Ensure your device is online and your Safety Number / identity keys are intact.")
            )
            else -> base
        }
    }

    fun formatAvatarRateLimitError(
        retryAfterSeconds: Int,
        direction: TransferDirection = TransferDirection.UPLOAD,
        fileLabel: String = "Circular avatar photo"
    ): FileTransferUiError {
        return buildUiError(
            reason = FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
            direction = direction,
            fileName = fileLabel,
            retryAfterSeconds = retryAfterSeconds.coerceAtLeast(1)
        )
    }

    fun classifyThrowable(
        throwable: Throwable?,
        direction: TransferDirection,
        isMicPermissionDenied: Boolean = false
    ): FileTransferFailureReason {
        if (isMicPermissionDenied) {
            return FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED
        }
        val current = generateSequence(throwable) { it.cause }
            .firstOrNull { it is FileTransferException } as? FileTransferException
        if (current != null) {
            return current.reason
        }

        val root = throwable ?: return FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR
        val msg = root.message.orEmpty().lowercase()

        return when {
            root is ActivityNotFoundException -> FileTransferFailureReason.NO_VIEWER_APP
            root is FileNotFoundException -> FileTransferFailureReason.EMPTY_OR_UNREADABLE
            root is SecurityException && (msg.contains("permission") || msg.contains("uri") || msg.contains("provider")) ->
                FileTransferFailureReason.EMPTY_OR_UNREADABLE
            root is SecurityException || root is GeneralSecurityException ->
                FileTransferFailureReason.SAFETY_CHECK_FAILED
            root is SocketTimeoutException || root is UnknownHostException ||
                root is ConnectException || root is EOFException ->
                FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT
            msg.contains("enospc") || msg.contains("no space left") || msg.contains("disk full") ||
                msg.contains("not enough space") ->
                FileTransferFailureReason.DEVICE_STORAGE_FULL
            msg.contains("strict anonymous") || msg.contains("onion tunnel") ||
                msg.contains("tor/") || msg.contains("proxy") ->
                FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE
            msg.contains("exceeds maximum") || msg.contains("100 mb") || msg.contains("http 413") ->
                FileTransferFailureReason.FILE_TOO_LARGE
            msg.contains("empty media") || msg.contains("unable to open selected file") ||
                msg.contains("unable to read selected") || msg.contains("0 byte") ->
                FileTransferFailureReason.EMPTY_OR_UNREADABLE
            msg.contains("decode") || msg.contains("sanitize") || msg.contains("unsupported") ||
                msg.contains("corrupt") ->
                FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA
            msg.contains("blocked") || msg.contains("only admins") || msg.contains("microphone") ->
                FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED
            msg.contains("http 428") || msg.contains("http 429") ||
                msg.contains("http 502") || msg.contains("http 503") || msg.contains("http 504") ->
                FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED
            msg.contains("http 404") || msg.contains("http 410") ->
                if (direction == TransferDirection.DOWNLOAD) {
                    FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED
                } else {
                    FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED
                }
            msg.contains("http 401") || msg.contains("http 403") ||
                msg.contains("delivery failed") || msg.contains("sendmessage") ->
                FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED
            root is IOException || msg.contains("timeout") || msg.contains("network") ||
                msg.contains("connection") || msg.contains("reset") ->
                FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT
            else -> FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR
        }
    }

    fun buildUiError(
        reason: FileTransferFailureReason,
        direction: TransferDirection,
        fileName: String = "",
        transferredBytes: Long = 0L,
        totalBytes: Long = 0L,
        transferKey: String? = null,
        rawDescriptor: String? = null,
        localFilePath: String? = null,
        mimeType: String = "",
        isMicPermissionDenied: Boolean = false,
        retryAfterSeconds: Int? = null
    ): FileTransferUiError {
        val safeName = fileName.trim().ifBlank { "Selected file" }
        val sizeText = when {
            transferredBytes > 0L && totalBytes > 0L && transferredBytes < totalBytes ->
                SovereignFileSanitizer.formatTransferProgressSize(transferredBytes, totalBytes)
            totalBytes > 0L -> SovereignFileSanitizer.formatCompactFileSize(totalBytes)
            else -> ""
        }
        val hasProgress = transferredBytes > 0L && totalBytes > 0L && transferredBytes < totalBytes

        return when (reason) {
            FileTransferFailureReason.FILE_TOO_LARGE -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = true,
                title = "File Is Too Large",
                subtitle = "Maximum allowed size is 100 MB",
                calloutMessage = if (sizeText.isNotBlank()) {
                    "This file is $sizeText, which is over the 100 MB limit per attachment."
                } else {
                    "This file is larger than the 100 MB attachment limit."
                },
                tips = listOf(
                    "Trim or compress videos before sending.",
                    "Split large documents or folders into smaller files."
                ),
                primaryActionLabel = "Choose Another File",
                secondaryActionLabel = "Dismiss",
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                mimeType = mimeType
            )

            FileTransferFailureReason.EMPTY_OR_UNREADABLE -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = true,
                title = "Cannot Read Selected File",
                subtitle = "File may be empty or moved",
                calloutMessage = "Lithoq could not read this file. It may be 0 bytes, deleted from your device, or stored in an offline cloud folder.",
                tips = listOf(
                    "Download the file to your phone first, then attach it again."
                ),
                primaryActionLabel = "Choose Another File",
                secondaryActionLabel = "Dismiss",
                fileName = safeName,
                fileSizeLabel = sizeText.ifBlank { "0 KB" },
                transferKey = transferKey,
                mimeType = mimeType
            )

            FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = true,
                title = "Unable to Process Media",
                subtitle = "Unsupported or damaged format",
                calloutMessage = "We could not decode or clean private metadata from this file safely, so sending was stopped.",
                tips = listOf(
                    "Try exporting the file as a standard JPG, PNG, MP4, or PDF and send again."
                ),
                primaryActionLabel = "Choose Another File",
                secondaryActionLabel = "Dismiss",
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                mimeType = mimeType
            )

            FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = false,
                title = if (isMicPermissionDenied) "Microphone Access Needed" else "Cannot Send in This Chat",
                subtitle = if (isMicPermissionDenied) "Permission required for voice notes" else "Sending is restricted here",
                calloutMessage = if (isMicPermissionDenied) {
                    "Lithoq needs microphone permission to record voice notes."
                } else {
                    "Sending files is not allowed right now because this contact is blocked or only group admins can post."
                },
                tips = listOf(
                    if (isMicPermissionDenied) {
                        "Tap Allow Microphone to record your voice message."
                    } else {
                        "Unblock the contact or ask a group admin to allow member messages."
                    }
                ),
                primaryActionLabel = if (isMicPermissionDenied) "Allow Microphone" else "Got It",
                secondaryActionLabel = "Dismiss",
                fileName = if (isMicPermissionDenied) "Voice note" else safeName,
                fileSizeLabel = if (isMicPermissionDenied) "Audio recording" else sizeText,
                transferKey = transferKey,
                mimeType = mimeType,
                isVoiceRecordingError = isMicPermissionDenied
            )

            FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = false,
                title = if (direction == TransferDirection.UPLOAD) {
                    "Upload Paused — Connection Lost"
                } else {
                    "Download Paused — Connection Lost"
                },
                subtitle = if (hasProgress) "Progress saved cleanly" else "Check your internet connection",
                calloutMessage = if (direction == TransferDirection.UPLOAD) {
                    "Your internet connection dropped before the upload finished. Your progress is kept ready."
                } else {
                    "Your internet connection dropped before the download finished."
                },
                tips = listOf(
                    "Check Wi-Fi or mobile data and tap ${if (hasProgress) "Resume" else "Retry"} to continue."
                ),
                primaryActionLabel = when {
                    direction == TransferDirection.UPLOAD && hasProgress -> "↻ Resume Upload"
                    direction == TransferDirection.UPLOAD -> "↻ Retry Upload"
                    hasProgress -> "↻ Resume Download"
                    else -> "↻ Retry Download"
                },
                secondaryActionLabel = if (direction == TransferDirection.UPLOAD && transferKey != null) {
                    "Remove Failed Message"
                } else {
                    "Dismiss"
                },
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                rawDescriptor = rawDescriptor,
                mimeType = mimeType
            )

            FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = false,
                title = "Private Route Unavailable",
                subtitle = "Strict anonymous routing is enabled",
                calloutMessage = "Your strict anonymous routing setting is on, and the private relay connection is not responding.",
                tips = listOf(
                    "Wait a moment for your private route to reconnect, or adjust Privacy & Network settings."
                ),
                primaryActionLabel = "↻ Retry Transfer",
                secondaryActionLabel = "Dismiss",
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                rawDescriptor = rawDescriptor,
                mimeType = mimeType
            )

            FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED -> {
                val waitText = retryAfterSeconds?.takeIf { it > 0 }?.let(::formatWaitDuration)
                FileTransferUiError(
                    reason = reason,
                    direction = direction,
                    toneIsError = false,
                    title = "Server Busy — Try Again Soon",
                    subtitle = if (waitText != null) "Try again in $waitText" else "Too many active transfers",
                    calloutMessage = if (waitText != null) {
                        "Too many file requests are happening right now. Please wait $waitText before trying again."
                    } else {
                        "The transfer service is temporarily busy or limiting rapid transfers right now."
                    },
                    tips = listOf(
                        if (waitText != null) {
                            "Wait $waitText, then tap Retry Transfer."
                        } else {
                            "Wait 15–30 seconds before tapping Retry."
                        }
                    ),
                    primaryActionLabel = "↻ Retry Transfer",
                    secondaryActionLabel = if (direction == TransferDirection.UPLOAD && transferKey != null) {
                        "Remove Failed Message"
                    } else {
                        "Dismiss"
                    },
                    fileName = safeName,
                    fileSizeLabel = sizeText,
                    transferKey = transferKey,
                    rawDescriptor = rawDescriptor,
                    mimeType = mimeType,
                    retryAfterSeconds = retryAfterSeconds
                )
            }

            FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = true,
                title = "Transfer Could Not Finish",
                subtitle = "Session expired or message not delivered",
                calloutMessage = "The upload session timed out or the encrypted message could not be delivered.",
                tips = listOf(
                    "Tap Send Again to finish delivering this file."
                ),
                primaryActionLabel = "↻ Send Again",
                secondaryActionLabel = if (direction == TransferDirection.UPLOAD && transferKey != null) {
                    "Remove Failed Message"
                } else {
                    "Dismiss"
                },
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                rawDescriptor = rawDescriptor,
                mimeType = mimeType
            )

            FileTransferFailureReason.DEVICE_STORAGE_FULL -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = true,
                title = "Device Storage Full",
                subtitle = "Not enough free space on phone",
                calloutMessage = "Lithoq needs temporary storage space on your phone to prepare or save this file safely.",
                tips = listOf(
                    "Free up at least 200 MB of storage and try again."
                ),
                primaryActionLabel = "↻ Try Again",
                secondaryActionLabel = "Dismiss",
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                rawDescriptor = rawDescriptor,
                mimeType = mimeType
            )

            FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = false,
                title = "File No Longer Available",
                subtitle = "Expired or already removed",
                calloutMessage = "This file has expired or was already downloaded and permanently removed for privacy.",
                tips = listOf(
                    "Ask the sender to share the file again if you still need it."
                ),
                primaryActionLabel = "Got It",
                secondaryActionLabel = "Dismiss",
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                rawDescriptor = rawDescriptor,
                mimeType = mimeType
            )

            FileTransferFailureReason.SAFETY_CHECK_FAILED -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = true,
                title = "File Blocked — Safety Check Failed",
                subtitle = "File appears altered or incomplete",
                calloutMessage = "The downloaded file failed end-to-end verification, so Lithoq deleted the partial copy to keep you safe.",
                tips = listOf(
                    "Check your connection and download again, or verify your Safety Number with this contact."
                ),
                primaryActionLabel = "↻ Try Download Again",
                secondaryActionLabel = "Dismiss",
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                rawDescriptor = rawDescriptor,
                mimeType = mimeType
            )

            FileTransferFailureReason.NO_VIEWER_APP -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = false,
                title = "No App to Open This File",
                subtitle = "Downloaded and saved safely",
                calloutMessage = "The file finished downloading, but no installed app on this phone can open this file type.",
                tips = listOf(
                    "Install a compatible viewer app or tap Share / Open With to save or send it to another app."
                ),
                primaryActionLabel = "Share / Open With…",
                secondaryActionLabel = "Done",
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                localFilePath = localFilePath,
                mimeType = mimeType
            )

            FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR -> FileTransferUiError(
                reason = reason,
                direction = direction,
                toneIsError = true,
                title = if (direction == TransferDirection.UPLOAD) "Couldn't Send File" else "Couldn't Download File",
                subtitle = "Something interrupted the transfer",
                calloutMessage = if (direction == TransferDirection.UPLOAD) {
                    "This file could not be sent right now."
                } else {
                    "This file could not be downloaded right now."
                },
                tips = listOf(
                    "Make sure your connection is stable and try again."
                ),
                primaryActionLabel = "↻ Try Again",
                secondaryActionLabel = if (direction == TransferDirection.UPLOAD && transferKey != null) {
                    "Remove Failed Message"
                } else {
                    "Dismiss"
                },
                fileName = safeName,
                fileSizeLabel = sizeText,
                transferKey = transferKey,
                rawDescriptor = rawDescriptor,
                mimeType = mimeType
            )
        }
    }
}

/**
 * Bottom-to-Up ModalBottomSheet presenting all file, media, and voice transfer errors cleanly
 * using [SettingsBottomSheet].
 */
@Composable
fun FileTransferErrorBottomSheet(
    error: FileTransferUiError?,
    onDismiss: () -> Unit,
    onPrimaryAction: (FileTransferUiError) -> Unit,
    onSecondaryAction: (FileTransferUiError) -> Unit = { onDismiss() }
) {
    val active = error ?: return

    val primaryTeal = Color(0xFF1E758C)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val crimsonBorder = Color(0xFFFECACA)
    val crimsonText = Color(0xFF991B1B)
    val amberWarn = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)
    val amberBorder = Color(0xFFFDE68A)
    val amberText = Color(0xFF92400E)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)

    val isErr = active.toneIsError
    val badgeIcon = iconForReason(active.reason, active.isVoiceRecordingError)
    val badgeTint = if (isErr) crimsonRed else amberWarn
    val badgeBg = if (isErr) crimsonBg else amberBg

    SettingsBottomSheet(
        isOpen = true,
        onDismiss = onDismiss,
        title = active.title,
        subtitle = active.subtitle,
        icon = badgeIcon,
        iconTint = badgeTint,
        iconBgColor = badgeBg,
        footerContent = {
            Button(
                onClick = { onPrimaryAction(active) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                val btnIcon = actionIconForReason(active.reason, active.isVoiceRecordingError)
                if (btnIcon != null) {
                    Icon(
                        imageVector = btnIcon,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = active.primaryActionLabel,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            if (active.secondaryActionLabel.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onSecondaryAction(active) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Text(
                        text = active.secondaryActionLabel,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                }
            }
        }
    ) {
        if (active.fileName.isNotBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xFFF8FAFC),
                border = BorderStroke(1.dp, borderLight)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(primaryTeal.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (active.isVoiceRecordingError) Icons.Default.Mic else Icons.Default.AttachFile,
                            contentDescription = null,
                            tint = primaryTeal,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = active.fileName,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (active.fileSizeLabel.isNotBlank()) {
                            Text(
                                text = active.fileSizeLabel,
                                fontSize = 11.5.sp,
                                color = textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        SettingsCalloutBanner(
            message = active.calloutMessage,
            containerColor = if (isErr) crimsonBg else amberBg,
            borderColor = if (isErr) crimsonBorder else amberBorder,
            textColor = if (isErr) crimsonText else amberText
        )

        if (active.tips.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                active.tips.forEach { tip ->
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "•",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = primaryTeal
                        )
                        Text(
                            text = tip,
                            fontSize = 12.5.sp,
                            color = textSecondary,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }
    }
}

private fun iconForReason(
    reason: FileTransferFailureReason,
    isMicPermissionDenied: Boolean
): ImageVector {
    return when (reason) {
        FileTransferFailureReason.FILE_TOO_LARGE -> Icons.AutoMirrored.Filled.InsertDriveFile
        FileTransferFailureReason.EMPTY_OR_UNREADABLE -> Icons.Default.Lock
        FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA -> Icons.Default.ErrorOutline
        FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED ->
            if (isMicPermissionDenied) Icons.Default.Mic else Icons.Default.Block
        FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT -> Icons.Default.WifiOff
        FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE -> Icons.Default.Shield
        FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED -> Icons.Default.HourglassTop
        FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED -> Icons.Default.CloudUpload
        FileTransferFailureReason.DEVICE_STORAGE_FULL -> Icons.Default.WarningAmber
        FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED -> Icons.Default.HourglassTop
        FileTransferFailureReason.SAFETY_CHECK_FAILED -> Icons.Default.Block
        FileTransferFailureReason.NO_VIEWER_APP -> Icons.Default.FileOpen
        FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR -> Icons.Default.ErrorOutline
    }
}

private fun actionIconForReason(
    reason: FileTransferFailureReason,
    isMicPermissionDenied: Boolean
): ImageVector? {
    return when (reason) {
        FileTransferFailureReason.FILE_TOO_LARGE,
        FileTransferFailureReason.EMPTY_OR_UNREADABLE,
        FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA -> Icons.Default.AttachFile
        FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
        FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
        FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
        FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED,
        FileTransferFailureReason.DEVICE_STORAGE_FULL,
        FileTransferFailureReason.SAFETY_CHECK_FAILED,
        FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR -> Icons.Default.Refresh
        FileTransferFailureReason.NO_VIEWER_APP -> Icons.Default.Share
        FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED ->
            if (isMicPermissionDenied) Icons.Default.Mic else null
        FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED -> null
    }
}

private fun formatWaitDuration(seconds: Int): String {
    val clean = seconds.coerceAtLeast(1)
    if (clean < 60) {
        return if (clean == 1) "1 second" else "$clean seconds"
    }
    val minutes = (clean + 59) / 60
    return if (minutes == 1) "about 1 minute" else "about $minutes minutes"
}

