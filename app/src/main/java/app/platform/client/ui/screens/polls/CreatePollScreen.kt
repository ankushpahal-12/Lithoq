package app.platform.client.ui.screens.polls

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.polls.CreatePollDraft
import app.platform.client.core.database.polls.PollCloseRule
import app.platform.client.core.database.polls.PollEligibility
import app.platform.client.core.database.polls.PollLimits
import app.platform.client.core.database.polls.PollMode
import app.platform.client.core.database.polls.PollPolicyEngine
import app.platform.client.core.database.polls.PollShieldMode
import app.platform.client.core.database.polls.PollVisibilityRule
import app.platform.client.core.database.polls.PollWirePayload
import app.platform.client.ui.screens.chat.CreatePollStep
import app.platform.client.ui.screens.chat.CreatePollUiState
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

private val PollTeal = Color(0xFF1E758C)
private val PollTealDark = Color(0xFF145363)
private val PollTealSoft = Color(0xFFE6F4F8)
private val PollTealBorder = Color(0xFFBAE0EA)
private val PollInk = Color(0xFF0F172A)
private val PollInkSecondary = Color(0xFF64748B)
private val PollBorder = Color(0xFFE2E8F0)
private val PollHairline = Color(0xFFF1F5F9)
private val PollEmerald = Color(0xFF059669)
private val PollEmeraldSoft = Color(0xFFECFDF5)

