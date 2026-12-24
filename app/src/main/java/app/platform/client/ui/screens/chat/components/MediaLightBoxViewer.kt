package app.platform.client.ui.screens.chat.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.pdf.PdfRenderer
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.ParcelFileDescriptor
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.platform.client.core.network.api.MediaTransferProgress
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.network.api.TransferStatus
import app.platform.client.core.security.privacy.AccessibilityAuditReport
import app.platform.client.core.security.privacy.AccessibilitySpywareGuard
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.security.privacy.SovereignFileSanitizer
import app.platform.client.core.security.storage.SovereignMediaCache
import app.platform.client.ui.screens.chat.ChatMessage
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File

/**
 * WhatsApp-Grade In-App Media Viewer / Lightbox.
 *
 * Features:
 * 1. Fullscreen dark mode immersion (`#000000`).
 * 2. Real zoomed/panned decrypted images & blur-up previews before download.
 * 3. In-app encrypted video playback via cached stream + poster thumbnail + filmstrip previews.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaLightBoxViewer(
    isOpen: Boolean,
    mediaList: List<ChatMessage>,
    initialIndex: Int = 0,
    downloadingTicketIds: Set<String> = emptySet(),
    mediaTransfers: Map<String, MediaTransferProgress> = emptyMap(),
    viewOnceLocalFilePath: String? = null,
    onClose: () -> Unit,
    onToggleStar: (ChatMessage) -> Unit = {},
    onForward: (ChatMessage) -> Unit = {},
    onSaveToDownloads: (ChatMessage) -> Unit = {},
    onOpenExternalDocument: (ChatMessage) -> Unit = onSaveToDownloads,
    onViewOnceContentReady: (ChatMessage) -> Unit = {},
    onDownloadMedia: (ChatMessage) -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    isConfidentialChat: Boolean = false,
    viewerWatermarkLabel: String = "",
    primaryTeal: Color = Color(0xFF1E758C)
) {
    AnimatedVisibility(
        visible = isOpen && mediaList.isNotEmpty(),
        enter = fadeIn(tween(220, easing = LithoqMotion.StandardEasing)) +
            scaleIn(tween(260, easing = LithoqMotion.EmphasizedDecelerate), initialScale = 0.96f),
        exit = fadeOut(tween(180, easing = LithoqMotion.StandardEasing)) +
            scaleOut(tween(180, easing = LithoqMotion.EmphasizedAccelerate), targetScale = 0.96f)
    ) {
        if (mediaList.isEmpty()) return@AnimatedVisibility
        val metrics = LithoqMetrics

        var currentIndex by remember(initialIndex, mediaList) {
            mutableIntStateOf(initialIndex.coerceIn(0, (mediaList.size - 1).coerceAtLeast(0)))
        }

        val currentMessage = mediaList.getOrNull(currentIndex) ?: return@AnimatedVisibility
        val context = LocalContext.current

        DisposableEffect(isOpen) {
            context.findHostActivity()?.let { DisplayPrivacyShield.secureWindow(it) }
            onDispose {}
        }

        BackHandler(enabled = isOpen) {
            onClose()
        }

        var scale by remember { mutableFloatStateOf(1f) }
        var offsetX by remember { mutableFloatStateOf(0f) }
        var offsetY by remember { mutableFloatStateOf(0f) }
        var isPlayingVideo by remember { mutableStateOf(false) }

        LaunchedEffect(currentIndex, isOpen) {
            scale = 1f
            offsetX = 0f
            offsetY = 0f
            isPlayingVideo = false
        }

        val displayNames = remember(currentMessage.text, currentMessage.isFromMe) {
            ChatFileHelper.resolveDisplayNames(context, currentMessage.text, currentMessage.isFromMe)
        }
        val parsed = remember(currentMessage.text) {
            SovereignChunkCrypto.decodeDescriptor(currentMessage.text)
        }
        val parts = remember(currentMessage.text) {
            if (currentMessage.text.startsWith("[MEDIA:")) {
                currentMessage.text.removePrefix("[MEDIA:").removeSuffix("]").split(":")
            } else {
                emptyList()
            }
        }
        val mimeType = displayNames.mimeType
        val fileName = displayNames.primaryName
        val wireFileName = parsed?.fileName?.takeIf { it.isNotBlank() }
            ?: parts.getOrNull(5)?.takeIf { it.isNotBlank() }
            ?: ""
        val ticketId = displayNames.blobId
        val isViewOnce = remember(currentMessage.text, viewOnceLocalFilePath) {
            !viewOnceLocalFilePath.isNullOrBlank() ||
                SovereignChunkCrypto.isViewOnceDescriptor(currentMessage.text)
        }
        val isConfidentialItem = isConfidentialChat || currentMessage.isConfidential
        val hideExportControls = isViewOnce || isConfidentialItem
        val isFlattenedPdf = parsed?.envelope?.fp == true
        val isPdf = SovereignFileSanitizer.isPdfMimeOrExtension(mimeType, wireFileName.ifBlank { fileName })
        val isAudio = mimeType.startsWith("audio/", ignoreCase = true)
        val isVideo = mimeType.contains("video", ignoreCase = true)
        val isImage = mimeType.contains("image", ignoreCase = true)
        val transferProgress = mediaTransfers[currentMessage.id] ?: mediaTransfers[ticketId]
        val isDownloading = downloadingTicketIds.contains(ticketId) ||
            transferProgress?.status == TransferStatus.ACTIVE ||
            transferProgress?.status == TransferStatus.AUTO_RETRYING ||
            transferProgress?.status == TransferStatus.PREPARING
        val isPausedDownload = !isDownloading &&
            (transferProgress?.status == TransferStatus.PAUSED || transferProgress?.status == TransferStatus.FAILED)
        val envThumb = if (isViewOnce) "" else parsed?.envelope?.tb.orEmpty()
        val envDurMs = parsed?.envelope?.dur ?: 0L
        val sizeLabel = SovereignFileSanitizer.formatCompactFileSize(parsed?.envelope?.sz ?: 0L)
        val durationLabel = SovereignFileSanitizer.formatMediaDuration(envDurMs)
        val guardDisplayCapture = isViewOnce || isConfidentialItem
        var isExternalDisplayActive by remember(context, guardDisplayCapture) {
            mutableStateOf(
                guardDisplayCapture &&
                    DisplayPrivacyShield.isExternalOrVirtualDisplayActive(context)
            )
        }
        var accessibilityAudit by remember(context, guardDisplayCapture) {
            mutableStateOf(
                if (guardDisplayCapture) AccessibilitySpywareGuard.evaluate(context) else AccessibilityAuditReport()
            )
        }
        DisposableEffect(context, guardDisplayCapture) {
            if (!guardDisplayCapture) {
                isExternalDisplayActive = false
                accessibilityAudit = AccessibilityAuditReport()
                onDispose {}
            } else {
                val unregisterDisplay = DisplayPrivacyShield.registerExternalDisplayListener(context) { active ->
                    isExternalDisplayActive = active
                }
                val unregisterAccessibility = AccessibilitySpywareGuard.registerListener(context) { report ->
                    accessibilityAudit = report
                }
                onDispose {
                    unregisterDisplay()
                    unregisterAccessibility()
                }
            }
        }
        val isAccessibilityBlocked = guardDisplayCapture && accessibilityAudit.hasUntrustedServices
        val isExternalDisplayBlocked = guardDisplayCapture && (isExternalDisplayActive || isAccessibilityBlocked)

        val localFile = remember(ticketId, wireFileName, downloadingTicketIds, viewOnceLocalFilePath, isViewOnce) {
            if (isViewOnce) {
                viewOnceLocalFilePath?.takeIf { it.isNotBlank() }?.let { path ->
                    File(path).takeIf { it.exists() && it.length() > 0L }
                }
            } else if (ticketId.isNotBlank() && wireFileName.isNotBlank() && !ticketId.startsWith("demo_") && !displayNames.isPending) {
                try {
                    ChatFileHelper.resolveExistingMediaCacheFile(context, ticketId, wireFileName)
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        }
        val isDownloaded = localFile != null

        var burnTriggeredForMsgId by remember(currentMessage.id) { mutableStateOf(false) }
        LaunchedEffect(currentMessage.id, localFile?.absolutePath, isExternalDisplayBlocked) {
            if (isViewOnce && localFile != null && !isExternalDisplayBlocked && !burnTriggeredForMsgId) {
                burnTriggeredForMsgId = true
                onViewOnceContentReady(currentMessage)
            }
        }

        val blurredBitmap = remember(envThumb, isViewOnce) {
            if (isViewOnce) null else MediaPreviewLoader.decodeBlurredThumb(envThumb)
        }
        var loadedBitmap by remember(ticketId, isDownloaded, isViewOnce, localFile?.absolutePath) {
            mutableStateOf(
                if (!isViewOnce && isDownloaded) MediaPreviewLoader.getCachedPreviewBitmap(ticketId, 1440) else null
            )
        }
        var viewOnceVolatileBitmap by remember(localFile?.absolutePath, isViewOnce) {
            mutableStateOf<Bitmap?>(null)
        }
        DisposableEffect(localFile?.absolutePath, isViewOnce) {
            onDispose {
                if (isViewOnce) {
                    viewOnceVolatileBitmap?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
                    viewOnceVolatileBitmap = null
                }
            }
        }
        LaunchedEffect(ticketId, localFile?.absolutePath, isViewOnce) {
            if (localFile != null && (isImage || isVideo)) {
                if (isViewOnce) {
                    viewOnceVolatileBitmap = MediaPreviewLoader.loadPreviewBitmap(
                        context = context,
                        blobId = ticketId,
                        localFile = localFile,
                        mimeType = mimeType,
                        maxDimensionPx = 2048,
                        isVolatile = true
                    )
                } else {
                    loadedBitmap = MediaPreviewLoader.loadPreviewBitmap(
                        context = context,
                        blobId = ticketId,
                        localFile = localFile,
                        mimeType = mimeType,
                        maxDimensionPx = 1440
                    )
                }
            }
        }

        // In-App Protected PDF Renderer state (reads directly from encrypted .lqm via ProxyFileDescriptor)
        var pdfPageCount by remember(localFile?.absolutePath, isPdf) { mutableIntStateOf(0) }
        var currentPdfPage by remember(localFile?.absolutePath, isPdf) { mutableIntStateOf(0) }
        var pdfPageBitmap by remember(localFile?.absolutePath, isPdf) { mutableStateOf<Bitmap?>(null) }
        var pdfRenderError by remember(localFile?.absolutePath, isPdf) { mutableStateOf(false) }

        LaunchedEffect(localFile?.absolutePath, currentPdfPage, isPdf, isExternalDisplayBlocked) {
            if (isPdf && localFile != null && !isExternalDisplayBlocked) {
                scale = 1f
                offsetX = 0f
                offsetY = 0f
                withContext(Dispatchers.IO) {
                    var pfd: ParcelFileDescriptor? = null
                    var proxyCleanup: Closeable? = null
                    var renderer: PdfRenderer? = null
                    try {
                        if (SovereignMediaCache.isEncryptedLqmFile(localFile)) {
                            val opened = SovereignMediaCache.openDecryptedPdfFileDescriptor(
                                context = context,
                                file = localFile,
                                scopeId = ticketId,
                                isVolatile = isViewOnce
                            ) ?: throw IllegalStateException("Unable to unlock encrypted PDF cache")
                            pfd = opened.first
                            proxyCleanup = opened.second
                        } else {
                            pfd = ParcelFileDescriptor.open(localFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        }
                        renderer = PdfRenderer(pfd!!)
                        val count = renderer.pageCount
                        if (count <= 0) {
                            pdfRenderError = true
                            pdfPageCount = 0
                        } else {
                            val safeIndex = currentPdfPage.coerceIn(0, count - 1)
                            renderer.openPage(safeIndex).use { page ->
                                val maxSide = 1600
                                val srcMax = maxOf(page.width, page.height).coerceAtLeast(1)
                                val rScale = maxSide.toFloat() / srcMax.toFloat()
                                val outW = (page.width * rScale).toInt().coerceIn(240, maxSide)
                                val outH = (page.height * rScale).toInt().coerceIn(240, maxSide)
                                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(android.graphics.Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val old = pdfPageBitmap
                                pdfPageBitmap = bmp
                                pdfPageCount = count
                                currentPdfPage = safeIndex
                                pdfRenderError = false
                                if (old != null && old !== bmp && !old.isRecycled) {
                                    old.recycle()
                                }
                            }
                        }
                    } catch (_: Throwable) {
                        pdfRenderError = true
                    } finally {
                        try { renderer?.close() } catch (_: Exception) {}
                        try { pfd?.close() } catch (_: Exception) {}
                        try { proxyCleanup?.close() } catch (_: Exception) {}
                    }
                }
            }
        }
        DisposableEffect(localFile?.absolutePath, isPdf) {
            onDispose {
                pdfPageBitmap?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
                pdfPageBitmap = null
            }
        }

        // Ephemeral In-App Audio Player for View-Once voice/audio notes (streams directly from encrypted .lqm)
        var isPlayingProtectedAudio by remember(localFile?.absolutePath, isAudio) { mutableStateOf(false) }
        DisposableEffect(localFile?.absolutePath, isAudio, isViewOnce, isPlayingProtectedAudio) {
            var player: MediaPlayer? = null
            var audioDataSource: MediaDataSource? = null
            if (isViewOnce && isAudio && localFile != null && !isExternalDisplayBlocked && isPlayingProtectedAudio) {
                try {
                    player = MediaPlayer().apply {
                        if (SovereignMediaCache.isEncryptedLqmFile(localFile)) {
                            audioDataSource = SovereignMediaCache.openMediaDataSource(
                                context = context,
                                file = localFile,
                                scopeId = ticketId,
                                isVolatile = true
                            ) ?: throw IllegalStateException("Encrypted audio key unavailable")
                            setDataSource(audioDataSource!!)
                        } else {
                            setDataSource(localFile.absolutePath)
                        }
                        setOnCompletionListener { isPlayingProtectedAudio = false }
                        prepare()
                        start()
                    }
                } catch (_: Throwable) {
                    isPlayingProtectedAudio = false
                }
            }
            onDispose {
                try { player?.stop() } catch (_: Exception) {}
                try { player?.release() } catch (_: Exception) {}
                try { audioDataSource?.close() } catch (_: Exception) {}
            }
        }

        val activeBitmap = if (isViewOnce) viewOnceVolatileBitmap else (loadedBitmap ?: blurredBitmap)
        val showBottomFilmstrip = !isViewOnce && mediaList.size > 1

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.Black
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // =========================================================================
                // 1. Zoomable Image / In-App Video / Preview Canvas
                // =========================================================================
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            top = 72.dp,
                            bottom = if (showBottomFilmstrip) 124.dp else 72.dp
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isExternalDisplayBlocked) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(56.dp)
                            )
                            Text(
                                text = when {
                                    isAccessibilityBlocked -> "Screen-Reading Service Detected"
                                    else -> "External Display Detected"
                                },
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = when {
                                    isAccessibilityBlocked ->
                                        "Disable non-system Accessibility service (${accessibilityAudit.primaryAppLabel}) before opening protected media."
                                    else ->
                                        "Disconnect HDMI, Miracast, or screen mirroring before opening view-once media."
                                },
                                fontSize = 13.sp,
                                color = Color(0xFFCBD5E1)
                            )
                            if (isAccessibilityBlocked) {
                                Button(
                                    onClick = { AccessibilitySpywareGuard.openAccessibilitySettings(context) },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E758C))
                                ) {
                                    Text("Open Accessibility Settings", color = Color.White, fontSize = 12.5.sp)
                                }
                            }
                        }
                    } else if (isPdf && pdfPageBitmap != null) {
                        val pageBmp = pdfPageBitmap!!
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(currentIndex, currentPdfPage, isDownloaded) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        scale = (scale * zoom).coerceIn(1f, 4f)
                                        if (scale > 1f) {
                                            offsetX += pan.x
                                            offsetY += pan.y
                                        } else {
                                            offsetX = 0f
                                            offsetY = 0f
                                        }
                                    }
                                }
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offsetX,
                                    translationY = offsetY
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = pageBmp.asImageBitmap(),
                                contentDescription = "PDF Page ${currentPdfPage + 1}",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        Surface(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp),
                            shape = RoundedCornerShape(999.dp),
                            color = Color(0xFF0F172A).copy(alpha = 0.88f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                IconButton(
                                    onClick = { if (currentPdfPage > 0) currentPdfPage-- },
                                    enabled = currentPdfPage > 0,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChevronLeft,
                                        contentDescription = "Previous page",
                                        tint = if (currentPdfPage > 0) Color.White else Color(0xFF475569)
                                    )
                                }
                                Text(
                                    text = buildString {
                                        append("Page ${currentPdfPage + 1} / ${pdfPageCount.coerceAtLeast(1)}")
                                        if (isFlattenedPdf) append(" • Flattened PDF")
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                IconButton(
                                    onClick = { if (currentPdfPage < pdfPageCount - 1) currentPdfPage++ },
                                    enabled = currentPdfPage < pdfPageCount - 1,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = "Next page",
                                        tint = if (currentPdfPage < pdfPageCount - 1) Color.White else Color(0xFF475569)
                                    )
                                }
                            }
                        }
                    } else if (isViewOnce && isAudio && localFile != null) {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = Color(0xFF182229),
                            border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f)),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    tint = Color(0xFFF59E0B),
                                    modifier = Modifier.size(48.dp)
                                )
                                Text(
                                    text = "View-once audio",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Button(
                                    onClick = { isPlayingProtectedAudio = !isPlayingProtectedAudio },
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                ) {
                                    Icon(
                                        imageVector = if (isPlayingProtectedAudio) Icons.Default.Stop else Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.White
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (isPlayingProtectedAudio) "Stop Audio" else "Play Once",
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Text(
                                    text = "Audio burns automatically when you close",
                                    fontSize = 11.5.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                        }
                    } else if (isVideo && isPlayingVideo && localFile != null) {
                        key(localFile.absolutePath) {
                            EncryptedInAppVideoPlayer(
                                localFile = localFile,
                                blobId = ticketId,
                                isVolatile = isViewOnce,
                                primaryTeal = primaryTeal,
                                onEndedOrStopped = { isPlayingVideo = false },
                                onPlaybackError = {
                                    isPlayingVideo = false
                                    if (!hideExportControls) {
                                        onSaveToDownloads(currentMessage)
                                    }
                                }
                            )
                        }
                    } else if ((isImage || isVideo) && activeBitmap != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(currentIndex, isDownloaded) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        scale = (scale * zoom).coerceIn(1f, 4f)
                                        if (scale > 1f) {
                                            offsetX += pan.x
                                            offsetY += pan.y
                                        } else {
                                            offsetX = 0f
                                            offsetY = 0f
                                        }
                                    }
                                }
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offsetX,
                                    translationY = offsetY
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                bitmap = activeBitmap.asImageBitmap(),
                                contentDescription = fileName,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = metrics.formPaddingH)
                        ) {
                            Box(
                                modifier = Modifier
                                    .widthIn(max = 460.dp)
                                    .fillMaxWidth(0.92f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xFF182229)),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                    modifier = Modifier.padding(20.dp)
                                ) {
                                    val isDoc = mimeType.contains("pdf", ignoreCase = true) ||
                                        mimeType.contains("doc", ignoreCase = true) ||
                                        (!isVideo && !isImage)
                                    Box(
                                        modifier = Modifier
                                            .size(76.dp)
                                            .clip(CircleShape)
                                            .background(primaryTeal.copy(alpha = 0.20f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                isVideo -> Icons.Default.Videocam
                                                isDoc -> Icons.Default.Description
                                                else -> Icons.Default.Image
                                            },
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(42.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        text = fileName,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    displayNames.sentAsLabel?.let { anonName ->
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Sent as $anonName",
                                            fontSize = 11.5.sp,
                                            color = Color(0xFF8696A0),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Centered Download / Play Overlays when not actively playing video
                    if (!isPlayingVideo && !isExternalDisplayBlocked) {
                        when {
                            isDownloading || isPausedDownload -> {
                                val animatedFrac by animateFloatAsState(
                                    targetValue = transferProgress?.progressFraction ?: 0f,
                                    label = "LightboxProgress"
                                )
                                val pct = transferProgress?.percentInt ?: 0
                                val isRetrying = transferProgress?.status == TransferStatus.AUTO_RETRYING
                                val statusHeading = when {
                                    isPausedDownload -> "Download Paused"
                                    isRetrying && (transferProgress?.retryInSeconds ?: 0) > 0 ->
                                        "Reconnecting • retrying in ${transferProgress?.retryInSeconds ?: 0}s"
                                    else -> "Downloading"
                                }
                                val subLabel = when {
                                    isPausedDownload -> "Tap Download to try again"
                                    transferProgress != null && transferProgress.totalBytes > 0L ->
                                        SovereignFileSanitizer.formatTransferProgressSize(
                                            transferProgress.bytesTransferred,
                                            transferProgress.totalBytes
                                        )
                                    sizeLabel.isNotBlank() -> sizeLabel
                                    else -> "Starting..."
                                }
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = Color(0xFF0F172A).copy(alpha = 0.86f),
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .widthIn(min = 215.dp)
                                            .padding(horizontal = 20.dp, vertical = 16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier.size(60.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (transferProgress != null && transferProgress.totalBytes > 0L) {
                                                CircularProgressIndicator(
                                                    progress = { animatedFrac },
                                                    modifier = Modifier.fillMaxSize(),
                                                    strokeWidth = 4.dp,
                                                    color = if (isRetrying || isPausedDownload) Color(0xFFF59E0B) else Color(0xFF38BDF8),
                                                    trackColor = Color.White.copy(alpha = 0.18f)
                                                )
                                                Text(
                                                    text = "$pct%",
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            } else {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(48.dp),
                                                    strokeWidth = 3.5.dp,
                                                    color = Color(0xFF38BDF8)
                                                )
                                            }
                                        }
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                text = statusHeading,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                            Spacer(modifier = Modifier.height(3.dp))
                                            Text(
                                                text = subLabel,
                                                fontSize = 11.5.sp,
                                                color = Color(0xFFCBD5E1)
                                            )
                                        }
                                        if (isPausedDownload) {
                                            Button(
                                                onClick = { onResumeTransfer(ticketId) },
                                                shape = RoundedCornerShape(10.dp),
                                                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                            ) {
                                                Text(
                                                    text = "↓ Download",
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = Color.White
                                                )
                                            }
                                        } else {
                                            OutlinedButton(
                                                onClick = { onCancelTransfer(ticketId) },
                                                shape = RoundedCornerShape(10.dp),
                                                border = BorderStroke(1.dp, Color(0xFFDC2626).copy(alpha = 0.65f)),
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5))
                                            ) {
                                                Text(
                                                    text = "✕ Cancel",
                                                    fontSize = 12.5.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            !isDownloaded && !displayNames.isPending && !ticketId.startsWith("demo_") && (isImage || isVideo || isPdf) -> {
                                Button(
                                    onClick = { onDownloadMedia(currentMessage) },
                                    shape = RoundedCornerShape(24.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Download",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (sizeLabel.isNotBlank()) "Download ($sizeLabel)" else "Download",
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            isPdf && isDownloaded && pdfRenderError && !hideExportControls -> {
                                Button(
                                    onClick = { onOpenExternalDocument(currentMessage) },
                                    shape = RoundedCornerShape(24.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.OpenInNew,
                                        contentDescription = "Open externally",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Open in External Viewer",
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            isVideo && isDownloaded -> {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Surface(
                                        onClick = { isPlayingVideo = true },
                                        shape = CircleShape,
                                        color = Color.Black.copy(alpha = 0.68f),
                                        border = BorderStroke(1.5.dp, Color.White.copy(alpha = 0.75f)),
                                        modifier = Modifier.size(68.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Play video",
                                                tint = Color.White,
                                                modifier = Modifier.size(38.dp)
                                            )
                                        }
                                    }
                                    if (durationLabel.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = Color.Black.copy(alpha = 0.65f)
                                        ) {
                                            Text(
                                                text = durationLabel,
                                                fontSize = 11.5.sp,
                                                color = Color.White,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // =========================================================================
                // 2. Top App Bar (Sender Name, File Name, Timestamp, Actions)
                // =========================================================================
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding(),
                    color = Color.Black.copy(alpha = 0.78f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            isPlayingVideo = false
                            onClose()
                        }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Close",
                                tint = Color.White
                            )
                        }

                        Spacer(modifier = Modifier.width(4.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (isViewOnce) {
                                    Icon(
                                        imageVector = Icons.Default.LooksOne,
                                        contentDescription = null,
                                        tint = Color(0xFFF59E0B),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = if (currentMessage.isFromMe) "You" else currentMessage.senderName,
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            val metaSubtitle = if (isViewOnce) {
                                listOfNotNull(
                                    "View once",
                                    if (isFlattenedPdf) "Flattened PDF" else null,
                                    "Screenshots blocked"
                                ).joinToString(" • ")
                            } else {
                                listOfNotNull(
                                    fileName.takeIf { it.isNotBlank() },
                                    if (isConfidentialItem) "Confidential" else null,
                                    if (isPdf && isFlattenedPdf) "Flattened PDF" else if (isPdf) "Protected preview" else null,
                                    currentMessage.timestamp.takeIf { it.isNotBlank() }
                                ).joinToString(" • ")
                            }
                            Text(
                                text = metaSubtitle,
                                fontSize = 11.sp,
                                color = if (isViewOnce) Color(0xFFFCD34D) else Color(0xFF8696A0),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!isViewOnce) {
                                displayNames.sentAsLabel?.let { anonName ->
                                    Text(
                                        text = "Sent as $anonName",
                                        fontSize = 10.sp,
                                        color = Color(0xFF8696A0),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        if (isPlayingVideo) {
                            IconButton(onClick = { isPlayingVideo = false }) {
                                Icon(
                                    imageVector = Icons.Default.StopCircle,
                                    contentDescription = "Stop video",
                                    tint = Color.White
                                )
                            }
                        }

                        if (!isViewOnce) {
                            // Star Action (remains allowed inside Confidential chats)
                            IconButton(onClick = { onToggleStar(currentMessage) }) {
                                Icon(
                                    imageVector = if (currentMessage.isStarred) Icons.Default.Star else Icons.Default.StarBorder,
                                    contentDescription = "Star",
                                    tint = if (currentMessage.isStarred) Color(0xFFEAB308) else Color.White
                                )
                            }

                            if (!isConfidentialItem) {
                                // Forward Action
                                IconButton(onClick = { onForward(currentMessage) }) {
                                    Icon(
                                        imageVector = Icons.Default.Forward,
                                        contentDescription = "Forward",
                                        tint = Color.White
                                    )
                                }

                                // Open External / Save Action (hidden strictly for View-Once & Confidential media)
                                if (isPdf && isDownloaded) {
                                    IconButton(onClick = { onOpenExternalDocument(currentMessage) }) {
                                        Icon(
                                            imageVector = Icons.Default.OpenInNew,
                                            contentDescription = "Open with external app",
                                            tint = Color.White
                                        )
                                    }
                                } else {
                                    IconButton(onClick = { onSaveToDownloads(currentMessage) }) {
                                        Icon(
                                            imageVector = Icons.Default.Download,
                                            contentDescription = "Open or Save",
                                            tint = Color.White
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (isConfidentialItem && viewerWatermarkLabel.isNotBlank() && !isExternalDisplayBlocked) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(top = 64.dp, end = 16.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.24f))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = viewerWatermarkLabel,
                            color = Color.White.copy(alpha = 0.42f),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // =========================================================================
                // 3. Bottom Filmstrip Carousel (Hidden for View-Once & Single Document Preview)
                // =========================================================================
                if (showBottomFilmstrip) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
                    color = Color.Black.copy(alpha = 0.85f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${currentIndex + 1} of ${mediaList.size}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFF8696A0)
                            )

                            Row {
                                IconButton(
                                    onClick = { if (currentIndex > 0) currentIndex-- },
                                    enabled = currentIndex > 0,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChevronLeft,
                                        contentDescription = "Previous",
                                        tint = if (currentIndex > 0) Color.White else Color(0xFF475569)
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                IconButton(
                                    onClick = { if (currentIndex < mediaList.size - 1) currentIndex++ },
                                    enabled = currentIndex < mediaList.size - 1,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = "Next",
                                        tint = if (currentIndex < mediaList.size - 1) Color.White else Color(0xFF475569)
                                    )
                                }
                            }
                        }

                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(mediaList) { index, msg ->
                                FilmstripThumbnailTile(
                                    message = msg,
                                    isSelected = index == currentIndex,
                                    downloadingTicketIds = downloadingTicketIds,
                                    primaryTeal = primaryTeal,
                                    onClick = { currentIndex = index }
                                )
                            }
                        }
                    }
                }
                }
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

@Composable
private fun FilmstripThumbnailTile(
    message: ChatMessage,
    isSelected: Boolean,
    downloadingTicketIds: Set<String>,
    primaryTeal: Color,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val parsed = remember(message.text) { SovereignChunkCrypto.decodeDescriptor(message.text) }
    val parts = remember(message.text) {
        if (message.text.startsWith("[MEDIA:")) {
            message.text.removePrefix("[MEDIA:").removeSuffix("]").split(":")
        } else {
            emptyList()
        }
    }
    val mimeType = parsed?.mimeType ?: parts.getOrNull(0) ?: ""
    val blobId = parsed?.blobId ?: parts.getOrNull(1) ?: ""
    val wireName = parsed?.fileName ?: parts.getOrNull(5) ?: ""
    val envThumb = parsed?.envelope?.tb.orEmpty()
    val itemIsVideo = mimeType.contains("video", ignoreCase = true)
    val itemIsImage = mimeType.contains("image", ignoreCase = true)

    val localFile = remember(blobId, wireName, downloadingTicketIds) {
        if (blobId.isNotBlank() && wireName.isNotBlank() && !blobId.startsWith("demo_") && blobId != "pending") {
            try {
                ChatFileHelper.resolveExistingMediaCacheFile(context, blobId, wireName)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }
    val blurredBitmap = remember(envThumb) { MediaPreviewLoader.decodeBlurredThumb(envThumb) }
    var loadedBitmap by remember(blobId, localFile) {
        mutableStateOf(
            if (localFile != null) MediaPreviewLoader.getCachedPreviewBitmap(blobId, 180) else null
        )
    }
    LaunchedEffect(blobId, localFile) {
        if (localFile != null && (itemIsImage || itemIsVideo)) {
            loadedBitmap = MediaPreviewLoader.loadPreviewBitmap(context, blobId, localFile, mimeType, 180)
        }
    }
    val tileBitmap = loadedBitmap ?: blurredBitmap

    Box(
        modifier = Modifier
            .size(54.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (isSelected) Color(0xFF202C33) else Color(0xFF111B21))
            .clickable(onClick = onClick)
            .then(if (isSelected) Modifier.padding(2.dp) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(6.dp),
            color = if (isSelected) primaryTeal.copy(alpha = 0.25f) else Color(0xFF182229),
            border = if (isSelected) BorderStroke(2.dp, primaryTeal) else BorderStroke(0.5.dp, Color(0xFF2A3942))
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (tileBitmap != null) {
                    Image(
                        bitmap = tileBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (itemIsVideo) {
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                } else {
                    Icon(
                        imageVector = if (itemIsVideo) Icons.Default.Videocam else Icons.Default.Image,
                        contentDescription = null,
                        tint = if (isSelected) primaryTeal else Color(0xFF8696A0),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

/**
 * WhatsApp Disappearing Messages Duration Modal Bottom Sheet.
 *
 * Options:
 * - 24 hours (86,400s)
 * - 7 days (604,800s)
 * - 90 days (7,776,000s)
 * - Off (0s)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DisappearingMessagesModal(
    isOpen: Boolean,
    currentSeconds: Long,
    onDismiss: () -> Unit,
    onSelectDuration: (Long) -> Unit,
    primaryTeal: Color = Color(0xFF1E758C),
    cardWhite: Color = Color(0xFFFFFFFF),
    textPrimary: Color = Color(0xFF111B21),
    textSecondary: Color = Color(0xFF667781),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    if (!isOpen) return

    val options = listOf(
        Pair("24 hours", 86400L),
        Pair("7 days", 604800L),
        Pair("90 days", 7776000L),
        Pair("Off", 0L)
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = cardWhite,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFFCBD5E1))
            )
        }
    ) {
        app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
        val metrics = LithoqMetrics
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .responsiveMaxWidth(metrics.maxSheetWidth)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.modalPaddingH)
                .padding(bottom = 28.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(primaryTeal.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Schedule,
                    contentDescription = null,
                    tint = primaryTeal,
                    modifier = Modifier.size(26.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "Disappearing messages",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = textPrimary
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Make messages in this chat disappear for everyone after the chosen duration. Anyone in this chat can change this setting.",
                fontSize = 13.sp,
                color = textSecondary,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(18.dp))

            // Duration Radio Options
            options.forEach { (label, seconds) ->
                val isSelected = currentSeconds == seconds

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            onSelectDuration(seconds)
                            onDismiss()
                        }
                        .padding(vertical = 12.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = {
                            onSelectDuration(seconds)
                            onDismiss()
                        },
                        colors = RadioButtonDefaults.colors(
                            selectedColor = primaryTeal,
                            unselectedColor = textSecondary
                        )
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = label,
                        fontSize = 15.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = textPrimary
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun EncryptedInAppVideoPlayer(
    localFile: File,
    blobId: String,
    isVolatile: Boolean,
    primaryTeal: Color,
    onEndedOrStopped: () -> Unit,
    onPlaybackError: () -> Unit
) {
    val context = LocalContext.current
    var isPrepared by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(true) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var activePlayer by remember { mutableStateOf<MediaPlayer?>(null) }

    LaunchedEffect(activePlayer, isPlaying, isPrepared) {
        while (activePlayer != null && isPrepared && isPlaying) {
            positionMs = runCatching { activePlayer?.currentPosition?.toLong()?.coerceAtLeast(0L) ?: 0L }.getOrDefault(0L)
            delay(180L)
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        var holderRef by remember { mutableStateOf<SurfaceHolder?>(null) }

        DisposableEffect(localFile.absolutePath, blobId, isVolatile) {
            var mp: MediaPlayer? = null
            var dataSource: MediaDataSource? = null
            try {
                mp = MediaPlayer().apply {
                    if (SovereignMediaCache.isEncryptedLqmFile(localFile)) {
                        dataSource = SovereignMediaCache.openMediaDataSource(
                            context = context,
                            file = localFile,
                            scopeId = blobId,
                            isVolatile = isVolatile
                        ) ?: throw IllegalStateException("Encrypted video cache key unavailable")
                        setDataSource(dataSource!!)
                    } else {
                        setDataSource(localFile.absolutePath)
                    }
                    holderRef?.let { setDisplay(it) }
                    setOnPreparedListener { prepared ->
                        isPrepared = true
                        durationMs = prepared.duration.toLong().coerceAtLeast(0L)
                        prepared.isLooping = false
                        prepared.start()
                        isPlaying = true
                    }
                    setOnCompletionListener {
                        isPlaying = false
                        onEndedOrStopped()
                    }
                    setOnErrorListener { _, _, _ ->
                        isPlaying = false
                        onPlaybackError()
                        true
                    }
                    prepareAsync()
                }
                activePlayer = mp
            } catch (_: Throwable) {
                onPlaybackError()
            }
            onDispose {
                activePlayer = null
                try { mp?.stop() } catch (_: Exception) {}
                try { mp?.release() } catch (_: Exception) {}
                try { dataSource?.close() } catch (_: Exception) {}
            }
        }

        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            holderRef = holder
                            runCatching { activePlayer?.setDisplay(holder) }
                        }

                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            holderRef = null
                            runCatching { activePlayer?.setDisplay(null) }
                        }
                    })
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF0F172A).copy(alpha = 0.84f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(
                    onClick = {
                        val mp = activePlayer ?: return@IconButton
                        if (isPrepared) {
                            if (mp.isPlaying) {
                                mp.pause()
                                isPlaying = false
                            } else {
                                mp.start()
                                isPlaying = true
                            }
                        }
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        tint = Color.White
                    )
                }
                val frac = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                Slider(
                    value = frac,
                    onValueChange = { nextFrac ->
                        val mp = activePlayer ?: return@Slider
                        if (isPrepared && durationMs > 0L) {
                            val target = (durationMs * nextFrac).toInt()
                            runCatching {
                                mp.seekTo(target)
                                positionMs = target.toLong()
                            }
                        }
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = primaryTeal,
                        activeTrackColor = primaryTeal,
                        inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                    ),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = SovereignFileSanitizer.formatMediaDuration(positionMs).ifBlank { "0:00" },
                    fontSize = 11.sp,
                    color = Color(0xFFCBD5E1),
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
