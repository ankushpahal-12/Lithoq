package app.platform.client.ui.screens.chat.scheduled

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ScheduleSend
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.dao.ScheduledMessageRecord
import app.platform.client.core.database.scheduled.ScheduledRepeatType
import app.platform.client.core.database.scheduled.ScheduledRuleCalculator
import app.platform.client.core.database.scheduled.ScheduledRuleSpec
import app.platform.client.repository.SaveScheduledOutcome
import app.platform.client.repository.SavedScheduledUiItem
import app.platform.client.repository.ScheduledMessageRepository
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.launch

private enum class ScheduledFilterTab(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    PAUSED("Paused"),
    FAILED("Failed")
}

/**
 * Full-screen overlay for managing recurring Option A pre-sealed scheduled messages.
 * Works both per-chat (via chat overflow/banner) and globally (via Settings -> Scheduled messages).
 * Confidential drafts stay masked in global view and are protected from plaintext search leakage.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SavedScheduledMessagesScreen(
    isOpen: Boolean,
    conversationIdFilter: String? = null,
    overrideItems: List<SavedScheduledUiItem>? = null,
    onOverrideEdit: ((SavedScheduledUiItem, ScheduledRuleSpec) -> Unit)? = null,
    onOverridePause: ((SavedScheduledUiItem) -> Unit)? = null,
    onOverrideResume: ((SavedScheduledUiItem) -> Unit)? = null,
    onOverrideSkipNext: ((SavedScheduledUiItem) -> Unit)? = null,
    onOverrideDelete: ((SavedScheduledUiItem) -> Unit)? = null,
    onCreateNew: (() -> Unit)? = null,
    onClose: () -> Unit,
    onOpenChat: ((SavedScheduledUiItem) -> Unit)? = null,
    onSchedulesMutated: () -> Unit = {},
    primaryTeal: Color = Color(0xFF1E758C),
    textPrimary: Color = Color(0xFF0F172A),
    textSecondary: Color = Color(0xFF64748B),
    borderLight: Color = Color(0xFFE2E8F0)
) {
    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val repo = remember { ScheduledMessageRepository.getInstance() }
        val isGlobalMode = conversationIdFilter.isNullOrBlank()

        var items by remember { mutableStateOf<List<SavedScheduledUiItem>>(emptyList()) }
        var isLoading by remember { mutableStateOf(true) }
        var isSearchActive by remember { mutableStateOf(false) }
        var searchQuery by remember { mutableStateOf("") }
        var selectedFilter by remember { mutableStateOf(ScheduledFilterTab.ALL) }
        var editTarget by remember { mutableStateOf<ScheduleMessageSheetTarget?>(null) }
        var pendingDeleteItem by remember { mutableStateOf<SavedScheduledUiItem?>(null) }

        BackHandler(enabled = isOpen) {
            when {
                pendingDeleteItem != null -> pendingDeleteItem = null
                isSearchActive -> {
                    isSearchActive = false
                    searchQuery = ""
                }
                else -> onClose()
            }
        }

        suspend fun reloadList() {
            items = overrideItems ?: repo.getSavedScheduledMessages(context, conversationIdFilter)
            isLoading = false
        }

        LaunchedEffect(isOpen, conversationIdFilter, overrideItems) {
            if (isOpen) {
                isLoading = true
                reloadList()
            } else {
                isSearchActive = false
                searchQuery = ""
                selectedFilter = ScheduledFilterTab.ALL
                editTarget = null
                pendingDeleteItem = null
            }
        }

        LaunchedEffect(isOpen, conversationIdFilter) {
            if (!isOpen || overrideItems != null) return@LaunchedEffect
            ScheduledMessageRepository.scheduledUpdates.collect {
                reloadList()
            }
        }

        val activeCount = remember(items) {
            items.count { it.status == ScheduledMessageRecord.STATUS_ACTIVE }
        }
        val pausedCount = remember(items) {
            items.count { it.status == ScheduledMessageRecord.STATUS_PAUSED }
        }
        val failedCount = remember(items) {
            items.count { it.status == ScheduledMessageRecord.STATUS_FAILED }
        }

        val filteredItems = remember(items, selectedFilter, searchQuery) {
            val statusFiltered = when (selectedFilter) {
                ScheduledFilterTab.ALL -> items
                ScheduledFilterTab.ACTIVE -> items.filter { it.status == ScheduledMessageRecord.STATUS_ACTIVE }
                ScheduledFilterTab.PAUSED -> items.filter { it.status == ScheduledMessageRecord.STATUS_PAUSED }
                ScheduledFilterTab.FAILED -> items.filter { it.status == ScheduledMessageRecord.STATUS_FAILED }
            }
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) {
                statusFiltered
            } else {
                statusFiltered.filter { item ->
                    item.conversationTitle.lowercase().contains(q) ||
                        item.repeatBadge.lowercase().contains(q) ||
                        item.nextSendLabel.lowercase().contains(q) ||
                        (!item.isConfidentialMasked && item.displayPreviewText.lowercase().contains(q))
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.White
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
            ) {
                TopAppBar(
                    title = {
                        if (isSearchActive) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp)
                                    .background(Color(0xFFF1F5F9), CircleShape)
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    singleLine = true,
                                    textStyle = TextStyle(fontSize = 14.sp, color = textPrimary),
                                    cursorBrush = SolidColor(primaryTeal),
                                    modifier = Modifier.weight(1f),
                                    decorationBox = { inner ->
                                        if (searchQuery.isEmpty()) {
                                            Text(
                                                text = "Search scheduled messages...",
                                                fontSize = 13.5.sp,
                                                color = textSecondary
                                            )
                                        }
                                        inner()
                                    }
                                )
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Clear",
                                            tint = textSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        } else {
                            Column {
                                Text(
                                    text = if (isGlobalMode) "Scheduled Messages" else "Chat Schedules",
                                    fontSize = 17.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                                Text(
                                    text = "$activeCount active · ${items.size} total",
                                    fontSize = 12.sp,
                                    color = textSecondary
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (isSearchActive) {
                                    isSearchActive = false
                                    searchQuery = ""
                                } else {
                                    onClose()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = textPrimary
                            )
                        }
                    },
                    actions = {
                        if (!isSearchActive && items.isNotEmpty()) {
                            IconButton(onClick = { isSearchActive = true }) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Search scheduled messages",
                                    tint = textPrimary
                                )
                            }
                        }
                        if (!isSearchActive && !isGlobalMode && onCreateNew != null) {
                            IconButton(
                                onClick = {
                                    onClose()
                                    onCreateNew()
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Schedule new message",
                                    tint = primaryTeal
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
                )

                HorizontalDivider(thickness = 0.6.dp, color = borderLight)

                // Animated Filter Strip
                if (items.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFFFBFDFF))
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ScheduledFilterTab.entries.forEach { tab ->
                            val countForTab = when (tab) {
                                ScheduledFilterTab.ALL -> items.size
                                ScheduledFilterTab.ACTIVE -> activeCount
                                ScheduledFilterTab.PAUSED -> pausedCount
                                ScheduledFilterTab.FAILED -> failedCount
                            }
                            val selected = selectedFilter == tab
                            val chipBg by animateColorAsState(
                                targetValue = if (selected) Color(0xFFE6F4F8) else Color.White,
                                animationSpec = tween(160),
                                label = "filterTabBg"
                            )
                            val chipText by animateColorAsState(
                                targetValue = if (selected) primaryTeal else textSecondary,
                                animationSpec = tween(160),
                                label = "filterTabText"
                            )
                            Surface(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable { selectedFilter = tab },
                                shape = RoundedCornerShape(20.dp),
                                color = chipBg,
                                border = BorderStroke(
                                    0.7.dp,
                                    if (selected) primaryTeal else borderLight
                                )
                            ) {
                                Text(
                                    text = if (countForTab > 0) "${tab.label} ($countForTab)" else tab.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = chipText,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                    HorizontalDivider(thickness = 0.6.dp, color = borderLight)
                }

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = primaryTeal,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    filteredItems.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = LithoqMetrics.screenPaddingH),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                modifier = Modifier.responsiveMaxWidth(LithoqMetrics.maxFormWidth),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(64.dp)
                                        .background(Color(0xFFE6F4F8), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ScheduleSend,
                                        contentDescription = null,
                                        tint = primaryTeal,
                                        modifier = Modifier.size(30.dp)
                                    )
                                }
                                Text(
                                    text = when {
                                        searchQuery.isNotBlank() -> "No matching schedules"
                                        selectedFilter != ScheduledFilterTab.ALL -> "No ${selectedFilter.label.lowercase()} schedules"
                                        else -> "No scheduled messages"
                                    },
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                                Text(
                                    text = "Long-press Send in any chat or tap the schedule icon while typing to set once or recurring messages.",
                                    fontSize = 13.sp,
                                    color = textSecondary,
                                    lineHeight = 19.sp
                                )
                                if (!isGlobalMode && onCreateNew != null && searchQuery.isBlank() && selectedFilter == ScheduledFilterTab.ALL) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    FilledTonalButton(
                                        onClick = {
                                            onClose()
                                            onCreateNew()
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = Color(0xFFE6F4F8),
                                            contentColor = primaryTeal
                                        )
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Schedule a message",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.5.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 4.dp)
                        ) {
                            items(
                                items = filteredItems,
                                key = { it.scheduleId }
                            ) { item ->
                                SavedScheduledFlatRow(
                                    modifier = Modifier.animateItem(),
                                    item = item,
                                    isGlobalMode = isGlobalMode,
                                    primaryTeal = primaryTeal,
                                    textPrimary = textPrimary,
                                    textSecondary = textSecondary,
                                    onPause = {
                                        if (onOverridePause != null) {
                                            onOverridePause(item)
                                        } else {
                                            scope.launch {
                                                val ok = repo.pauseSchedule(context, item.scheduleId)
                                                reloadList()
                                                onSchedulesMutated()
                                                if (ok) {
                                                    Toast.makeText(context, "Schedule paused", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    },
                                    onResume = {
                                        if (onOverrideResume != null) {
                                            onOverrideResume(item)
                                        } else {
                                            scope.launch {
                                                when (val outcome = repo.resumeSchedule(context, item.scheduleId)) {
                                                    is SaveScheduledOutcome.Saved -> {
                                                        reloadList()
                                                        onSchedulesMutated()
                                                        val label = ScheduledRuleCalculator.formatNextSendLabel(
                                                            outcome.record.nextTriggerAtMs
                                                        )
                                                        Toast.makeText(context, "Resumed · Next send $label", Toast.LENGTH_SHORT).show()
                                                    }
                                                    is SaveScheduledOutcome.Rejected -> {
                                                        reloadList()
                                                        Toast.makeText(context, outcome.reason, Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    onSkipNext = {
                                        if (onOverrideSkipNext != null) {
                                            onOverrideSkipNext(item)
                                        } else {
                                            scope.launch {
                                                val ok = repo.skipNextOccurrence(context, item.scheduleId)
                                                reloadList()
                                                onSchedulesMutated()
                                                if (ok) {
                                                    Toast.makeText(context, "Skipped next occurrence", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    },
                                    onEdit = {
                                        if (item.isConfidentialMasked) {
                                            Toast.makeText(
                                                context,
                                                "Open the confidential chat to view or edit this message.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            onOpenChat?.invoke(item)
                                        } else {
                                            editTarget = ScheduleMessageSheetTarget(
                                                conversationId = item.conversationId,
                                                peerAccountId = item.peerAccountId,
                                                peerName = item.conversationTitle,
                                                isGroup = item.isGroup,
                                                isConfidential = item.isConfidential,
                                                initialDraftText = item.rawEditableContent,
                                                existingSchedule = item
                                            )
                                        }
                                    },
                                    onOpenChat = onOpenChat?.let { cb -> { cb(item) } },
                                    onDelete = { pendingDeleteItem = item }
                                )
                                HorizontalDivider(
                                    thickness = 0.6.dp,
                                    color = borderLight,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom-to-Up Edit Sheet
        ScheduleMessageBottomSheet(
            target = editTarget,
            onDismiss = { editTarget = null },
            onSaveSchedule = { target, spec ->
                val editingItem = target.existingSchedule
                if (onOverrideEdit != null && editingItem != null) {
                    onOverrideEdit(editingItem, spec)
                    editTarget = null
                    return@ScheduleMessageBottomSheet
                }
                scope.launch {
                    val outcome = repo.createOrUpdateScheduledMessage(
                        context = context,
                        conversationId = target.conversationId,
                        peerAccountId = target.peerAccountId,
                        spec = spec,
                        existingScheduleId = editingItem?.scheduleId
                    )
                    when (outcome) {
                        is SaveScheduledOutcome.Saved -> {
                            editTarget = null
                            reloadList()
                            onSchedulesMutated()
                            val label = ScheduledRuleCalculator.formatNextSendLabel(
                                outcome.record.nextTriggerAtMs
                            )
                            val suffix = if (outcome.autoEnabledNotifications) " (Notifications turned on)" else ""
                            Toast.makeText(
                                context,
                                "Schedule updated · Next send $label$suffix",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        is SaveScheduledOutcome.Rejected -> {
                            Toast.makeText(context, outcome.reason, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onDeleteSchedule = { target ->
                val idToDelete = target.existingSchedule?.scheduleId ?: return@ScheduleMessageBottomSheet
                if (onOverrideDelete != null) {
                    target.existingSchedule.let(onOverrideDelete)
                    editTarget = null
                    return@ScheduleMessageBottomSheet
                }
                scope.launch {
                    repo.deleteSchedule(context, idToDelete)
                    editTarget = null
                    reloadList()
                    onSchedulesMutated()
                    Toast.makeText(context, "Scheduled message deleted", Toast.LENGTH_SHORT).show()
                }
            },
            primaryTeal = primaryTeal,
            textPrimary = textPrimary,
            textSecondary = textSecondary
        )

        // Bottom-to-Up Delete Confirmation Sheet
        val targetDelete = pendingDeleteItem
        if (targetDelete != null) {
            val confirmSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { pendingDeleteItem = null },
                sheetState = confirmSheetState,
                containerColor = Color.White,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "Delete scheduled message?",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                    Text(
                        text = "This removes the schedule (${targetDelete.repeatBadge}) for ${targetDelete.conversationTitle} and wipes pre-sealed pending sends from this device.",
                        fontSize = 13.sp,
                        color = textSecondary,
                        lineHeight = 18.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { pendingDeleteItem = null },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text("Cancel", color = textSecondary, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = {
                                val toDelete = targetDelete
                                pendingDeleteItem = null
                                if (onOverrideDelete != null) {
                                    onOverrideDelete(toDelete)
                                } else {
                                    scope.launch {
                                        repo.deleteSchedule(context, toDelete.scheduleId)
                                        reloadList()
                                        onSchedulesMutated()
                                        Toast.makeText(context, "Scheduled message deleted", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1.2f)
                                .heightIn(min = 46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                        ) {
                            Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun SavedScheduledFlatRow(
    modifier: Modifier = Modifier,
    item: SavedScheduledUiItem,
    isGlobalMode: Boolean,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onSkipNext: () -> Unit,
    onEdit: () -> Unit,
    onOpenChat: (() -> Unit)?,
    onDelete: () -> Unit
) {
    val statusColors = when (item.status) {
        ScheduledMessageRecord.STATUS_ACTIVE -> Triple("Active", Color(0xFF047857), Color(0xFFECFDF5))
        ScheduledMessageRecord.STATUS_PAUSED -> Triple("Paused", Color(0xFFB45309), Color(0xFFFFFBEB))
        ScheduledMessageRecord.STATUS_FAILED -> Triple("Failed", Color(0xFFB91C1C), Color(0xFFFEF2F2))
        else -> Triple("Ended", Color(0xFF475569), Color(0xFFF1F5F9))
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        // Badges + Title Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFE6F4F8)
                ) {
                    Text(
                        text = item.repeatBadge,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = primaryTeal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusColors.third
                ) {
                    Text(
                        text = statusColors.first,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColors.second,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                if (item.isConfidential) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Confidential",
                        tint = primaryTeal,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }

            if (item.repeatType != ScheduledRepeatType.ONCE && (item.maxCount > 0 || item.sentCount > 0)) {
                Text(
                    text = if (item.maxCount > 0) "Sent ${item.sentCount}/${item.maxCount}" else "Sent ${item.sentCount}×",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = textSecondary
                )
            }
        }

        // Next Send + Optional Chat Title
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = item.nextSendLabel,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (item.status == ScheduledMessageRecord.STATUS_FAILED) Color(0xFFDC2626) else textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (isGlobalMode) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = item.conversationTitle,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Status reason for Paused / Failed / Ended
        if (item.status != ScheduledMessageRecord.STATUS_ACTIVE && item.lastResult.isNotBlank()) {
            Text(
                text = item.lastResult,
                fontSize = 11.5.sp,
                color = statusColors.second,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Message Preview (redacted cleanly in global confidential view)
        Text(
            text = item.displayPreviewText,
            fontSize = 13.5.sp,
            fontStyle = if (item.isConfidentialMasked) FontStyle.Italic else FontStyle.Normal,
            color = if (item.isConfidentialMasked) textSecondary else textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 18.sp
        )

        // Tactile Action Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when (item.status) {
                ScheduledMessageRecord.STATUS_ACTIVE -> {
                    ScheduleActionLink(
                        icon = Icons.Default.PauseCircleOutline,
                        label = "Pause",
                        tint = textSecondary,
                        onClick = onPause
                    )
                    if (item.repeatType != ScheduledRepeatType.ONCE) {
                        ScheduleActionLink(
                            icon = Icons.Default.SkipNext,
                            label = "Skip next",
                            tint = primaryTeal,
                            onClick = onSkipNext
                        )
                    }
                }
                ScheduledMessageRecord.STATUS_PAUSED -> {
                    ScheduleActionLink(
                        icon = Icons.Default.PlayCircleOutline,
                        label = "Resume",
                        tint = primaryTeal,
                        onClick = onResume
                    )
                }
                else -> Unit
            }

            if (!item.isConfidentialMasked && item.status != ScheduledMessageRecord.STATUS_FAILED) {
                ScheduleActionLink(
                    icon = Icons.Default.Edit,
                    label = "Edit",
                    tint = textSecondary,
                    onClick = onEdit
                )
            }

            if (isGlobalMode && onOpenChat != null) {
                ScheduleActionLink(
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    label = "Open chat",
                    tint = primaryTeal,
                    onClick = onOpenChat
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            ScheduleActionLink(
                icon = Icons.Default.DeleteOutline,
                label = "Delete",
                tint = Color(0xFFDC2626),
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun ScheduleActionLink(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = tint
        )
    }
}