@Composable
fun CreatePollScreen(
    createState: CreatePollUiState,
    isGroup: Boolean,
    groupMemberCount: Int,
    onHandleBack: () -> Unit,
    onSelectMode: (PollMode) -> Unit,
    onJumpStep: (CreatePollStep) -> Unit,
    onUpdateQuestion: (String) -> Unit,
    onUpdateChoiceCap: (Int) -> Unit,
    onAddOption: () -> Unit,
    onRemoveOption: (Int) -> Unit,
    onUpdateOptionText: (Int, String) -> Unit,
    onUpdateDraft: ((CreatePollDraft) -> CreatePollDraft) -> Unit,
    onCreatePollClick: () -> Unit,
    onSendPollClick: () -> Unit
) {
    AnimatedVisibility(
        visible = createState.isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        BackHandler(enabled = createState.isOpen) {
            if (!createState.isCreating) {
                onHandleBack()
            }
        }

        val stepTitle = when (createState.step) {
            CreatePollStep.MODE -> "Choose Poll Mode"
            CreatePollStep.COMPOSE -> "New Poll"
            CreatePollStep.CREATED -> "Poll Created"
            CreatePollStep.SETTINGS -> "Poll Settings"
        }
        val stepBadge = when (createState.step) {
            CreatePollStep.MODE -> "Step 1 / 2"
            CreatePollStep.COMPOSE -> "Step 2 / 2"
            CreatePollStep.CREATED -> "Ready"
            CreatePollStep.SETTINGS -> "Privacy"
        }
        val creatorSub = if (!isGroup) {
            "End-to-end encrypted chat poll"
        } else {
            val roleWord = when (createState.creatorRole.uppercase(Locale.US)) {
                "OWNER" -> "Group Owner"
                "ADMIN" -> "Group Admin"
                else -> "Group Member"
            }
            "Creating as $roleWord"
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color.White
        ) {
            Scaffold(
                containerColor = Color.White,
                topBar = {
                    Column(modifier = Modifier.background(Color.White).statusBarsPadding()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = onHandleBack,
                                enabled = !createState.isCreating
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = PollInk
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stepTitle,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = PollInk,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = creatorSub,
                                    fontSize = 11.5.sp,
                                    color = PollInkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = PollTealSoft,
                                border = BorderStroke(1.dp, PollTealBorder)
                            ) {
                                Text(
                                    text = stepBadge,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = PollTealDark,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.7.dp, color = PollBorder)
                    }
                },
                bottomBar = {
                    if (createState.step != CreatePollStep.MODE) {
                        CreatePollFooterBar(
                            step = createState.step,
                            isCreating = createState.isCreating,
                            onCreateClick = onCreatePollClick,
                            onSendClick = onSendPollClick,
                            onSaveSettingsClick = { onJumpStep(CreatePollStep.CREATED) }
                        )
                    }
                }
            ) { innerPadding ->
                val metrics = LithoqMetrics
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.TopCenter
                ) {
                    AnimatedContent(
                        targetState = createState.step,
                        transitionSpec = {
                            val forward = targetState.ordinal >= initialState.ordinal
                            LithoqMotion.sharedAxisX(isForward = forward)
                        },
                        modifier = Modifier
                            .responsiveMaxWidth(metrics.maxFormWidth)
                            .fillMaxSize(),
                        label = "CreatePollStepContent"
                    ) { activeStep ->
                        when (activeStep) {
                            CreatePollStep.MODE -> PollModeStepView(
                                selectedMode = createState.draft.mode,
                                onSelectMode = onSelectMode
                            )
                            CreatePollStep.COMPOSE -> PollComposeStepView(
                                draft = createState.draft,
                                validationError = createState.validationError,
                                isCreating = createState.isCreating,
                                onChangeModeClick = { onJumpStep(CreatePollStep.MODE) },
                                onUpdateChoiceCap = onUpdateChoiceCap,
                                onUpdateQuestion = onUpdateQuestion,
                                onUpdateOptionText = onUpdateOptionText,
                                onRemoveOption = onRemoveOption,
                                onAddOption = onAddOption
                            )
                            CreatePollStep.CREATED -> PollCreatedStepView(
                                staged = createState.stagedPayload,
                                draft = createState.draft,
                                creatorRole = createState.creatorRole,
                                isGroup = isGroup,
                                validationError = createState.validationError,
                                onOpenSettings = { onJumpStep(CreatePollStep.SETTINGS) }
                            )
                            CreatePollStep.SETTINGS -> PollSettingsStepView(
                                draft = createState.draft,
                                creatorRole = createState.creatorRole,
                                isGroup = isGroup,
                                groupMemberCount = groupMemberCount,
                                onUpdateDraft = onUpdateDraft
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreatePollFooterBar(
    step: CreatePollStep,
    isCreating: Boolean,
    onCreateClick: () -> Unit,
    onSendClick: () -> Unit,
    onSaveSettingsClick: () -> Unit
) {
    Surface(
        color = Color.White,
        shadowElevation = 4.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        ) {
            HorizontalDivider(thickness = 0.7.dp, color = PollBorder)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Button(
                    onClick = when (step) {
                        CreatePollStep.COMPOSE -> onCreateClick
                        CreatePollStep.CREATED -> onSendClick
                        CreatePollStep.SETTINGS -> onSaveSettingsClick
                        CreatePollStep.MODE -> ({})
                    },
                    enabled = !isCreating,
                    modifier = Modifier
                        .responsiveMaxWidth(LithoqMetrics.maxFormWidth)
                        .fillMaxWidth()
                        .heightIn(min = 50.dp),
                    shape = RoundedCornerShape(15.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PollTeal,
                        disabledContainerColor = PollTeal.copy(alpha = 0.85f)
                    )
                ) {
                    if (isCreating) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = if (step == CreatePollStep.COMPOSE) "Creating poll..." else "Sending...",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    } else {
                        Text(
                            text = when (step) {
                                CreatePollStep.COMPOSE -> "Create Poll"
                                CreatePollStep.CREATED -> "Send Poll to Chat"
                                CreatePollStep.SETTINGS -> "Save Settings"
                                CreatePollStep.MODE -> "Continue"
                            },
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PollModeStepView(
    selectedMode: PollMode,
    onSelectMode: (PollMode) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Pick how this chat should vote. Questions, options, and votes stay end-to-end encrypted.",
            fontSize = 13.sp,
            color = PollInkSecondary,
            lineHeight = 19.sp
        )
        Spacer(modifier = Modifier.height(2.dp))
        PollModeCard(
            icon = Icons.AutoMirrored.Filled.FormatListBulleted,
            iconBg = PollTeal,
            title = "Choice Poll",
            subtitle = "2 to 12 options with single pick, pick-up-to-K, or multi-select answers.",
            selected = selectedMode == PollMode.CHOICE,
            onClick = { onSelectMode(PollMode.CHOICE) }
        )
        PollModeCard(
            icon = Icons.Default.Bolt,
            iconBg = PollEmerald,
            title = "Pulse (1-Tap Stance)",
            subtitle = "Zero options to type. Sends an instant 3-way capsule: Approve · Neutral · Object.",
            selected = selectedMode == PollMode.PULSE,
            onClick = { onSelectMode(PollMode.PULSE) }
        )
        PollModeCard(
            icon = Icons.Default.FormatListNumbered,
            iconBg = Color(0xFF4F46E5),
            title = "Ranked (1-2-3 Priority)",
            subtitle = "2 to 12 options where voters rank their #1, #2, and #3 choices (3 / 2 / 1 pts).",
            selected = selectedMode == PollMode.RANKED,
            onClick = { onSelectMode(PollMode.RANKED) }
        )
    }
}

@Composable
private fun PollModeCard(
    icon: ImageVector,
    iconBg: Color,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) PollTealSoft else Color(0xFFF8FAFC),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) PollTeal else PollBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(iconBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = PollInk
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.5.sp,
                    color = PollInkSecondary,
                    lineHeight = 17.5.sp
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PollComposeStepView(
    draft: CreatePollDraft,
    validationError: String?,
    isCreating: Boolean,
    onChangeModeClick: () -> Unit,
    onUpdateChoiceCap: (Int) -> Unit,
    onUpdateQuestion: (String) -> Unit,
    onUpdateOptionText: (Int, String) -> Unit,
    onRemoveOption: (Int) -> Unit,
    onAddOption: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = PollTealSoft,
            border = BorderStroke(1.dp, PollTealBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = when (draft.mode) {
                        PollMode.CHOICE -> "Mode: Choice Poll"
                        PollMode.PULSE -> "Mode: Pulse (Approve / Neutral / Object)"
                        PollMode.RANKED -> "Mode: Ranked 1-2-3"
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = PollTealDark,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onChangeModeClick,
                    enabled = !isCreating,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                ) {
                    Text(
                        text = "Change mode",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = PollTeal
                    )
                }
            }
        }

        if (draft.mode == PollMode.CHOICE) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    text = "SELECTION LIMIT",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = PollInkSecondary,
                    letterSpacing = 0.5.sp
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        1 to "Single (1)",
                        2 to "Up to 2",
                        3 to "Up to 3",
                        0 to "All"
                    ).forEach { (cap, label) ->
                        PollChoiceChip(
                            label = label,
                            selected = draft.choiceCap == cap,
                            enabled = !isCreating,
                            onClick = { onUpdateChoiceCap(cap) }
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "QUESTION / PROPOSAL",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = PollInkSecondary,
                    letterSpacing = 0.5.sp
                )
                Text(
                    text = "${draft.question.length}/${PollLimits.MAX_QUESTION_LEN}",
                    fontSize = 11.sp,
                    color = PollInkSecondary
                )
            }
            OutlinedTextField(
                value = draft.question,
                onValueChange = onUpdateQuestion,
                enabled = !isCreating,
                placeholder = { Text("Ask a question...", color = Color(0xFF94A3B8), fontSize = 14.sp) },
                singleLine = false,
                maxLines = 3,
                shape = RoundedCornerShape(13.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PollTeal,
                    unfocusedBorderColor = PollBorder,
                    focusedContainerColor = Color.White,
                    unfocusedContainerColor = Color(0xFFF8FAFC)
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (draft.mode == PollMode.PULSE) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFFF8FAFC),
                border = BorderStroke(1.dp, PollBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "AUTO-GENERATED PULSE OPTIONS",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = PollInkSecondary,
                        letterSpacing = 0.45.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PulsePreviewPill("1. Approve", Color(0xFF065F46), PollEmeraldSoft, PollEmerald, Modifier.weight(1f))
                        PulsePreviewPill("2. Neutral", Color(0xFF92400E), Color(0xFFFFFBEB), Color(0xFFD97706), Modifier.weight(1f))
                        PulsePreviewPill("3. Object", Color(0xFF9F1239), Color(0xFFFFF1F2), Color(0xFFE11D48), Modifier.weight(1f))
                    }
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "OPTIONS (DEFAULT 2)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = PollInkSecondary,
                        letterSpacing = 0.5.sp
                    )
                    Text(
                        text = "${draft.options.size} / ${PollLimits.MAX_OPTIONS}",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = PollTeal
                    )
                }

                draft.options.forEachIndexed { idx, optText ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(PollTealSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${idx + 1}",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = PollTealDark
                            )
                        }
                        OutlinedTextField(
                            value = optText,
                            onValueChange = { onUpdateOptionText(idx, it) },
                            enabled = !isCreating,
                            placeholder = { Text("Option ${idx + 1}", color = Color(0xFF94A3B8), fontSize = 13.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = PollTeal,
                                unfocusedBorderColor = PollBorder,
                                focusedContainerColor = Color.White,
                                unfocusedContainerColor = Color(0xFFF8FAFC)
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        if (draft.options.size > PollLimits.MIN_OPTIONS) {
                            IconButton(
                                onClick = { onRemoveOption(idx) },
                                enabled = !isCreating,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(PollHairline)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Remove option",
                                    tint = PollInkSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                val canAddMore = draft.options.size < PollLimits.MAX_OPTIONS
                Surface(
                    onClick = { if (canAddMore && !isCreating) onAddOption() },
                    shape = RoundedCornerShape(12.dp),
                    color = if (canAddMore) PollTealSoft else PollHairline,
                    border = BorderStroke(1.dp, if (canAddMore) PollTealBorder else PollBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (canAddMore) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = PollTealDark,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = if (canAddMore) {
                                "Add option (${draft.options.size}/${PollLimits.MAX_OPTIONS})"
                            } else {
                                "Maximum 12 options reached"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (canAddMore) PollTealDark else PollInkSecondary
                        )
                    }
                }
            }
        }

        if (!validationError.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(11.dp),
                color = Color(0xFFFEF2F2),
                border = BorderStroke(1.dp, Color(0xFFFECACA)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = validationError,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFDC2626),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun PulsePreviewPill(
    label: String,
    textColor: Color,
    bgColor: Color,
    borderColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(11.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor.copy(alpha = 0.45f)),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PollCreatedStepView(
    staged: PollWirePayload?,
    draft: CreatePollDraft,
    creatorRole: String,
    isGroup: Boolean,
    validationError: String?,
    onOpenSettings: () -> Unit
) {
    val sanitizedVis = PollPolicyEngine.sanitizeVisibilityForRole(
        requested = draft.visibilityRule,
        verifiedCreatorRole = creatorRole,
        isGroup = isGroup
    )
    val visShort = when (sanitizedVis) {
        PollVisibilityRule.ALL -> if (isGroup) "Names: Everyone" else "Names: Visible"
        PollVisibilityRule.OWNER_ONLY -> "Names: Owner only"
        PollVisibilityRule.OWNER_AND_CREATOR -> "Names: Owner & Me"
        PollVisibilityRule.OWNER_AND_ADMINS -> "Names: Owner & Admins"
    }
    val shieldShort = when (draft.shieldMode) {
        PollShieldMode.NONE -> "Live counts"
        PollShieldMode.UNTIL_VOTE -> "Shielded until vote"
        PollShieldMode.UNTIL_CLOSE -> "Hidden until close"
    }
    val closeShort = when (draft.closeRule) {
        PollCloseRule.MANUAL -> "Manual close"
        PollCloseRule.TIMER_1H -> "1h timer"
        PollCloseRule.TIMER_24H -> "24h timer"
        PollCloseRule.QUORUM_CUSTOM -> "Quorum (${draft.customQuorumTarget})"
        PollCloseRule.CUSTOM_DT -> {
            val formatted = PollPolicyEngine.formatCloseDateTime(draft.customCloseAtMs)
            if (formatted.isNotBlank()) "Closes $formatted" else "Custom date"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = PollEmeraldSoft,
            border = BorderStroke(1.dp, Color(0xFFA7F3D0)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(PollEmerald),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Poll Created Successfully",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF065F46)
                    )
                    Text(
                        text = "Encrypted draft sealed and ready for delivery",
                        fontSize = 12.sp,
                        color = Color(0xFF047857)
                    )
                }
            }
        }

        val modeTitle = when (draft.mode) {
            PollMode.PULSE -> "Pulse (1-Tap)"
            PollMode.RANKED -> "Ranked 1-2-3"
            PollMode.CHOICE -> when (draft.choiceCap) {
                1 -> "Choice · Single"
                0 -> "Choice · All"
                else -> "Choice · Up to ${draft.choiceCap}"
            }
        }
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFFF8FAFC),
            border = BorderStroke(1.dp, PollBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = modeTitle.uppercase(Locale.US),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = PollTeal,
                    letterSpacing = 0.45.sp
                )
                Text(
                    text = staged?.question ?: draft.question.trim(),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = PollInk,
                    lineHeight = 20.sp
                )
                val optionLabels = staged?.options?.map { it.label }
                    ?: draft.options.map { it.trim() }.filter { it.isNotEmpty() }
                optionLabels.forEachIndexed { idx, label ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, PollBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${idx + 1}. $label",
                            fontSize = 13.sp,
                            color = PollInk,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        Surface(
            onClick = onOpenSettings,
            shape = RoundedCornerShape(14.dp),
            color = Color.White,
            border = BorderStroke(1.5.dp, PollTeal),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = PollTeal,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Poll Settings",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = PollTeal
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp)
                ) {
                    Text(
                        text = "$visShort · $shieldShort · $closeShort",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = PollInkSecondary,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = PollTeal,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        if (!validationError.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(11.dp),
                color = Color(0xFFFEF2F2),
                border = BorderStroke(1.dp, Color(0xFFFECACA)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = validationError,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFDC2626),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PollSettingsStepView(
    draft: CreatePollDraft,
    creatorRole: String,
    isGroup: Boolean,
    groupMemberCount: Int,
    onUpdateDraft: ((CreatePollDraft) -> CreatePollDraft) -> Unit
) {
    val context = LocalContext.current
    val allowedVisibilities = PollPolicyEngine.allowedVisibilityRules(creatorRole, isGroup)
    val effectiveVis = if (draft.visibilityRule in allowedVisibilities) {
        draft.visibilityRule
    } else {
        allowedVisibilities.first()
    }
    val roleUpper = creatorRole.trim().uppercase(Locale.US)
    val maxQuorum = if (!isGroup) 2 else if (groupMemberCount >= 2) groupMemberCount else 50

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Text(
            text = "WHO CAN SEE VOTER NAMES?",
            fontSize = 11.sp,
            fontWeight = FontWeight.ExtraBold,
            color = PollInkSecondary,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(bottom = 4.dp)
        )

        allowedVisibilities.forEachIndexed { idx, rule ->
            val (title, subtitle) = visibilityCopyForRule(rule, roleUpper, isGroup)
            PollVisibilityRadioRow(
                title = title,
                subtitle = subtitle,
                selected = effectiveVis == rule,
                onClick = { onUpdateDraft { it.copy(visibilityRule = rule) } }
            )
            if (idx < allowedVisibilities.lastIndex) {
                HorizontalDivider(thickness = 0.6.dp, color = PollHairline)
            }
        }

        Text(
            text = when {
                !isGroup -> "Both participants can still discuss results directly in this encrypted chat."
                roleUpper == "OWNER" -> "As Group Owner, you hold unrestricted visibility and can limit Admins or Users to counts only."
                roleUpper == "ADMIN" -> "Rule Lock: Because you are an Admin, the Group Owner can always view voter names without restrictions."
                else -> "Rule Lock: When a User creates a poll, both Group Owner & Admins can always see voter names."
            },
            fontSize = 11.5.sp,
            color = PollTealDark,
            lineHeight = 16.sp,
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp)
        )
        HorizontalDivider(thickness = 0.7.dp, color = PollHairline)

        // Shielded counts
        PollChipSettingSection(
            title = "Shielded Counts (Anti-Herd Bias)",
            subtitle = "Blur vote counts & bars until voted or closed"
        ) {
            listOf(
                PollShieldMode.NONE to "Show live",
                PollShieldMode.UNTIL_VOTE to "Until user votes",
                PollShieldMode.UNTIL_CLOSE to "Until closed"
            ).forEach { (mode, label) ->
                PollChoiceChip(
                    label = label,
                    selected = draft.shieldMode == mode,
                    onClick = { onUpdateDraft { it.copy(shieldMode = mode) } }
                )
            }
        }
        HorizontalDivider(thickness = 0.7.dp, color = PollHairline)

        // Auto-Close rule
        PollChipSettingSection(
            title = "Auto-Close Rule",
            subtitle = "Lock poll automatically by timer, custom day & time, or quorum"
        ) {
            listOf(
                PollCloseRule.MANUAL to "Manual",
                PollCloseRule.TIMER_1H to "1h Timer",
                PollCloseRule.TIMER_24H to "24h Timer",
                PollCloseRule.QUORUM_CUSTOM to "Quorum",
                PollCloseRule.CUSTOM_DT to "Pick Day & Time"
            ).forEach { (rule, label) ->
                PollChoiceChip(
                    label = label,
                    selected = draft.closeRule == rule,
                    onClick = {
                        onUpdateDraft { cur ->
                            val fallbackDt = if (rule == PollCloseRule.CUSTOM_DT && cur.customCloseAtMs <= System.currentTimeMillis() + 60_000L) {
                                System.currentTimeMillis() + 86_400_000L
                            } else {
                                cur.customCloseAtMs
                            }
                            cur.copy(
                                closeRule = rule,
                                customCloseAtMs = fallbackDt,
                                customQuorumTarget = cur.customQuorumTarget.coerceIn(2, maxQuorum)
                            )
                        }
                    }
                )
            }
        }

        AnimatedVisibility(
            visible = draft.closeRule == PollCloseRule.QUORUM_CUSTOM,
            enter = fadeIn(tween(150)) + expandVertically(),
            exit = fadeOut(tween(120)) + shrinkVertically()
        ) {
            val target = draft.customQuorumTarget.coerceIn(2, maxQuorum)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Custom Quorum Target",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = PollInk
                    )
                    Text(
                        text = if (isGroup && groupMemberCount >= 2) {
                            "Locks once $target of $groupMemberCount members vote"
                        } else {
                            "Locks once $target participants vote"
                        },
                        fontSize = 11.5.sp,
                        color = PollInkSecondary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuorumStepButton(
                        icon = Icons.Default.Remove,
                        desc = "Decrease quorum",
                        enabled = target > 2,
                        onClick = {
                            onUpdateDraft { it.copy(customQuorumTarget = (target - 1).coerceIn(2, maxQuorum)) }
                        }
                    )
                    Text(
                        text = "$target",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = PollInk
                    )
                    QuorumStepButton(
                        icon = Icons.Default.Add,
                        desc = "Increase quorum",
                        enabled = target < maxQuorum,
                        onClick = {
                            onUpdateDraft { it.copy(customQuorumTarget = (target + 1).coerceIn(2, maxQuorum)) }
                        }
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = draft.closeRule == PollCloseRule.CUSTOM_DT,
            enter = fadeIn(tween(150)) + expandVertically(),
            exit = fadeOut(tween(120)) + shrinkVertically()
        ) {
            val effectiveCloseMs = draft.customCloseAtMs
                .takeIf { it > System.currentTimeMillis() + 60_000L }
                ?: (System.currentTimeMillis() + 86_400_000L)
            val zone = ZoneId.systemDefault()
            val zdt = Instant.ofEpochMilli(effectiveCloseMs).atZone(zone)
            val dateText = String.format(Locale.US, "%04d-%02d-%02d", zdt.year, zdt.monthValue, zdt.dayOfMonth)
            val timeText = String.format(Locale.US, "%02d:%02d", zdt.hour, zdt.minute)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val dlg = DatePickerDialog(
                                context,
                                { _, year, month0, day ->
                                    val nowMs = System.currentTimeMillis()
                                    val candidate = ZonedDateTime.of(year, month0 + 1, day, zdt.hour, zdt.minute, 0, 0, zone)
                                    val millis = candidate.toInstant().toEpochMilli()
                                    if (millis <= nowMs + 60_000L) {
                                        onUpdateDraft { it.copy(customCloseAtMs = nowMs + 3_600_000L) }
                                    } else {
                                        onUpdateDraft { it.copy(customCloseAtMs = millis) }
                                    }
                                },
                                zdt.year,
                                zdt.monthValue - 1,
                                zdt.dayOfMonth
                            )
                            dlg.datePicker.minDate = System.currentTimeMillis() - 60_000L
                            dlg.show()
                            app.platform.client.core.security.privacy.DisplayPrivacyShield.secureDialog(dlg)
                        },
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, PollBorder),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CalendarToday,
                            contentDescription = null,
                            tint = PollTeal,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = dateText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = PollInk)
                    }

                    OutlinedButton(
                        onClick = {
                            TimePickerDialog(
                                context,
                                { _, hourOfDay, minute ->
                                    val candidate = zdt.withHour(hourOfDay).withMinute(minute).withSecond(0)
                                    val millis = candidate.toInstant().toEpochMilli()
                                    if (millis <= System.currentTimeMillis() + 60_000L) {
                                        Toast.makeText(context, "Pick a time at least 1 minute in the future", Toast.LENGTH_SHORT).show()
                                        onUpdateDraft { it.copy(customCloseAtMs = System.currentTimeMillis() + 3_600_000L) }
                                    } else {
                                        onUpdateDraft { it.copy(customCloseAtMs = millis) }
                                    }
                                },
                                zdt.hour,
                                zdt.minute,
                                false
                            ).also {
                                it.show()
                                app.platform.client.core.security.privacy.DisplayPrivacyShield.secureDialog(it)
                            }
                        },
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, PollBorder),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = null,
                            tint = PollTeal,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = timeText, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = PollInk)
                    }
                }
                Text(
                    text = "Auto-closes: ${PollPolicyEngine.formatCloseDateTime(effectiveCloseMs, zone)}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = PollTeal
                )
            }
        }
        HorizontalDivider(thickness = 0.7.dp, color = PollHairline)

        if (isGroup) {
            PollChipSettingSection(
                title = "Who Can Vote",
                subtitle = "Control voter eligibility inside the group"
            ) {
                listOf(
                    PollEligibility.ALL to "Everyone",
                    PollEligibility.ADMINS_ONLY to "Admins & Owner",
                    PollEligibility.SNAPSHOT_ONLY to "Existing Members"
                ).forEach { (elig, label) ->
                    PollChoiceChip(
                        label = label,
                        selected = draft.eligibility == elig,
                        onClick = { onUpdateDraft { it.copy(eligibility = elig) } }
                    )
                }
            }
            HorizontalDivider(thickness = 0.7.dp, color = PollHairline)
        }

        PollCardlessSwitchRow(
            title = "Allow changing vote",
            subtitle = "Turn off for permanent one-shot final votes",
            checked = draft.allowChange,
            onCheckedChange = { v -> onUpdateDraft { it.copy(allowChange = v) } }
        )
        HorizontalDivider(thickness = 0.7.dp, color = PollHairline)

        if (draft.mode != PollMode.PULSE) {
            PollCardlessSwitchRow(
                title = "Allow members to suggest options",
                subtitle = "Max 1 suggestion per voter (up to 12 options)",
                checked = draft.allowSuggestOptions,
                onCheckedChange = { v -> onUpdateDraft { it.copy(allowSuggestOptions = v) } }
            )
            HorizontalDivider(thickness = 0.7.dp, color = PollHairline)
        }

        PollCardlessSwitchRow(
            title = "Auto-pin poll until closed",
            subtitle = "Pins poll at chat top & highlights winner on close",
            checked = draft.autoPin,
            onCheckedChange = { v -> onUpdateDraft { it.copy(autoPin = v) } }
        )
        HorizontalDivider(thickness = 0.7.dp, color = PollHairline)

        PollCardlessSwitchRow(
            title = "Verified safety numbers only",
            subtitle = "Ignore votes if voter identity key changed unverified",
            checked = draft.verifiedOnly,
            onCheckedChange = { v -> onUpdateDraft { it.copy(verifiedOnly = v) } }
        )
        HorizontalDivider(thickness = 0.7.dp, color = PollHairline)

        PollCardlessSwitchRow(
            title = "Redact poll in previews & notifications",
            subtitle = "Shows \"Confidential poll\" outside chat even in normal groups",
            checked = draft.redactPreview,
            onCheckedChange = { v -> onUpdateDraft { it.copy(redactPreview = v) } }
        )
        HorizontalDivider(thickness = 0.7.dp, color = PollHairline)

        if (draft.mode != PollMode.PULSE) {
            PollCardlessSwitchRow(
                title = "Shuffle options per voter",
                subtitle = "Prevents first-option click bias",
                checked = draft.shuffleOptions,
                onCheckedChange = { v -> onUpdateDraft { it.copy(shuffleOptions = v) } }
            )
            HorizontalDivider(thickness = 0.7.dp, color = PollHairline)
        }

        PollCardlessSwitchRow(
            title = "Allow short vote note (≤ 40 chars)",
            subtitle = if (effectiveVis == PollVisibilityRule.ALL) {
                "Voters can attach brief context to a pick"
            } else {
                "Notes stay visible only to those who can see voter names"
            },
            checked = draft.allowNote,
            onCheckedChange = { v -> onUpdateDraft { it.copy(allowNote = v) } }
        )

        Spacer(modifier = Modifier.height(16.dp))
    }
}

private fun visibilityCopyForRule(
    rule: PollVisibilityRule,
    creatorRoleUpper: String,
    isGroup: Boolean
): Pair<String, String> {
    if (!isGroup) {
        return when (rule) {
            PollVisibilityRule.ALL -> "Visible to both participants" to "Both you and peer can see picks"
            else -> "Counts until creator reveals" to "Minimal voter badge outside creator view"
        }
    }
    return when (rule) {
        PollVisibilityRule.OWNER_ONLY ->
            "Owner only (Hide from Admins & Users)" to "Admins and regular users see vote counts only"
        PollVisibilityRule.OWNER_AND_CREATOR ->
            "Owner & Me only" to "Fellow Admins & Users see counts only; Group Owner always sees names"
        PollVisibilityRule.OWNER_AND_ADMINS -> when (creatorRoleUpper) {
            "OWNER" -> "Owner & Admins only" to "Regular group users see vote counts only"
            "ADMIN" -> "Owner & Admins (Hide from Users)" to "Group Owner & Admins see names; Users see counts only"
            else -> "Hide from other Users (Counts only)" to "Owner & Admins can still see voter names"
        }
        PollVisibilityRule.ALL ->
            "Everyone in group" to "All members can view who voted"
    }
}

@Composable
private fun PollVisibilityRadioRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(19.dp)
                .clip(CircleShape)
                .border(2.dp, if (selected) PollTeal else Color(0xFF94A3B8), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(PollTeal)
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                color = if (selected) PollTealDark else PollInk
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = PollInkSecondary,
                lineHeight = 16.sp
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PollChipSettingSection(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = PollInk
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = PollInkSecondary
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun PollChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Surface(
        onClick = { if (enabled) onClick() },
        shape = CircleShape,
        color = if (selected) PollTeal else Color.White,
        border = BorderStroke(1.dp, if (selected) PollTeal else PollBorder)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = if (selected) Color.White else PollInkSecondary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun PollCardlessSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = PollInk
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = PollInkSecondary,
                lineHeight = 16.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = PollTeal
            )
        )
    }
}

@Composable
private fun QuorumStepButton(
    icon: ImageVector,
    desc: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = { if (enabled) onClick() },
        shape = CircleShape,
        color = if (enabled) Color.White else PollHairline,
        border = BorderStroke(1.dp, if (enabled) PollBorder else PollHairline),
        modifier = Modifier.size(30.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = desc,
                tint = if (enabled) PollTealDark else Color(0xFF94A3B8),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
