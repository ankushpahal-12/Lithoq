package app.platform.client.ui.screens.polls

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.polls.PollLimits
import app.platform.client.core.database.polls.PollMode
import app.platform.client.core.database.polls.PollShieldMode
import app.platform.client.core.database.polls.PollUiSummary
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth

private val ModalTeal = Color(0xFF1E758C)
private val ModalTealDark = Color(0xFF145363)
private val ModalTealSoft = Color(0xFFE6F4F8)
private val ModalTealBorder = Color(0xFFBAE0EA)
private val ModalInk = Color(0xFF0F172A)
private val ModalInkSec = Color(0xFF64748B)
private val ModalBorder = Color(0xFFE2E8F0)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewVotesBottomSheet(
    summary: PollUiSummary?,
    isMessagePinned: Boolean,
    onDismiss: () -> Unit,
    onClosePollNow: (pollId: String) -> Unit,
    onPinWinner: (PollUiSummary) -> Unit,
    onSetReminder: (PollUiSummary) -> Unit
) {
    if (summary == null) return
    val poll = summary.poll
    val metrics = LithoqMetrics
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFCBD5E1))
            )
        }
    ) {
        app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column {
                    Text(
                        text = "Poll Votes & Details",
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = ModalInk
                    )
                    val voteNoun = if (summary.totalVoters == 1) "vote" else "votes"
                    val sub = if (summary.canViewerSeeNames) {
                        "${summary.totalVoters} $voteNoun"
                    } else {
                        "${summary.totalVoters} $voteNoun · Names hidden"
                    }
                    Text(text = sub, fontSize = 12.sp, color = ModalInkSec)
                }

                HorizontalDivider(thickness = 0.7.dp, color = ModalBorder)

                if (!summary.canViewerSeeCounts) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFFFEF3C7),
                        border = BorderStroke(1.dp, Color(0xFFFDE68A)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val until = if (poll.shieldMode == PollShieldMode.UNTIL_CLOSE) {
                            "this poll closes"
                        } else {
                            "you vote"
                        }
                        Text(
                            text = "Vote counts and voter choices stay hidden until $until.",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF92400E),
                            lineHeight = 17.5.sp,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    // Numbered legend matching pollNumbers (#1, #2, ...)
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        summary.options
                            .sortedBy { it.pollNumber }
                            .forEach { opt ->
                                val statText = if (poll.mode == PollMode.RANKED) {
                                    "${opt.score} pts (${opt.percent}%)"
                                } else {
                                    "${opt.voteCount} (${opt.percent}%)"
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "#${opt.pollNumber}  ${opt.label}",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = ModalInk,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = statText,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = ModalInkSec
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFF1F5F9))
                                    ) {
                                        val pctFrac = (opt.percent / 100f).coerceIn(0f, 1f)
                                        if (pctFrac > 0f) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(pctFrac)
                                                    .fillMaxHeight()
                                                    .clip(CircleShape)
                                                    .background(if (opt.isWinner) Color(0xFF059669) else ModalTeal)
                                            )
                                        }
                                    }
                                }
                            }
                    }

                    HorizontalDivider(thickness = 0.7.dp, color = ModalBorder)

                    if (summary.canViewerSeeNames) {
                        if (summary.unverifiedHeldCount > 0) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFFFFFBEB),
                                border = BorderStroke(1.dp, Color(0xFFFDE68A)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "${summary.unverifiedHeldCount} vote(s) excluded until safety number change is verified.",
                                    fontSize = 11.5.sp,
                                    color = Color(0xFFB45309),
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        if (summary.voterDetails.isEmpty()) {
                            Text(
                                text = "No votes recorded yet",
                                fontSize = 13.sp,
                                color = Color(0xFF94A3B8),
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        } else {
                            Column {
                                summary.voterDetails.forEachIndexed { idx, voter ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = voter.displayName,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = ModalInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (voter.note.isNotBlank()) {
                                                Text(
                                                    text = "\"${voter.note}\"",
                                                    fontSize = 11.5.sp,
                                                    color = ModalInkSec,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Surface(
                                            shape = CircleShape,
                                            color = ModalTealSoft,
                                            border = BorderStroke(1.dp, ModalTealBorder)
                                        ) {
                                            Text(
                                                text = voter.chosenNumbersLabel,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = ModalTealDark,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                    if (idx < summary.voterDetails.lastIndex) {
                                        HorizontalDivider(thickness = 0.6.dp, color = Color(0xFFF1F5F9))
                                    }
                                }
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ModalTealSoft,
                            border = BorderStroke(1.dp, ModalTealBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val ownSuffix = if (summary.viewerChosenNumbersLabel.isNotBlank()) {
                                " (Your pick: ${summary.viewerChosenNumbersLabel})"
                            } else {
                                ""
                            }
                            Text(
                                text = "Names are hidden for your role. Only counts and percentages are shown$ownSuffix.",
                                fontSize = 12.sp,
                                color = ModalTealDark,
                                lineHeight = 17.sp,
                                modifier = Modifier.padding(11.dp)
                            )
                        }
                    }
                }

                if (!poll.isClosed && summary.canViewerClose) {
                    Button(
                        onClick = { onClosePollNow(poll.pollId) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = ModalTeal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            text = "Close Poll & Finalize",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                } else if (poll.isClosed) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onPinWinner(summary) },
                            enabled = !isMessagePinned,
                            shape = RoundedCornerShape(13.dp),
                            border = BorderStroke(1.dp, ModalTealBorder),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 46.dp)
                        ) {
                            Text(
                                text = if (isMessagePinned) "Pinned ✓" else "Pin Winner",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isMessagePinned) ModalInkSec else ModalTealDark
                            )
                        }
                        OutlinedButton(
                            onClick = { onSetReminder(summary) },
                            shape = RoundedCornerShape(13.dp),
                            border = BorderStroke(1.dp, ModalTealBorder),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 46.dp)
                        ) {
                            Text(
                                text = "Set Reminder",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = ModalTealDark
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoteNoteBottomSheet(
    pollId: String?,
    initialNote: String,
    onDismiss: () -> Unit,
    onSaveNote: (pollId: String, note: String) -> Unit
) {
    if (pollId == null) return
    var text by remember(pollId) { mutableStateOf(initialNote.take(PollLimits.MAX_NOTE_LEN)) }
    val metrics = LithoqMetrics
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Add Vote Note (\"Why?\")",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = ModalInk
                        )
                        Text(
                            text = "Optional 40-char note encrypted with your vote",
                            fontSize = 12.sp,
                            color = ModalInkSec
                        )
                    }
                    if (initialNote.isNotBlank()) {
                        TextButton(onClick = { onSaveNote(pollId, "") }) {
                            Text("Remove", color = Color(0xFFDC2626), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(PollLimits.MAX_NOTE_LEN) },
                    placeholder = { Text("e.g. Free after 7:30 PM only", color = Color(0xFF94A3B8)) },
                    supportingText = { Text("${text.length}/${PollLimits.MAX_NOTE_LEN}", color = ModalInkSec) },
                    singleLine = true,
                    shape = RoundedCornerShape(13.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ModalTeal,
                        unfocusedBorderColor = ModalBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = { onSaveNote(pollId, text) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ModalTeal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("Save Encrypted Note", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuggestOptionBottomSheet(
    pollId: String?,
    currentOptionCount: Int,
    onDismiss: () -> Unit,
    onSubmitOption: (pollId: String, label: String) -> Unit
) {
    if (pollId == null) return
    var text by remember(pollId) { mutableStateOf("") }
    val remainingSlots = (PollLimits.MAX_OPTIONS - currentOptionCount).coerceAtLeast(0)
    val metrics = LithoqMetrics
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                    .padding(horizontal = metrics.modalPaddingH)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column {
                    Text(
                        text = "Suggest Poll Option",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = ModalInk
                    )
                    val slotWord = if (remainingSlots == 1) "slot" else "slots"
                    Text(
                        text = "1 suggestion per member · $remainingSlots $slotWord left (max ${PollLimits.MAX_OPTIONS})",
                        fontSize = 12.sp,
                        color = ModalInkSec
                    )
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(PollLimits.MAX_OPTION_LEN) },
                    placeholder = { Text("Enter your suggested option...", color = Color(0xFF94A3B8)) },
                    supportingText = { Text("${text.length}/${PollLimits.MAX_OPTION_LEN}", color = ModalInkSec) },
                    singleLine = true,
                    shape = RoundedCornerShape(13.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ModalTeal,
                        unfocusedBorderColor = ModalBorder
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = { onSubmitOption(pollId, text) },
                    enabled = text.trim().isNotEmpty() && remainingSlots > 0,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ModalTeal),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text("Add Option to Poll", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
        }
    }
}
