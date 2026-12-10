package app.platform.client.ui.screens.call

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.platform.client.core.database.dao.CallLogEntity
import app.platform.client.core.database.dao.CallLogPeerSummary
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.repository.CallDayGroup
import app.platform.client.repository.CallHistoryRepository
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.theme.LithoqMetrics
import kotlinx.coroutines.launch

/**
 * Cardless Calls Tab & Complete Call History Timeline:
 * - No rounded cards around call log rows: clean flat rows separated by subtle hairline dividers.
 * - Clicking any contact row opens their Complete Call History grouped by full Day & Date
 *   with exact start–end times, duration, direction, and outcome.
 */
@Composable
fun CallHistoryTabScreen(
    onStartCall: () -> Unit = {},
    primaryTeal: Color = Color(0xFF1E758C),
    textPrimary: Color = Color(0xFF0F172A),
    textSecondary: Color = Color(0xFF64748B),
    borderLight: Color = Color(0xFFF1F5F9)
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val historyRepo = remember { CallHistoryRepository.getInstance(context) }
    val startEncryptedCall = rememberEncryptedCallLauncher(context, scope)

    val localHistoryEnabled by historyRepo.localHistoryEnabled.collectAsState()
    val peerSummaries by historyRepo.peerSummaries.collectAsState()
    val historyVersion by historyRepo.historyVersion.collectAsState()

    var selectedPeerSummary by remember { mutableStateOf<CallLogPeerSummary?>(null) }
    var selectedPeerGroups by remember { mutableStateOf<List<CallDayGroup>>(emptyList()) }
    var canUseFullScreenIntent by remember {
        mutableStateOf(SovereignNotificationChannels.canUseFullScreenIntent(context))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canUseFullScreenIntent = SovereignNotificationChannels.canUseFullScreenIntent(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        historyRepo.syncPreferenceState()
        historyRepo.refreshPeerSummaries()
    }

    LaunchedEffect(selectedPeerSummary?.latestCall?.peerKey, historyVersion, localHistoryEnabled) {
        val currentPeer = selectedPeerSummary
        selectedPeerGroups = if (currentPeer != null && localHistoryEnabled) {
            historyRepo.loadCompleteHistoryForPeer(currentPeer.latestCall.peerKey)
        } else {
            emptyList()
        }
    }

    val activeDetailPeer = selectedPeerSummary
    if (activeDetailPeer != null) {
        BackHandler {
            selectedPeerSummary = null
        }

        CallDetailHistoryPane(
            summary = activeDetailPeer,
            dayGroups = selectedPeerGroups,
            onBackClick = { selectedPeerSummary = null },
            onCallClick = { isVideo ->
                val target = activeDetailPeer.latestCall
                startEncryptedCall(target.peerDisplayName, target.peerAccountId, isVideo)
            },
            onDeleteEntry = { entry ->
                scope.launch {
                    historyRepo.deleteCall(entry.callId)
                }
            },
            onClearPeerHistory = {
                scope.launch {
                    historyRepo.deletePeerHistory(activeDetailPeer.latestCall.peerKey)
                    selectedPeerSummary = null
                }
            },
            primaryTeal = primaryTeal,
            textPrimary = textPrimary,
            textSecondary = textSecondary,
            borderLight = borderLight
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        val metrics = LithoqMetrics

        // Clean Header with History Toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Recent",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = textSecondary
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (localHistoryEnabled && peerSummaries.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            scope.launch { historyRepo.clearAllHistory() }
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Clear call history",
                            tint = textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                HistoryPrivacyPill(
                    enabled = localHistoryEnabled,
                    onClick = {
                        scope.launch {
                            historyRepo.setLocalHistoryEnabled(!localHistoryEnabled)
                        }
                    }
                )
            }
        }

        if (!canUseFullScreenIntent) {
            Surface(
                onClick = {
                    SovereignNotificationChannels.launchFullScreenIntentSettings(context)
                },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFFFEF7EC),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = metrics.screenPaddingH)
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = Color(0xFFB45309),
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Allow full-screen call alerts",
                            color = Color(0xFF92400E),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Tap to wake your screen for incoming calls",
                            color = Color(0xFFB45309),
                            fontSize = 11.5.sp
                        )
                    }
                    Text(
                        text = "Allow",
                        color = Color(0xFFB45309),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        when {
            !localHistoryEnabled -> {
                CallHistoryEmptyNotice(
                    title = "Call history is off",
                    subtitle = "New calls won't be saved to this device.",
                    ctaText = "Start a call",
                    onCtaClick = onStartCall,
                    primaryTeal = primaryTeal,
                    textPrimary = textPrimary,
                    textSecondary = textSecondary
                )
            }

            peerSummaries.isEmpty() -> {
                CallHistoryEmptyNotice(
                    title = "No recent calls",
                    subtitle = "Start a private voice or video call with anyone on Lithoq.",
                    ctaText = "Start a call",
                    onCtaClick = onStartCall,
                    primaryTeal = primaryTeal,
                    textPrimary = textPrimary,
                    textSecondary = textSecondary
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 2.dp, bottom = 104.dp)
                ) {
                    items(
                        items = peerSummaries,
                        key = { it.latestCall.peerKey }
                    ) { summary ->
                        FlatCallSummaryRow(
                            summary = summary,
                            horizontalPadding = metrics.screenPaddingH,
                            onRowClick = { selectedPeerSummary = summary },
                            onQuickCallClick = {
                                val latest = summary.latestCall
                                startEncryptedCall(
                                    latest.peerDisplayName,
                                    latest.peerAccountId,
                                    latest.isVideo
                                )
                            },
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            modifier = Modifier.animateItem()
                        )
                        HorizontalDivider(
                            color = borderLight,
                            thickness = 0.7.dp,
                            modifier = Modifier.padding(start = metrics.screenPaddingH + 60.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FlatCallSummaryRow(
    summary: CallLogPeerSummary,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onRowClick: () -> Unit,
    onQuickCallClick: () -> Unit,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    modifier: Modifier = Modifier
) {
    val latest = summary.latestCall
    val isIncoming = latest.direction.equals("INCOMING", ignoreCase = true)
    val isMissed = isIncoming && latest.isMissedOrUnanswered
    val titleColor = if (isMissed) Color(0xFFDC2626) else textPrimary
    val arrowTint = when {
        isMissed -> Color(0xFFDC2626)
        isIncoming -> Color(0xFF10B981)
        else -> primaryTeal
    }
    val initials = latest.peerDisplayName.trim()
        .split(Regex("\\s+"))
        .take(2)
        .mapNotNull { it.firstOrNull()?.uppercaseChar() }
        .joinToString("")
        .ifBlank { latest.peerDisplayName.take(1).uppercase().ifBlank { "L" } }
    val timeLabel = CallHistoryRepository.formatSummaryTimestamp(latest.startedAtEpochMs)
    val durationOrStatus = if (latest.durationSeconds > 0L) {
        CallHistoryRepository.formatDurationCompact(latest.durationSeconds)
    } else {
        CallHistoryRepository.describeOutcome(latest)
    }
    val countSuffix = if (summary.totalCallsCount > 1) " (${summary.totalCallsCount})" else ""

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onRowClick)
            .padding(horizontal = horizontalPadding, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SovereignCircularAvatar(
            identifier = latest.peerAccountId?.takeIf { it.isNotBlank() } ?: latest.peerDisplayName,
            initials = initials,
            localPath = null,
            size = 46.dp,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${latest.peerDisplayName}$countSuffix",
                color = titleColor,
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(3.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = if (isIncoming) {
                        Icons.AutoMirrored.Filled.CallReceived
                    } else {
                        Icons.AutoMirrored.Filled.CallMade
                    },
                    contentDescription = null,
                    tint = arrowTint,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "$timeLabel · $durationOrStatus",
                    color = if (isMissed) Color(0xFFDC2626).copy(alpha = 0.85f) else textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        IconButton(onClick = onQuickCallClick) {
            Icon(
                imageVector = if (latest.isVideo) Icons.Default.Videocam else Icons.Default.Call,
                contentDescription = "Start call",
                tint = primaryTeal
            )
        }
    }
}

@Composable
private fun CallDetailHistoryPane(
    summary: CallLogPeerSummary,
    dayGroups: List<CallDayGroup>,
    onBackClick: () -> Unit,
    onCallClick: (isVideo: Boolean) -> Unit,
    onDeleteEntry: (CallLogEntity) -> Unit,
    onClearPeerHistory: () -> Unit,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    val peer = summary.latestCall
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
    ) {
        // Detail Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                IconButton(onClick = onBackClick) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back to Calls",
                        tint = textPrimary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = peer.peerDisplayName,
                        color = textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    peer.peerUsername?.takeIf { it.isNotBlank() }?.let { handle ->
                        Text(
                            text = if (handle.startsWith("@")) handle else "@$handle",
                            color = textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onCallClick(false) }) {
                    Icon(
                        imageVector = Icons.Default.Call,
                        contentDescription = "Voice call",
                        tint = primaryTeal
                    )
                }
                IconButton(onClick = { onCallClick(true) }) {
                    Icon(
                        imageVector = Icons.Default.Videocam,
                        contentDescription = "Video call",
                        tint = primaryTeal
                    )
                }
                IconButton(onClick = onClearPeerHistory) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Clear history with contact",
                        tint = textSecondary
                    )
                }
            }
        }

        HorizontalDivider(color = borderLight)

        if (dayGroups.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No calls yet with ${peer.peerDisplayName}.",
                    color = textSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 104.dp)
            ) {
                dayGroups.forEach { group ->
                    item(key = "hdr_${group.dayLabel}") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFF8FAFC))
                                .padding(horizontal = 16.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = group.dayLabel,
                                color = textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        HorizontalDivider(color = borderLight)
                    }

                    items(
                        items = group.entries,
                        key = { it.callId }
                    ) { entry ->
                        CompleteHistoryTimelineRow(
                            entry = entry,
                            onDeleteClick = { onDeleteEntry(entry) },
                            textPrimary = textPrimary,
                            textSecondary = textSecondary
                        )
                        HorizontalDivider(color = borderLight)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompleteHistoryTimelineRow(
    entry: CallLogEntity,
    onDeleteClick: () -> Unit,
    textPrimary: Color,
    textSecondary: Color
) {
    val isIncoming = entry.direction.equals("INCOMING", ignoreCase = true)
    val isMissed = isIncoming && entry.isMissedOrUnanswered
    val iconColor = when {
        isMissed -> Color(0xFFDC2626)
        isIncoming -> Color(0xFF10B981)
        else -> Color(0xFF0284C7)
    }
    val kindColor = if (isMissed) Color(0xFFDC2626) else textPrimary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = if (isIncoming) {
                    Icons.AutoMirrored.Filled.CallReceived
                } else {
                    Icons.AutoMirrored.Filled.CallMade
                },
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(16.dp)
            )
            Column {
                Text(
                    text = CallHistoryRepository.describeKind(entry),
                    color = kindColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = CallHistoryRepository.formatTimeRange(entry),
                    color = textSecondary,
                    fontSize = 12.sp
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = CallHistoryRepository.formatDurationCompact(entry.durationSeconds),
                    color = textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = CallHistoryRepository.describeOutcome(entry),
                    color = textSecondary,
                    fontSize = 11.5.sp
                )
            }

            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Delete log entry",
                    tint = textSecondary.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun HistoryPrivacyPill(
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bgColor by animateColorAsState(
        targetValue = if (enabled) Color(0xFFE6F4F8) else Color(0xFFFEF3C7),
        animationSpec = tween(160),
        label = "HistoryPillBg"
    )
    val textColor by animateColorAsState(
        targetValue = if (enabled) Color(0xFF1E758C) else Color(0xFFB45309),
        animationSpec = tween(160),
        label = "HistoryPillText"
    )
    val label = if (enabled) "History: On" else "History: Off"

    Surface(
        onClick = onClick,
        color = bgColor,
        shape = CircleShape
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun CallHistoryEmptyNotice(
    title: String,
    subtitle: String,
    ctaText: String,
    onCtaClick: () -> Unit,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(primaryTeal.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Call,
                contentDescription = null,
                tint = primaryTeal,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = title,
            color = textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = subtitle,
            color = textSecondary,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp
        )
        Spacer(modifier = Modifier.height(18.dp))
        Button(
            onClick = onCtaClick,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
        ) {
            Icon(
                imageVector = Icons.Default.Call,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = ctaText,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
