package app.platform.client.ui.screens.chat.remainders

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.remainders.ReminderRuleCalculator
import app.platform.client.core.database.remainders.ReminderScheduleSpec
import app.platform.client.repository.ReminderRepository
import app.platform.client.repository.SaveReminderOutcome
import app.platform.client.repository.SavedReminderUiItem
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Full-screen Saved Message Reminders overlay backed by encrypted SQLCipher storage.
 * Uses flat divider-separated rows (no card wrappers) with Open message, Edit, and Delete actions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedRemindersScreen(
    isOpen: Boolean,
    conversationIdFilter: String? = null,
    overrideItems: List<SavedReminderUiItem>? = null,
    onOverrideEdit: ((SavedReminderUiItem) -> Unit)? = null,
    onOverrideDelete: ((SavedReminderUiItem) -> Unit)? = null,
    onClose: () -> Unit,
    onJumpToMessage: (SavedReminderUiItem) -> Unit,
    onRemindersMutated: () -> Unit = {},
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
        BackHandler(enabled = isOpen) {
            onClose()
        }

        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val repo = remember { ReminderRepository.getInstance() }

        var reminders by remember { mutableStateOf<List<SavedReminderUiItem>>(emptyList()) }
        var isLoading by remember { mutableStateOf(true) }
        var isSearchActive by remember { mutableStateOf(false) }
        var searchQuery by remember { mutableStateOf("") }
        var editTarget by remember { mutableStateOf<SetReminderSheetTarget?>(null) }

        suspend fun reloadList() {
            reminders = overrideItems ?: repo.getSavedReminders(context, conversationIdFilter)
            isLoading = false
        }

        LaunchedEffect(isOpen, conversationIdFilter, overrideItems) {
            if (isOpen) {
                isLoading = true
                reloadList()
            } else {
                isSearchActive = false
                searchQuery = ""
                editTarget = null
            }
        }

        LaunchedEffect(isOpen, conversationIdFilter, overrideItems) {
            if (!isOpen || overrideItems != null) return@LaunchedEffect
            ReminderRepository.reminderUpdates.collect {
                reloadList()
            }
        }

        val filtered = remember(reminders, searchQuery) {
            val q = searchQuery.trim()
            if (q.isEmpty()) {
                reminders
            } else {
                reminders.filter { item ->
                    item.scheduleSummary.contains(q, ignoreCase = true) ||
                        item.senderOrChatLabel.contains(q, ignoreCase = true) ||
                        item.previewText.contains(q, ignoreCase = true)
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = Color.White,
            modifier = Modifier.fillMaxSize()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                TopAppBar(
                    title = {
                        if (isSearchActive) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp)
                                    .background(Color(0xFFF1F5F9), RoundedCornerShape(20.dp))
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
                                                text = "Search reminders...",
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
                                    text = if (conversationIdFilter.isNullOrBlank()) {
                                        "Saved Reminders"
                                    } else {
                                        "Chat Reminders"
                                    },
                                    fontSize = 17.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                                Text(
                                    text = "${reminders.size} active reminder${if (reminders.size == 1) "" else "s"}",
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
                        if (!isSearchActive && reminders.isNotEmpty()) {
                            IconButton(onClick = { isSearchActive = true }) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Search reminders",
                                    tint = textPrimary
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
                )

                HorizontalDivider(thickness = 0.6.dp, color = borderLight)

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = primaryTeal, modifier = Modifier.size(32.dp))
                        }
                    }

                    filtered.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = LithoqMetrics.screenPaddingH),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.responsiveMaxWidth(LithoqMetrics.maxFormWidth)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .background(Color(0xFFE6F4F8), CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Alarm,
                                        contentDescription = null,
                                        tint = primaryTeal,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                                Text(
                                    text = if (searchQuery.isNotBlank()) "No matching reminders" else "No active reminders",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                                Text(
                                    text = "Long-press any chat message and tap Remind me to schedule an alert.",
                                    fontSize = 13.sp,
                                    color = textSecondary
                                )
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .navigationBarsPadding()
                        ) {
                            items(filtered, key = { it.reminderId }) { item ->
                                SavedReminderFlatRow(
                                    item = item,
                                    primaryTeal = primaryTeal,
                                    textPrimary = textPrimary,
                                    textSecondary = textSecondary,
                                    onOpenMessage = { onJumpToMessage(item) },
                                    onEdit = {
                                        if (overrideItems != null && onOverrideEdit != null) {
                                            onOverrideEdit(item)
                                        } else {
                                            scope.launch {
                                                val record = repo.getReminderForMessage(context, item.messageId)
                                                if (record == null) {
                                                    reloadList()
                                                    return@launch
                                                }
                                                editTarget = SetReminderSheetTarget(
                                                    messageId = item.messageId,
                                                    conversationId = item.conversationId,
                                                    senderLabel = item.senderOrChatLabel,
                                                    messageSnippet = item.previewText,
                                                    expiresAtMs = item.expiresAtMs,
                                                    isConfidential = item.isConfidential,
                                                    existingReminder = record
                                                )
                                            }
                                        }
                                    },
                                    onDelete = {
                                        if (overrideItems != null && onOverrideDelete != null) {
                                            onOverrideDelete(item)
                                            onRemindersMutated()
                                        } else {
                                            scope.launch {
                                                repo.deleteReminder(context, item.reminderId)
                                                reloadList()
                                                onRemindersMutated()
                                                Toast.makeText(context, "Reminder removed", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                )
                                HorizontalDivider(thickness = 0.6.dp, color = Color(0xFFF1F5F9))
                            }
                        }
                    }
                }
            }
        }

        SetReminderBottomSheet(
            target = editTarget,
            onDismiss = { editTarget = null },
            onSaveReminder = { target, spec: ReminderScheduleSpec ->
                scope.launch {
                    val outcome = repo.createOrUpdateReminder(
                        context = context,
                        messageId = target.messageId,
                        conversationId = target.conversationId,
                        spec = spec,
                        existingReminderId = target.existingReminder?.reminderId
                    )
                    when (outcome) {
                        is SaveReminderOutcome.Saved -> {
                            editTarget = null
                            reloadList()
                            onRemindersMutated()
                            val summary = ReminderRuleCalculator.formatScheduleSummary(outcome.record)
                            val toastText = if (outcome.autoEnabledNotifications) {
                                "Reminder updated · $summary (Notifications turned on)"
                            } else {
                                "Reminder updated · $summary"
                            }
                            Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                        }

                        is SaveReminderOutcome.Rejected -> {
                            Toast.makeText(context, outcome.reason, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onDeleteReminder = { target ->
                val remId = target.existingReminder?.reminderId ?: return@SetReminderBottomSheet
                scope.launch {
                    repo.deleteReminder(context, remId)
                    editTarget = null
                    reloadList()
                    onRemindersMutated()
                    Toast.makeText(context, "Reminder removed", Toast.LENGTH_SHORT).show()
                }
            },
            primaryTeal = primaryTeal,
            textPrimary = textPrimary,
            textSecondary = textSecondary
        )
        }
    }
}

@Composable
private fun SavedReminderFlatRow(
    item: SavedReminderUiItem,
    primaryTeal: Color,
    textPrimary: Color,
    textSecondary: Color,
    onOpenMessage: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenMessage)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.Alarm,
                    contentDescription = null,
                    tint = primaryTeal,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = item.scheduleSummary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = primaryTeal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.isConfidential) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Confidential",
                        tint = textSecondary,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
            Text(
                text = item.senderOrChatLabel,
                fontSize = 12.sp,
                color = textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Text(
            text = item.previewText,
            fontSize = 14.sp,
            color = textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 19.sp
        )

        if (item.expiresAtMs > 0L) {
            val expText = remember(item.expiresAtMs) {
                val zdt = Instant.ofEpochMilli(item.expiresAtMs).atZone(ZoneId.systemDefault())
                "Disappears ${zdt.format(DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.getDefault()))}"
            }
            Text(
                text = expText,
                fontSize = 11.5.sp,
                color = Color(0xFFD97706),
                fontWeight = FontWeight.Medium
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clickable(onClick = onOpenMessage)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    tint = primaryTeal,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Open message",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = primaryTeal
                )
            }

            Row(
                modifier = Modifier
                    .clickable(onClick = onEdit)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = null,
                    tint = textSecondary,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Edit",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textSecondary
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Row(
                modifier = Modifier
                    .clickable(onClick = onDelete)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = null,
                    tint = Color(0xFFDC2626),
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "Delete",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFDC2626)
                )
            }
        }
    }
}
