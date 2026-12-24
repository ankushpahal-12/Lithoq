package app.platform.client.ui.screens.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.style.TextAlign
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ScheduleSend
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.core.database.dao.GroupPolicyRecord
import app.platform.client.core.database.polls.CreatePollDraft
import app.platform.client.core.database.polls.PollLimits
import app.platform.client.core.database.polls.PollMode
import app.platform.client.core.database.polls.PollUiSummary
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.database.remainders.ReminderRuleCalculator
import app.platform.client.core.database.remainders.ReminderScheduleSpec
import app.platform.client.core.database.remainders.ReminderSuggestion
import app.platform.client.core.database.scheduled.ScheduledRuleSpec
import app.platform.client.repository.SavedScheduledUiItem
import app.platform.client.core.network.api.FileTransferFailureReason
import app.platform.client.core.network.api.SovereignChunkCrypto
import app.platform.client.core.notifications.BlockedGroupMessageMode
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.security.privacy.AccessibilityAuditReport
import app.platform.client.core.security.privacy.AccessibilitySpywareGuard
import app.platform.client.core.security.privacy.ConfidentialChatPolicy
import app.platform.client.core.security.privacy.DisplayPrivacyShield
import app.platform.client.core.session.SessionManager
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.core.text.LithoqStyleFlag
import app.platform.client.core.text.LithoqTextSpan
import app.platform.client.core.text.MentionSuggestion
import app.platform.client.ui.screens.chat.components.*
import app.platform.client.ui.screens.chat.components.group.ContactListScreen
import app.platform.client.ui.screens.chat.components.group.GroupInfoModal
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.chat.components.group.GroupRole
import app.platform.client.ui.screens.chat.remainders.SavedRemindersScreen
import app.platform.client.ui.screens.chat.remainders.SetReminderBottomSheet
import app.platform.client.ui.screens.chat.remainders.SetReminderSheetTarget
import app.platform.client.ui.screens.chat.scheduled.SavedScheduledMessagesScreen
import app.platform.client.ui.screens.chat.scheduled.ScheduleMessageBottomSheet
import app.platform.client.ui.screens.chat.scheduled.ScheduleMessageSheetTarget
import app.platform.client.ui.screens.chat.settings.MessageFunctions
import app.platform.client.ui.screens.polls.CreatePollScreen
import app.platform.client.ui.screens.polls.PinnedPollBanner
import app.platform.client.ui.screens.polls.PollMessageBubble
import app.platform.client.ui.screens.polls.SuggestOptionBottomSheet
import app.platform.client.ui.screens.polls.ViewVotesBottomSheet
import app.platform.client.ui.screens.polls.VoteNoteBottomSheet
import app.platform.client.ui.screens.profile.PeerProfileNavTarget
import app.platform.client.ui.screens.profile.UserProfileOverlay
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.LithoqTheme
import kotlinx.coroutines.launch
import java.io.File

private inline fun launchPickerSafely(
    context: android.content.Context,
    pickerLabel: String,
    launchBlock: () -> Unit
) {
    try {
        launchBlock()
    } catch (_: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(
            context,
            "No compatible app found to open $pickerLabel.",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    } catch (e: Throwable) {
        android.widget.Toast.makeText(
            context,
            "Unable to open $pickerLabel: ${e.message ?: e::class.java.simpleName}",
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatConversationScreen(
    chat: ChatItem,
    onBackClick: () -> Unit,
    onPeerBlockStateChanged: (peerId: String, isBlocked: Boolean) -> Unit = { _, _ -> },
    onConfidentialChanged: (peerId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onOpenPeerChatFromProfile: ((peerId: String, displayName: String, username: String) -> Unit)? = null,
    onGroupLeft: ((String) -> Unit)? = null,
    initialFocusedMessageId: String? = null,
    onConsumeInitialFocusedMessage: () -> Unit = {},
    viewModel: ChatViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current

    // Multi-Select Document, Gallery (Photos/Video) & Audio Pickers for Streaming EXIF-Stripped Batch Handoff
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.enqueuePickedMediaUris(context, uris, "application/octet-stream")
        }
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = BatchMediaQueuePlanner.MAX_BATCH_FILES)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.enqueuePickedMediaUris(context, uris, "image/jpeg")
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        bitmap?.let {
            if (uiState.isSafetyNumberModalOpen) {
                viewModel.verifySafetyNumber(context, true)
            } else {
                viewModel.sendCameraPhoto(context, it)
            }
        }
    }

    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.enqueuePickedMediaUris(context, uris, "audio/mp4")
        }
    }

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceRecording(context, locked = true)
        } else {
            viewModel.showMicPermissionError()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, chat.id) {
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            PushNotificationCoordinator.setActiveConversation(context, chat.id)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> PushNotificationCoordinator.setActiveConversation(context, chat.id)
                Lifecycle.Event.ON_PAUSE -> PushNotificationCoordinator.setActiveConversation(context, null)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            PushNotificationCoordinator.setActiveConversation(context, null)
            viewModel.stopAudioPlayback()
            viewModel.cancelVoiceRecording()
        }
    }

    // Initialize conversation with selected chat
    LaunchedEffect(chat.id) {
        viewModel.initConversation(chat, context, initialFocusedMessageId)
        if (!initialFocusedMessageId.isNullOrBlank()) {
            onConsumeInitialFocusedMessage()
        }
    }

    LaunchedEffect(initialFocusedMessageId) {
        val targetId = initialFocusedMessageId
        if (!targetId.isNullOrBlank()) {
            viewModel.jumpToMessageById(targetId)
            onConsumeInitialFocusedMessage()
        }
    }

    LaunchedEffect(uiState.peerId, uiState.isConfidential) {
        val convId = uiState.peerId
        if (convId.isNotBlank()) {
            onConfidentialChanged(convId, uiState.isConfidential)
        }
    }

    // Handle physical / system back press
    BackHandler {
        viewModel.stopAudioPlayback()
        viewModel.cancelVoiceRecording()
        onBackClick()
    }

    ChatConversationContent(
        uiState = uiState,
        onBackClick = onBackClick,
        onInputTextChanged = { text, cursor -> viewModel.onInputTextChanged(text, cursor) },
        onComposerSelectionChanged = { start, end -> viewModel.onComposerSelectionChanged(start, end) },
        onSelectMentionSuggestion = { suggestion -> viewModel.insertMentionSuggestion(suggestion) },
        onDismissMentionSuggestions = { viewModel.dismissMentionSuggestions() },
        onConsumeNextUnreadMention = { viewModel.consumeNextUnreadMention() },
        onMentionClickedInBubble = { accountId, username ->
            viewModel.onMentionClickedInBubble(accountId, username)
        },
        onDismissTappedMentionMember = { viewModel.dismissTappedMentionMember() },
        onToggleInputFormat = { start, end, flag -> viewModel.toggleInputFormatStyle(start, end, flag) },
        onSendMessage = { viewModel.sendMessage(context) },
        onAttachClick = { viewModel.setAttachmentSheetVisible(true) },
        onDismissAttachmentSheet = { viewModel.setAttachmentSheetVisible(false) },
        onOpenSafetyNumber = { viewModel.setSafetyNumberModalVisible(true, context) },
        onDismissSafetyNumber = { viewModel.setSafetyNumberModalVisible(false) },
        onVerifySafetyNumber = { viewModel.verifySafetyNumber(context, true) },
        onScanQrClick = {
            launchPickerSafely(context, "camera scanner") {
                cameraLauncher.launch(null)
            }
        },
        onVerifyScannedCode = { code -> viewModel.verifyWithScannedPayload(context, code) },
        onDocumentOptionClick = {
            viewModel.setAttachmentSheetVisible(false)
            launchPickerSafely(context, "document picker") {
                documentPickerLauncher.launch(arrayOf("*/*"))
            }
        },
        onGalleryOptionClick = {
            viewModel.setAttachmentSheetVisible(false)
            try {
                galleryPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            } catch (_: Throwable) {
                launchPickerSafely(context, "media picker") {
                    documentPickerLauncher.launch(arrayOf("image/*", "video/*"))
                }
            }
        },
        onCameraOptionClick = {
            viewModel.setAttachmentSheetVisible(false)
            launchPickerSafely(context, "camera") {
                cameraLauncher.launch(null)
            }
        },
        onAudioOptionClick = {
            viewModel.setAttachmentSheetVisible(false)
            launchPickerSafely(context, "audio picker") {
                audioPickerLauncher.launch(arrayOf("audio/*"))
            }
        },
        onRemoveBatchItem = { itemId -> viewModel.removePendingBatchAttachment(itemId) },
        onClearBatch = { viewModel.clearPendingBatch() },
        onConfirmSendBatch = { viewModel.confirmAndSendBatch(context) },
        onMediaClick = { rawDescriptor ->
            val isViewOnce = SovereignChunkCrypto.isViewOnceDescriptor(rawDescriptor)
            if (!isViewOnce && rawDescriptor.startsWith("[MEDIA:audio/", ignoreCase = true)) {
                val target = uiState.messages.firstOrNull { it.text == rawDescriptor }
                if (target != null) {
                    viewModel.toggleAudioPlayback(context, target.id, rawDescriptor)
                }
            } else {
                viewModel.openProtectedMediaItem(context, rawDescriptor)
            }
        },
        onDownloadMedia = { rawDescriptor ->
            viewModel.downloadMediaToCacheOnly(context, rawDescriptor)
        },
        onSaveOrOpenMedia = { rawDescriptor ->
            val displayName = ChatFileHelper.resolveDisplayNames(context, rawDescriptor, isFromMe = false).primaryName
            val parsedBlobId = SovereignChunkCrypto.decodeDescriptor(rawDescriptor)?.blobId.orEmpty()
            viewModel.saveOrOpenMediaIfAllowed(context, rawDescriptor) { file, mimeType ->
                viewModel.showFileOpenErrorIfNeeded(context, file, mimeType, displayName, parsedBlobId)
            }
        },
        onCancelTransfer = { transferKey -> viewModel.cancelTransfer(transferKey) },
        onResumeTransfer = { transferKey -> viewModel.resumeTransfer(context, transferKey) },
        onTransferErrorClick = { transferKey, fileName -> viewModel.openTransferErrorForKey(transferKey, fileName) },
        onDismissFileError = { viewModel.dismissFileError() },
        onRemoveFailedUpload = { tempId -> viewModel.removeFailedUploadMessage(tempId) },
        onStartVoiceRecording = { viewModel.startVoiceRecording(context, locked = false) },
        onLockVoiceRecording = { viewModel.setRecordingLocked(true, context) },
        onCancelVoiceRecording = { viewModel.cancelVoiceRecording(context) },
        onSendVoiceRecording = { viewModel.stopAndSendVoiceRecording(context) },
        onRequestAudioPermission = { recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
        onAudioToggleClick = { messageId, descriptor -> viewModel.toggleAudioPlayback(context, messageId, descriptor) },
        onAudioSeek = { messageId, fraction -> viewModel.seekAudioPlayback(messageId, fraction) },
        onAudioSpeedClick = { viewModel.cycleAudioPlaybackSpeed() },
        onSaveGroupAdmins = { newAdmins ->
            viewModel.updateGroupAdmins(newAdmins, context)
        },
        onUpdateGroupPolicies = { newPolicies ->
            val prevConfidential = uiState.isConfidential
            viewModel.updateGroupPolicies(newPolicies, context)
            if (newPolicies.isConfidential != prevConfidential) {
                onConfidentialChanged(uiState.peerId.ifBlank { chat.id }, newPolicies.isConfidential)
            }
        },
        onMessageLongPress = { message -> viewModel.openMessageActions(message) },
        onDismissMessageActions = { viewModel.closeMessageActions() },
        onReplyMessage = { message -> viewModel.startReply(message) },
        onCancelReply = { viewModel.cancelReply() },
        onForwardMessage = { message -> viewModel.startForward(message, context) },
        onConfirmForward = { targets, msg -> viewModel.forwardMessageToChats(context, targets, msg) },
        onCancelForward = { viewModel.cancelForward() },
        onCopyMessage = { message -> viewModel.copyMessageIfAllowed(context, message) },
        onToggleStar = { message -> viewModel.toggleStar(context, message) },
        onTogglePin = { message -> viewModel.togglePin(context, message) },
        onOpenMessageInfo = { message -> viewModel.openMessageInfo(message) },
        onCloseMessageInfo = { viewModel.closeMessageInfo() },
        onDeleteMessage = { message, forEveryone -> viewModel.deleteMessage(context, message, forEveryone) },
        onToggleThreeDotMenu = { viewModel.toggleThreeDotMenu(it) },
        onOpenSearch = { viewModel.openSearch() },
        onCloseSearch = { viewModel.closeSearch() },
        onUpdateSearchQuery = { viewModel.updateSearchQuery(it) },
        onPreviousSearchMatch = { viewModel.previousSearchMatch() },
        onNextSearchMatch = { viewModel.nextSearchMatch() },
        onOpenStarredMessages = { viewModel.openStarredMessages(context) },
        onCloseStarredMessages = { viewModel.closeStarredMessages() },
        onUnstarMessage = { message -> viewModel.unstarMessage(context, message) },
        onJumpToMessage = { message -> viewModel.jumpToMessageFromStarred(message) },
        onOpenContactInfo = { viewModel.setContactInfoVisible(true) },
        onCloseContactInfo = { viewModel.setContactInfoVisible(false) },
        onToggleBlockUser = {
            val nextBlocked = !uiState.isBlocked
            viewModel.toggleBlockUser(context)
            onPeerBlockStateChanged(uiState.peerId, nextBlocked)
        },
        onSyncBlockStateFromProfile = { peerId, nowBlocked ->
            viewModel.syncBlockStateFromProfile(peerId, nowBlocked, context)
            onPeerBlockStateChanged(peerId, nowBlocked)
        },
        onOpenPeerChatFromProfile = onOpenPeerChatFromProfile,
        onOpenDisappearingModal = { viewModel.setDisappearingModalVisible(true) },
        onCloseDisappearingModal = { viewModel.setDisappearingModalVisible(false) },
        onSelectDisappearingDuration = { seconds -> viewModel.setDisappearingTimer(context, seconds) },
        onOpenMediaLightbox = { idx -> viewModel.openMediaLightbox(idx) },
        onOpenMediaByDescriptor = { descriptor -> viewModel.openMediaLightboxByDescriptor(descriptor) },
        onJumpToMessageById = { msgId -> viewModel.jumpToMessageById(msgId) },
        onCloseMediaLightbox = { viewModel.closeMediaLightbox(context) },
        onViewOnceToggle = { viewModel.setViewOnceUploadEnabled(it) },
        onStrictFlattenPdfToggle = { viewModel.setStrictFlattenPdfEnabled(it) },
        onViewOnceContentReady = { msg -> viewModel.onViewOnceContentReady(context, msg) },
        onDismissContinuityNotice = { viewModel.dismissContinuityNotice(context) },
        onUpdateChatMuted = { muted -> viewModel.updateChatMuteState(muted) },
        onUploadGroupAvatar = { cleanBytes, rotateDays ->
            viewModel.uploadGroupAvatar(context, cleanBytes, rotateDays)
        },
        onRemoveGroupAvatar = { viewModel.removeGroupAvatar(context) },
        onRemoveGroupMember = { memberId, rotateIcon ->
            viewModel.removeGroupMember(context, memberId, rotateIcon)
        },
        onOpenAddGroupMemberPicker = { viewModel.loadEligibleGroupAddCandidates(context) },
        onAddGroupMembers = { members -> viewModel.addGroupMembers(context, members) },
        onLeaveGroupConfirmed = {
            val leftGroupId = uiState.peerId
            viewModel.leaveGroup(context) {
                if (onGroupLeft != null) {
                    onGroupLeft(leftGroupId)
                } else {
                    onBackClick()
                }
            }
        },
        onAvatarScrubError = { msg -> viewModel.showAvatarScrubError(msg) },
        onToggleConfidentialMode = { enabled ->
            viewModel.setConfidentialMode(context, enabled)
            onConfidentialChanged(uiState.peerId.ifBlank { chat.id }, enabled)
        },
        onOpenConfidentialInfo = { viewModel.setConfidentialInfoVisible(true) },
        onDismissConfidentialInfo = { viewModel.setConfidentialInfoVisible(false) },
        onDismissReminderSuggestion = { messageId -> viewModel.dismissReminderSuggestion(messageId) },
        onOpenReminderSheet = { msg, suggestion -> viewModel.openReminderForMessage(context, msg, suggestion) },
        onDismissReminderSheet = { viewModel.dismissReminderSheet() },
        onSaveReminder = { target, spec -> viewModel.saveReminder(context, target, spec) },
        onDeleteReminder = { target -> viewModel.removeReminderFromSheet(context, target) },
        onOpenSavedReminders = { viewModel.openSavedReminders() },
        onCloseSavedReminders = { viewModel.closeSavedReminders() },
        onRefreshReminders = { viewModel.refreshActiveReminders(context) },
        onDeleteDemoReminder = { msgId -> viewModel.deleteDemoReminder(context, msgId) },
        onOpenScheduleComposer = { viewModel.openScheduleForComposer(context) },
        onDismissScheduleSheet = { viewModel.dismissScheduleSheet() },
        onSaveScheduledMessage = { target, spec -> viewModel.saveScheduledMessage(context, target, spec) },
        onDeleteScheduledMessage = { target -> viewModel.removeScheduleFromSheet(context, target) },
        onOpenSavedScheduledMessages = { viewModel.openSavedScheduledMessages() },
        onCloseSavedScheduledMessages = { viewModel.closeSavedScheduledMessages() },
        onRefreshScheduledSummary = { viewModel.refreshActiveScheduledSummary(context) },
        onSaveDemoSchedule = { existingItem, spec ->
            viewModel.saveDemoScheduledMessage(
                context = context,
                target = ScheduleMessageSheetTarget(
                    conversationId = existingItem.conversationId,
                    peerAccountId = existingItem.peerAccountId,
                    peerName = existingItem.conversationTitle,
                    isGroup = existingItem.isGroup,
                    isConfidential = existingItem.isConfidential,
                    initialDraftText = spec.content,
                    existingSchedule = existingItem
                ),
                spec = spec
            )
        },
        onPauseDemoSchedule = { scheduleId -> viewModel.pauseDemoSchedule(context, scheduleId) },
        onResumeDemoSchedule = { scheduleId -> viewModel.resumeDemoSchedule(context, scheduleId) },
        onSkipDemoSchedule = { scheduleId -> viewModel.skipDemoSchedule(context, scheduleId) },
        onDeleteDemoSchedule = { scheduleId -> viewModel.deleteDemoSchedule(context, scheduleId) },
        onOpenCreatePoll = { viewModel.openCreatePollFlow(context) },
        onHandleCreatePollBack = { viewModel.handleCreatePollBack() },
        onSelectCreatePollMode = { viewModel.selectCreatePollMode(it) },
        onJumpCreatePollStep = { viewModel.jumpToCreatePollStep(it) },
        onUpdateCreatePollQuestion = { viewModel.updateCreatePollQuestion(it) },
        onUpdateCreatePollChoiceCap = { viewModel.updateCreatePollChoiceCap(it) },
        onAddCreatePollOption = { viewModel.addCreatePollOption() },
        onRemoveCreatePollOption = { viewModel.removeCreatePollOption(it) },
        onUpdateCreatePollOptionText = { idx, value -> viewModel.updateCreatePollOptionText(idx, value) },
        onUpdateCreatePollDraft = { viewModel.updateCreatePollDraft(it) },
        onCreateAndStagePoll = { viewModel.createAndStagePollWithLoader(context) },
        onSendStagedPoll = { viewModel.sendStagedPollToChat(context) },
        onTogglePollVote = { pollId, optionId -> viewModel.togglePollVoteOption(context, pollId, optionId) },
        onOpenViewVotes = { viewModel.openViewVotesSheet(it) },
        onDismissViewVotes = { viewModel.dismissViewVotesSheet() },
        onOpenVoteNote = { viewModel.openVoteNoteSheet(it) },
        onDismissVoteNote = { viewModel.dismissVoteNoteSheet() },
        onSaveVoteNote = { pollId, note -> viewModel.savePollVoteNote(context, pollId, note) },
        onOpenSuggestPollOption = { viewModel.openSuggestPollOptionSheet(it) },
        onDismissSuggestPollOption = { viewModel.dismissSuggestPollOptionSheet() },
        onSubmitSuggestedPollOption = { pollId, label -> viewModel.submitSuggestedPollOption(context, pollId, label) },
        onClosePollNow = { viewModel.closePollNow(context, it) },
        onPinWinningPollDecision = { viewModel.pinWinningPollDecision(context, it) },
        onScheduleReminderForPollWinner = { viewModel.scheduleReminderForPollWinner(context, it) },
        onClearFocusedMessage = { viewModel.clearFocusedMessage() }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatConversationContent(
    uiState: ChatUiState,
    onBackClick: () -> Unit,
    onInputTextChanged: (String, Int) -> Unit = { _, _ -> },
    onComposerSelectionChanged: (Int, Int) -> Unit = { _, _ -> },
    onSelectMentionSuggestion: (MentionSuggestion) -> Pair<String, Int>? = { null },
    onDismissMentionSuggestions: () -> Unit = {},
    onConsumeNextUnreadMention: () -> Unit = {},
    onMentionClickedInBubble: (String, String) -> Unit = { _, _ -> },
    onDismissTappedMentionMember: () -> Unit = {},
    onToggleInputFormat: (Int, Int, Int) -> Unit = { _, _, _ -> },
    onSendMessage: () -> Unit = {},
    onAttachClick: () -> Unit = {},
    onDismissAttachmentSheet: () -> Unit = {},
    onOpenSafetyNumber: () -> Unit = {},
    onDismissSafetyNumber: () -> Unit = {},
    onVerifySafetyNumber: () -> Unit = {},
    onScanQrClick: () -> Unit = {},
    onVerifyScannedCode: (String) -> Boolean = { false },
    onDocumentOptionClick: () -> Unit = {},
    onGalleryOptionClick: () -> Unit = {},
    onCameraOptionClick: () -> Unit = {},
    onAudioOptionClick: () -> Unit = {},
    onRemoveBatchItem: (String) -> Unit = {},
    onClearBatch: () -> Unit = {},
    onConfirmSendBatch: () -> Unit = {},
    onMediaClick: (String) -> Unit = {},
    onDownloadMedia: (String) -> Unit = {},
    onSaveOrOpenMedia: (String) -> Unit = {},
    onCancelTransfer: (String) -> Unit = {},
    onResumeTransfer: (String) -> Unit = {},
    onTransferErrorClick: (String, String) -> Unit = { _, _ -> },
    onDismissFileError: () -> Unit = {},
    onRemoveFailedUpload: (String) -> Unit = {},
    onStartVoiceRecording: () -> Boolean = { false },
    onLockVoiceRecording: () -> Unit = {},
    onCancelVoiceRecording: () -> Unit = {},
    onSendVoiceRecording: () -> Unit = {},
    onRequestAudioPermission: () -> Unit = {},
    onAudioToggleClick: (String, String) -> Unit = { _, _ -> },
    onAudioSeek: (String, Float) -> Unit = { _, _ -> },
    onAudioSpeedClick: () -> Unit = {},
    onSaveGroupAdmins: (Set<String>) -> Unit = {},
    onUpdateGroupPolicies: (GroupPolicyRecord) -> Unit = {},
    onMessageLongPress: (ChatMessage) -> Unit = {},
    onDismissMessageActions: () -> Unit = {},
    onReplyMessage: (ChatMessage) -> Unit = {},
    onCancelReply: () -> Unit = {},
    onForwardMessage: (ChatMessage) -> Unit = {},
    onConfirmForward: (List<String>, ChatMessage) -> Unit = { _, _ -> },
    onCancelForward: () -> Unit = {},
    onCopyMessage: (ChatMessage) -> Unit = {},
    onToggleStar: (ChatMessage) -> Unit = {},
    onTogglePin: (ChatMessage) -> Unit = {},
    onOpenMessageInfo: (ChatMessage) -> Unit = {},
    onCloseMessageInfo: () -> Unit = {},
    onDeleteMessage: (ChatMessage, Boolean) -> Unit = { _, _ -> },
    onToggleThreeDotMenu: (Boolean?) -> Unit = {},
    onOpenSearch: () -> Unit = {},
    onCloseSearch: () -> Unit = {},
    onUpdateSearchQuery: (String) -> Unit = {},
    onPreviousSearchMatch: () -> Unit = {},
    onNextSearchMatch: () -> Unit = {},
    onOpenStarredMessages: () -> Unit = {},
    onCloseStarredMessages: () -> Unit = {},
    onUnstarMessage: (ChatMessage) -> Unit = {},
    onJumpToMessage: (ChatMessage) -> Unit = {},
    onOpenContactInfo: () -> Unit = {},
    onCloseContactInfo: () -> Unit = {},
    onToggleBlockUser: () -> Unit = {},
    onOpenDisappearingModal: () -> Unit = {},
    onCloseDisappearingModal: () -> Unit = {},
    onSelectDisappearingDuration: (Long) -> Unit = {},
    onOpenMediaLightbox: (Int) -> Unit = {},
    onOpenMediaByDescriptor: (String) -> Unit = {},
    onJumpToMessageById: (String) -> Unit = {},
    onCloseMediaLightbox: () -> Unit = {},
    onViewOnceToggle: (Boolean) -> Unit = {},
    onStrictFlattenPdfToggle: (Boolean) -> Unit = {},
    onViewOnceContentReady: (ChatMessage) -> Unit = {},
    onDismissContinuityNotice: () -> Unit = {},
    onUpdateChatMuted: (Boolean) -> Unit = {},
    onUploadGroupAvatar: (ByteArray, Int) -> Unit = { _, _ -> },
    onRemoveGroupAvatar: () -> Unit = {},
    onRemoveGroupMember: (String, Boolean) -> Unit = { _, _ -> },
    onOpenAddGroupMemberPicker: () -> Unit = {},
    onAddGroupMembers: (List<GroupMemberItem>) -> Unit = {},
    onLeaveGroupConfirmed: () -> Unit = {},
    onAvatarScrubError: (String) -> Unit = {},
    onSyncBlockStateFromProfile: (String, Boolean) -> Unit = { _, _ -> },
    onOpenPeerChatFromProfile: ((peerId: String, displayName: String, username: String) -> Unit)? = null,
    onToggleConfidentialMode: (Boolean) -> Unit = {},
    onOpenConfidentialInfo: () -> Unit = {},
    onDismissConfidentialInfo: () -> Unit = {},
    onDismissReminderSuggestion: (String) -> Unit = {},
    onOpenReminderSheet: (ChatMessage, ReminderSuggestion?) -> Unit = { _, _ -> },
    onDismissReminderSheet: () -> Unit = {},
    onSaveReminder: (SetReminderSheetTarget, ReminderScheduleSpec) -> Unit = { _, _ -> },
    onDeleteReminder: (SetReminderSheetTarget) -> Unit = {},
    onOpenSavedReminders: () -> Unit = {},
    onCloseSavedReminders: () -> Unit = {},
    onRefreshReminders: () -> Unit = {},
    onDeleteDemoReminder: (String) -> Unit = {},
    onOpenScheduleComposer: () -> Unit = {},
    onDismissScheduleSheet: () -> Unit = {},
    onSaveScheduledMessage: (ScheduleMessageSheetTarget, ScheduledRuleSpec) -> Unit = { _, _ -> },
    onDeleteScheduledMessage: (ScheduleMessageSheetTarget) -> Unit = {},
    onOpenSavedScheduledMessages: () -> Unit = {},
    onCloseSavedScheduledMessages: () -> Unit = {},
    onRefreshScheduledSummary: () -> Unit = {},
    onSaveDemoSchedule: (SavedScheduledUiItem, ScheduledRuleSpec) -> Unit = { _, _ -> },
    onPauseDemoSchedule: (String) -> Unit = {},
    onResumeDemoSchedule: (String) -> Unit = {},
    onSkipDemoSchedule: (String) -> Unit = {},
    onDeleteDemoSchedule: (String) -> Unit = {},
    onOpenCreatePoll: () -> Unit = {},
    onHandleCreatePollBack: () -> Unit = {},
    onSelectCreatePollMode: (PollMode) -> Unit = {},
    onJumpCreatePollStep: (CreatePollStep) -> Unit = {},
    onUpdateCreatePollQuestion: (String) -> Unit = {},
    onUpdateCreatePollChoiceCap: (Int) -> Unit = {},
    onAddCreatePollOption: () -> Unit = {},
    onRemoveCreatePollOption: (Int) -> Unit = {},
    onUpdateCreatePollOptionText: (Int, String) -> Unit = { _, _ -> },
    onUpdateCreatePollDraft: ((CreatePollDraft) -> CreatePollDraft) -> Unit = {},
    onCreateAndStagePoll: () -> Unit = {},
    onSendStagedPoll: () -> Unit = {},
    onTogglePollVote: (String, String) -> Unit = { _, _ -> },
    onOpenViewVotes: (String) -> Unit = {},
    onDismissViewVotes: () -> Unit = {},
    onOpenVoteNote: (String) -> Unit = {},
    onDismissVoteNote: () -> Unit = {},
    onSaveVoteNote: (String, String) -> Unit = { _, _ -> },
    onOpenSuggestPollOption: (String) -> Unit = {},
    onDismissSuggestPollOption: () -> Unit = {},
    onSubmitSuggestedPollOption: (String, String) -> Unit = { _, _ -> },
    onClosePollNow: (String) -> Unit = {},
    onPinWinningPollDecision: (PollUiSummary) -> Unit = {},
    onScheduleReminderForPollWinner: (PollUiSummary) -> Unit = {},
    onClearFocusedMessage: () -> Unit = {}
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val startEncryptedCall = app.platform.client.ui.screens.call.rememberEncryptedCallLauncher(context, scope)
    val startEncryptedGroupCall = app.platform.client.ui.screens.call.rememberEncryptedGroupCallLauncher(context, scope)

    var isGroupInfoOpen by remember { mutableStateOf(false) }
    var isAddMemberPickerOpen by remember { mutableStateOf(false) }
    var isGroupSettingsOpen by remember { mutableStateOf(false) }
    var isChatNotificationsOpen by remember { mutableStateOf(false) }
    var isMediaLinksOpen by remember(uiState.peerId) { mutableStateOf(false) }
    var pendingChatLinkUrl by remember(uiState.peerId) { mutableStateOf<String?>(null) }
    var showOverflowBlockConfirm by remember { mutableStateOf(false) }
    var showTurnOffConfidentialConfirm by remember { mutableStateOf(false) }
    var memberProfileTarget by remember { mutableStateOf<PeerProfileNavTarget?>(null) }

    var composerFieldValue by remember(uiState.peerId) {
        mutableStateOf(
            TextFieldValue(
                text = uiState.inputText,
                selection = TextRange(uiState.inputText.length)
            )
        )
    }
    LaunchedEffect(uiState.inputText) {
        if (composerFieldValue.text != uiState.inputText) {
            val clampedSel = TextRange(
                composerFieldValue.selection.start.coerceIn(0, uiState.inputText.length),
                composerFieldValue.selection.end.coerceIn(0, uiState.inputText.length)
            )
            composerFieldValue = TextFieldValue(
                text = uiState.inputText,
                selection = if (uiState.inputText.isEmpty()) TextRange.Zero else clampedSel
            )
        }
    }

    val rawAccountId = remember(context) {
        SessionManager.getInstance(context).getAccountId().orEmpty()
    }
    val rawUsername = remember(context) {
        SessionManager.getInstance(context).getUsername().orEmpty()
    }
    val selfGroupMember = remember(uiState.isGroup, uiState.groupMembers, rawAccountId) {
        if (!uiState.isGroup) {
            null
        } else {
            uiState.groupMembers.firstOrNull {
                (rawAccountId.isNotBlank() && it.id.equals(rawAccountId, ignoreCase = true)) || it.id == "self"
            }
        }
    }
    val viewerAccountId = remember(rawAccountId, selfGroupMember?.id, uiState.isGroup) {
        if (uiState.isGroup && rawAccountId == "TEST-8842-DEM9" && selfGroupMember?.id == "self") {
            "self"
        } else {
            rawAccountId.ifBlank { selfGroupMember?.id.orEmpty() }
        }
    }
    val viewerUsername = remember(rawUsername, selfGroupMember?.username) {
        rawUsername.ifBlank { selfGroupMember?.username.orEmpty() }
    }
    val viewerGroupRole = remember(selfGroupMember?.role) {
        selfGroupMember?.role?.name
    }
    val canManageConfidential = remember(uiState.isGroup, uiState.groupMembers) {
        if (!uiState.isGroup) {
            true
        } else {
            val myId = SessionManager.getInstance(context).getAccountId().orEmpty()
            val myMember = uiState.groupMembers.firstOrNull {
                (myId.isNotBlank() && it.id == myId) || it.id == "self"
            }
            myMember == null ||
                myMember.role == GroupRole.OWNER ||
                myMember.role == GroupRole.ADMIN
        }
    }
    val canSendMessages = remember(uiState.isGroup, uiState.groupPolicies.sendMessagesRole, uiState.groupMembers) {
        if (!uiState.isGroup) {
            true
        } else if (uiState.groupPolicies.sendMessagesRole == "ADMINS") {
            val myId = SessionManager.getInstance(context).getAccountId().orEmpty()
            val myMember = uiState.groupMembers.firstOrNull {
                (myId.isNotBlank() && it.id == myId) || it.id == "self"
            }
            myMember == null ||
                myMember.role == GroupRole.OWNER ||
                myMember.role == GroupRole.ADMIN
        } else {
            true
        }
    }
    val viewerWatermarkLabel = remember(context) {
        val handle = SessionManager.getInstance(context).getUsername().orEmpty().trim()
        if (handle.isNotBlank()) {
            val clean = if (handle.startsWith("@")) handle else "@$handle"
            "Protected • $clean"
        } else {
            "Protected"
        }
    }
    var isExternalDisplayActive by remember(uiState.isConfidential) {
        mutableStateOf(
            uiState.isConfidential &&
                DisplayPrivacyShield.isExternalOrVirtualDisplayActive(context)
        )
    }
    var accessibilityAudit by remember(uiState.isConfidential) {
        mutableStateOf(
            if (uiState.isConfidential) AccessibilitySpywareGuard.evaluate(context) else AccessibilityAuditReport()
        )
    }
    DisposableEffect(context, uiState.isConfidential) {
        if (!uiState.isConfidential) {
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
    var messagePendingDelete by remember { mutableStateOf<ChatMessage?>(null) }
    val expandedBlockedClusterKeys = remember(uiState.peerId, uiState.blockedGroupMode) {
        mutableStateMapOf<String, Boolean>()
    }
    val peekedReplyMessageIds = remember(uiState.peerId) {
        mutableStateMapOf<String, Boolean>()
    }
    val timelineEntries = remember(
        uiState.messages,
        uiState.isGroup,
        uiState.blockedGroupIdentifiers,
        uiState.blockedGroupMode
    ) {
        buildBlockedAwareTimeline(
            messages = uiState.messages,
            isGroup = uiState.isGroup,
            blockedIdentifiers = uiState.blockedGroupIdentifiers,
            mode = uiState.blockedGroupMode
        )
    }

    // Smooth auto-scroll when a search match or starred message is focused
    LaunchedEffect(uiState.focusedMessageId, timelineEntries) {
        uiState.focusedMessageId?.let { targetId ->
            val index = timelineEntries.indexOfFirst { entry ->
                when (entry) {
                    is TimelineRenderEntry.StandardMessage -> entry.message.id == targetId
                    is TimelineRenderEntry.BlockedFoldCluster -> entry.messages.any { it.id == targetId }
                }
            }
            if (index != -1) {
                val entry = timelineEntries[index]
                if (entry is TimelineRenderEntry.BlockedFoldCluster) {
                    expandedBlockedClusterKeys[entry.clusterKey] = true
                }
                listState.animateScrollToItem(index)
                if (!uiState.isSearchActive) {
                    kotlinx.coroutines.delay(1600L)
                    onClearFocusedMessage()
                }
            }
        }
    }

    val isScrolledUp by remember(timelineEntries.size) {
        derivedStateOf {
            listState.firstVisibleItemIndex < timelineEntries.size - 2
        }
    }

    // Arctic Mist Wallpaper & Clean Conversation Palette
    val bgCream = Color(0xFFEEF5F8)
    val cardWhite = Color(0xFFFFFFFF)
    val primaryTeal = Color(0xFF1E758C)
    val primaryTealDark = Color(0xFF145363)
    val primaryTealLight = Color(0xFF2B8EA6)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldAccent = Color(0xFF059669)

    val tealGradient = Brush.linearGradient(
        colors = listOf(primaryTeal, primaryTealLight)
    )

    ChatWallpaperBackground(
        modifier = Modifier.fillMaxSize(),
        topWash = bgCream,
        midWash = Color(0xFFF6FAFC),
        bottomWash = Color(0xFFEAF2F6),
        patternInk = primaryTeal.copy(alpha = 0.068f)
    ) {
    Scaffold(
        topBar = {
            Column {
                AnimatedContent(
                    targetState = uiState.isSearchActive,
                    transitionSpec = {
                        (slideInVertically(
                            animationSpec = tween(240, easing = LithoqMotion.EmphasizedDecelerate),
                            initialOffsetY = { -it / 3 }
                        ) + fadeIn(tween(220, easing = LithoqMotion.StandardEasing))) togetherWith
                            (slideOutVertically(
                                animationSpec = tween(180, easing = LithoqMotion.EmphasizedAccelerate),
                                targetOffsetY = { -it / 4 }
                            ) + fadeOut(tween(150, easing = LithoqMotion.StandardEasing)))
                    },
                    label = "ChatSearchTopBarTransition"
                ) { searchActive ->
                    if (searchActive) {
                        val searchMatches = remember(uiState.searchQuery, uiState.messages) {
                            if (uiState.searchQuery.isBlank()) emptyList()
                            else uiState.messages.filter {
                                val textBody = if (PollWireCodec.isPollMessage(it.text)) {
                                    PollWireCodec.copyableText(it.text)
                                } else {
                                    LithoqRichTextCodec.plainText(it.text)
                                }
                                textBody.contains(uiState.searchQuery, ignoreCase = true)
                            }
                        }

                        SearchMessageTopBar(
                            query = uiState.searchQuery,
                            onQueryChange = onUpdateSearchQuery,
                            matchCount = searchMatches.size,
                            currentMatchIndex = uiState.searchMatchIndex,
                            onPreviousMatch = onPreviousSearchMatch,
                            onNextMatch = onNextSearchMatch,
                            onCloseSearch = onCloseSearch,
                            cardWhite = cardWhite,
                            textPrimary = textPrimary,
                            textSecondary = textSecondary,
                            borderLight = borderLight
                        )
                    } else {
                        TopAppBar(
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            if (uiState.isGroup) isGroupInfoOpen = true else onOpenContactInfo()
                                        }
                                ) {
                                    SovereignCircularAvatar(
                                        identifier = uiState.peerId.ifBlank { uiState.peerName },
                                        initials = uiState.peerInitials.ifBlank { uiState.peerName.take(2).uppercase() },
                                        localPath = uiState.peerAvatarUrl,
                                        size = 38.dp,
                                        fontSize = 13.5.sp,
                                        isHidden = uiState.isBlocked,
                                        fontWeight = FontWeight.Medium
                                    )

                                    Spacer(modifier = Modifier.width(11.dp))

                                    // Peer Name & Clean Subtitle
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = uiState.peerName,
                                            fontSize = 16.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Spacer(modifier = Modifier.height(1.dp))
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = if (uiState.isConfidential) {
                                                Modifier.clickable { onOpenConfidentialInfo() }
                                            } else {
                                                Modifier
                                            }
                                        ) {
                                            if (uiState.isConfidential) {
                                                Icon(
                                                    imageVector = Icons.Default.Lock,
                                                    contentDescription = "Confidential chat",
                                                    tint = primaryTeal,
                                                    modifier = Modifier.size(11.dp)
                                                )
                                                Text(
                                                    text = "Confidential •",
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = primaryTeal
                                                )
                                            }
                                            Text(
                                                text = uiState.statusSubtitle,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Normal,
                                                color = textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = onBackClick) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back",
                                        tint = textPrimary
                                    )
                                }
                            },
                            actions = {
                                if (uiState.isGroup) {
                                    val memberIds = uiState.groupMembers.mapNotNull { m -> m.id.takeIf { it.isNotBlank() } }
                                    IconButton(onClick = {
                                        if (memberIds.isEmpty()) {
                                            android.widget.Toast.makeText(context, "Group members still syncing.", android.widget.Toast.LENGTH_SHORT).show()
                                        } else {
                                            startEncryptedGroupCall(uiState.peerId, uiState.peerName, memberIds, false)
                                        }
                                    }) {
                                        Icon(
                                            imageVector = Icons.Default.Call,
                                            contentDescription = "Group Voice Call",
                                            tint = textPrimary
                                        )
                                    }
                                    IconButton(onClick = {
                                        if (memberIds.isEmpty()) {
                                            android.widget.Toast.makeText(context, "Group members still syncing.", android.widget.Toast.LENGTH_SHORT).show()
                                        } else {
                                            startEncryptedGroupCall(uiState.peerId, uiState.peerName, memberIds, true)
                                        }
                                    }) {
                                        Icon(
                                            imageVector = Icons.Default.Videocam,
                                            contentDescription = "Group Video Call",
                                            tint = textPrimary
                                        )
                                    }
                                    IconButton(onClick = { isGroupInfoOpen = true }) {
                                        Icon(
                                            imageVector = Icons.Default.Info,
                                            contentDescription = "Group Info",
                                            tint = primaryTeal
                                        )
                                    }
                                } else {
                                    IconButton(onClick = {
                                        if (uiState.isBlocked) {
                                            android.widget.Toast.makeText(context, "Unblock ${uiState.peerName} to start a call.", android.widget.Toast.LENGTH_SHORT).show()
                                        } else {
                                            startEncryptedCall(uiState.peerName, uiState.peerId, false)
                                        }
                                    }) {
                                        Icon(
                                            imageVector = Icons.Default.Call,
                                            contentDescription = "Voice Call",
                                            tint = textPrimary
                                        )
                                    }
                                    IconButton(onClick = {
                                        if (uiState.isBlocked) {
                                            android.widget.Toast.makeText(context, "Unblock ${uiState.peerName} to start a video call.", android.widget.Toast.LENGTH_SHORT).show()
                                        } else {
                                            startEncryptedCall(uiState.peerName, uiState.peerId, true)
                                        }
                                    }) {
                                        Icon(
                                            imageVector = Icons.Default.Videocam,
                                            contentDescription = "Video Call",
                                            tint = textPrimary
                                        )
                                    }
                                }

                                // WhatsApp Three-Dot Overflow Menu (⋮)
                                ThreeDotOverflowMenu(
                                    isExpanded = uiState.isThreeDotMenuOpen,
                                    onDismissRequest = { onToggleThreeDotMenu(false) },
                                    onToggleMenu = { onToggleThreeDotMenu(null) },
                                    onSearchClick = onOpenSearch,
                                    onStarredMessagesClick = onOpenStarredMessages,
                                    onContactOrGroupInfoClick = {
                                        if (uiState.isGroup) isGroupInfoOpen = true else onOpenContactInfo()
                                    },
                                    onMediaClick = {
                                        isMediaLinksOpen = true
                                    },
                                    onMuteClick = {
                                        isChatNotificationsOpen = true
                                    },
                                    isGroup = uiState.isGroup,
                                    isMuted = uiState.isMuted,
                                    isConfidential = uiState.isConfidential,
                                    isBlocked = uiState.isBlocked,
                                    peerDisplayName = uiState.peerName,
                                    onConfidentialClick = {
                                        if (!canManageConfidential) {
                                            onOpenConfidentialInfo()
                                        } else if (uiState.isConfidential) {
                                            showTurnOffConfidentialConfirm = true
                                        } else {
                                            onToggleConfidentialMode(true)
                                        }
                                    },
                                    onBlockToggleClick = { showOverflowBlockConfirm = true },
                                    reminderCount = uiState.activeReminderMessageIds.size,
                                    onRemindersClick = onOpenSavedReminders,
                                    scheduledCount = uiState.activeScheduledCount,
                                    onScheduledMessagesClick = onOpenSavedScheduledMessages,
                                    primaryTeal = primaryTeal,
                                    cardWhite = cardWhite,
                                    textPrimary = textPrimary,
                                    textSecondary = textSecondary,
                                    borderLight = borderLight
                                )
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = cardWhite
                            )
                        )
                        HorizontalDivider(thickness = 0.6.dp, color = Color(0xFFE2E8F0))
                    }
                }

                if (!uiState.isGroup && !uiState.isSearchActive) {
                    val bannerConfig = when {
                        uiState.ktGossipAlert != null -> Triple(
                            "KT Split-View Alert",
                            uiState.ktGossipAlert,
                            true
                        )
                        uiState.keyChangeWarning != null -> Triple(
                            "Security Code Changed (Unverified)",
                            uiState.keyChangeWarning,
                            false
                        )
                        uiState.continuityNotice != null -> Triple(
                            "Verified Re-Key Continuity (ML-DSA-44)",
                            uiState.continuityNotice,
                            null
                        )
                        else -> null
                    }
                    if (bannerConfig != null) {
                        TrustAndGossipBanner(
                            title = bannerConfig.first,
                            message = bannerConfig.second,
                            severityIsCriticalRed = bannerConfig.third,
                            onActionClick = onOpenSafetyNumber,
                            onDismissClick = if (bannerConfig.third == null) onDismissContinuityNotice else null
                        )
                    }
                }

                if (uiState.pinnedMessage != null && !uiState.isSearchActive) {
                    val pinnedIsBlocked = uiState.isGroup &&
                        isMessageFromBlockedMember(uiState.pinnedMessage, uiState.blockedGroupIdentifiers)
                    val pinnedPoll = uiState.pinnedPollSummary?.takeIf {
                        it.poll.messageId == uiState.pinnedMessage.id
                    }
                    if (pinnedPoll != null && !pinnedIsBlocked) {
                        PinnedPollBanner(
                            summary = pinnedPoll,
                            onJumpToPoll = { onJumpToMessageById(uiState.pinnedMessage.id) },
                            onUnpinClick = { onTogglePin(uiState.pinnedMessage) }
                        )
                    } else {
                        PinnedMessageBanner(
                            pinnedMessage = uiState.pinnedMessage,
                            onUnpinClick = { onTogglePin(uiState.pinnedMessage) },
                            primaryTeal = primaryTeal,
                            textPrimary = textPrimary,
                            cardWhite = cardWhite,
                            borderLight = borderLight,
                            isBlockedSender = pinnedIsBlocked
                        )
                    }
                }

                AnimatedVisibility(
                    visible = uiState.activeScheduledCount > 0 && !uiState.isSearchActive,
                    enter = fadeIn(tween(180)) + expandVertically(tween(180)),
                    exit = fadeOut(tween(140)) + shrinkVertically(tween(150))
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenSavedScheduledMessages),
                            color = Color(0xFFF0F9FB)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ScheduleSend,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(15.dp)
                                )
                                val countLabel = if (uiState.activeScheduledCount == 1) {
                                    "1 scheduled message"
                                } else {
                                    "${uiState.activeScheduledCount} scheduled messages"
                                }
                                Text(
                                    text = if (!uiState.nextScheduledSendLabel.isNullOrBlank()) {
                                        "$countLabel · ${uiState.nextScheduledSendLabel}"
                                    } else {
                                        countLabel
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryTeal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = "Manage scheduled messages",
                                    tint = primaryTeal,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.5.dp, color = Color(0xFFD3ECF2))
                    }
                }
            }
        },
    bottomBar = {
        // Floating Composer Bar over continuous edge-to-edge wallpaper
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color(0xFFEAF2F6).copy(alpha = 0.78f),
                            Color(0xFFEAF2F6).copy(alpha = 0.94f)
                        )
                    )
                )
                .imePadding()
                .navigationBarsPadding()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (uiState.replyingToMessage != null) {
                    QuotedReplyPreviewBar(
                        replyingMessage = uiState.replyingToMessage,
                        onCancelReply = onCancelReply,
                        primaryTeal = primaryTeal,
                        cardWhite = cardWhite,
                        textPrimary = textPrimary,
                        textSecondary = textSecondary,
                        borderLight = borderLight
                    )
                }

                if (uiState.isBlocked) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleBlockUser() }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = cardWhite,
                        border = BorderStroke(0.6.dp, borderLight),
                        shadowElevation = 0.5.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp, horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Block,
                                contentDescription = null,
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "You blocked this contact. Tap to unblock.",
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = textSecondary
                            )
                        }
                    }
                } else {
                    if (canSendMessages && !uiState.isRecordingVoice) {
                        if (uiState.isGroup) {
                            MentionSuggestionStrip(
                                visible = uiState.activeMentionQuery != null && uiState.mentionSuggestions.isNotEmpty(),
                                suggestions = uiState.mentionSuggestions,
                                onSelectSuggestion = { suggestion ->
                                    onSelectMentionSuggestion(suggestion)?.let { (updatedText, updatedCursor) ->
                                        composerFieldValue = TextFieldValue(
                                            text = updatedText,
                                            selection = TextRange(updatedCursor.coerceIn(0, updatedText.length))
                                        )
                                    }
                                },
                                onDismiss = onDismissMentionSuggestions,
                                primaryTeal = primaryTeal,
                                cardWhite = cardWhite,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary
                            )
                        }

                        val textLen = composerFieldValue.text.length
                        val selStart = minOf(composerFieldValue.selection.start, composerFieldValue.selection.end)
                            .coerceIn(0, textLen)
                        val selEnd = maxOf(composerFieldValue.selection.start, composerFieldValue.selection.end)
                            .coerceIn(0, textLen)
                        val hasSelection = !composerFieldValue.selection.collapsed && selEnd > selStart

                        LithoqSelectionFormatStrip(
                            visible = hasSelection,
                            isBoldActive = hasSelection && LithoqRichTextCodec.isRangeFullyStyled(
                                spans = uiState.inputFormatSpans,
                                start = selStart,
                                end = selEnd,
                                styleFlag = LithoqStyleFlag.BOLD,
                                maxLen = textLen
                            ),
                            isItalicActive = hasSelection && LithoqRichTextCodec.isRangeFullyStyled(
                                spans = uiState.inputFormatSpans,
                                start = selStart,
                                end = selEnd,
                                styleFlag = LithoqStyleFlag.ITALIC,
                                maxLen = textLen
                            ),
                            onToggleBold = { onToggleInputFormat(selStart, selEnd, LithoqStyleFlag.BOLD) },
                            onToggleItalic = { onToggleInputFormat(selStart, selEnd, LithoqStyleFlag.ITALIC) },
                            primaryTeal = primaryTeal,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .padding(bottom = 2.dp)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        val isComposing = uiState.inputText.trim().isNotBlank()
                        val localContext = androidx.compose.ui.platform.LocalContext.current

                        if (uiState.isRecordingVoice) {
                            VoiceRecordingComposerBar(
                                durationMs = uiState.recordingDurationMs,
                                amplitude = uiState.recordingAmplitude,
                                isLocked = uiState.isRecordingLocked,
                                onCancelClick = onCancelVoiceRecording,
                                onLockClick = onLockVoiceRecording,
                                primaryTeal = primaryTeal,
                                cardWhite = cardWhite,
                                textPrimary = textPrimary,
                                textSecondary = textSecondary,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 42.dp)
                            )
                        } else {
                            // Floating Rounded Input Capsule
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp, max = 104.dp),
                                shape = RoundedCornerShape(24.dp),
                                color = cardWhite,
                                border = BorderStroke(0.5.dp, Color(0xFFDCE7EE)),
                                shadowElevation = 2.dp
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    // Emoji button
                                    IconButton(
                                        onClick = { /* Emoji picker */ },
                                        enabled = canSendMessages,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.SentimentSatisfiedAlt,
                                            contentDescription = "Emoji",
                                            tint = if (canSendMessages) Color(0xFF8696A0) else Color(0xFFCBD5E1),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 4.dp, vertical = 4.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (uiState.inputText.isEmpty()) {
                                            Text(
                                                text = if (canSendMessages) "Message" else "Only admins can send messages",
                                                fontSize = 13.5.sp,
                                                color = Color(0xFF8696A0),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        val richVisualTransformation = remember(uiState.inputFormatSpans, uiState.inputMentions) {
                                            LithoqRichVisualTransformation(
                                                spans = uiState.inputFormatSpans,
                                                mentions = uiState.inputMentions
                                            )
                                        }
                                        BasicTextField(
                                            value = composerFieldValue,
                                            onValueChange = { nextValue ->
                                                val textChanged = nextValue.text != composerFieldValue.text
                                                val selectionChanged = nextValue.selection != composerFieldValue.selection
                                                composerFieldValue = nextValue
                                                if (textChanged) {
                                                    onInputTextChanged(nextValue.text, nextValue.selection.start)
                                                } else if (selectionChanged) {
                                                    onComposerSelectionChanged(
                                                        nextValue.selection.start,
                                                        nextValue.selection.end
                                                    )
                                                }
                                            },
                                            enabled = canSendMessages,
                                            textStyle = TextStyle(
                                                fontSize = 13.5.sp,
                                                color = textPrimary,
                                                lineHeight = 18.sp
                                            ),
                                            visualTransformation = richVisualTransformation,
                                            cursorBrush = SolidColor(primaryTeal),
                                            maxLines = 4,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    // Attachment paperclip button
                                    IconButton(
                                        onClick = onAttachClick,
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.AttachFile,
                                            contentDescription = "Attach",
                                            tint = Color(0xFF8696A0),
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }

                                    // Camera button (when idle) or subtle 1-tap Schedule icon (while composing)
                                    if (!isComposing) {
                                        IconButton(
                                            onClick = onGalleryOptionClick,
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CameraAlt,
                                                contentDescription = "Camera",
                                                tint = Color(0xFF8696A0),
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    } else if (canSendMessages && !uiState.isBlocked) {
                                        IconButton(
                                            onClick = onOpenScheduleComposer,
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Schedule,
                                                contentDescription = "Schedule message",
                                                tint = primaryTeal,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        // Compact Circular Action Button (Send, Locked-Voice Send, or Press/Tap Mic)
                        val showSendAction = isComposing || (uiState.isRecordingVoice && uiState.isRecordingLocked)
                        val micModifier = if (showSendAction) {
                            Modifier.size(44.dp)
                        } else {
                            Modifier
                                .size(if (uiState.isRecordingVoice) 50.dp else 44.dp)
                                .pointerInput(canSendMessages) {
                                    if (!canSendMessages) return@pointerInput
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val startX = down.position.x
                                        val startY = down.position.y
                                        val downTime = System.currentTimeMillis()
                                        if (ContextCompat.checkSelfPermission(
                                                localContext,
                                                Manifest.permission.RECORD_AUDIO
                                            ) != PackageManager.PERMISSION_GRANTED
                                        ) {
                                            onRequestAudioPermission()
                                            waitForUpOrCancellation()
                                            return@awaitEachGesture
                                        }
                                        val started = onStartVoiceRecording()
                                        if (!started) {
                                            waitForUpOrCancellation()
                                            return@awaitEachGesture
                                        }

                                        var handledByDrag = false
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            if (!change.pressed) {
                                                change.consume()
                                                val heldMs = System.currentTimeMillis() - downTime
                                                if (!handledByDrag) {
                                                    if (heldMs < 380L) {
                                                        onLockVoiceRecording()
                                                    } else {
                                                        onSendVoiceRecording()
                                                    }
                                                }
                                                break
                                            }
                                            val dx = change.position.x - startX
                                            val dy = change.position.y - startY
                                            if (dx < -130f) {
                                                handledByDrag = true
                                                onCancelVoiceRecording()
                                                break
                                            }
                                            if (dy < -95f) {
                                                handledByDrag = true
                                                onLockVoiceRecording()
                                                break
                                            }
                                        }
                                    }
                                }
                        }

                        val sendHaptics = LocalHapticFeedback.current
                        var isSendSchedulePopoverOpen by remember(uiState.peerId) { mutableStateOf(false) }
                        LaunchedEffect(isComposing, canSendMessages) {
                            if (!isComposing || !canSendMessages) {
                                isSendSchedulePopoverOpen = false
                            }
                        }

                        Box(contentAlignment = Alignment.BottomEnd) {
                            MaterialTheme(
                                shapes = MaterialTheme.shapes.copy(extraSmall = RoundedCornerShape(16.dp))
                            ) {
                                DropdownMenu(
                                    expanded = isSendSchedulePopoverOpen,
                                    onDismissRequest = { isSendSchedulePopoverOpen = false },
                                    offset = DpOffset(x = 0.dp, y = (-8).dp),
                                    modifier = Modifier.background(cardWhite)
                                ) {
                                    app.platform.client.ui.screens.settings.components.TrackPopupWindowFocusEffect()
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    text = "Schedule send",
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = primaryTeal
                                                )
                                                Text(
                                                    text = "Send once or repeat",
                                                    fontSize = 11.5.sp,
                                                    color = textSecondary
                                                )
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ScheduleSend,
                                                contentDescription = null,
                                                tint = primaryTeal,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        },
                                        onClick = {
                                            isSendSchedulePopoverOpen = false
                                            onOpenScheduleComposer()
                                        }
                                    )
                                    HorizontalDivider(thickness = 0.5.dp, color = borderLight)
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "Send now",
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = textPrimary
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.Send,
                                                contentDescription = null,
                                                tint = textPrimary,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        },
                                        onClick = {
                                            isSendSchedulePopoverOpen = false
                                            onSendMessage()
                                        }
                                    )
                                }
                            }

                            Surface(
                                shape = CircleShape,
                                color = if (uiState.isRecordingVoice && !uiState.isRecordingLocked) Color(0xFFDC2626) else primaryTeal,
                                shadowElevation = 2.dp,
                                modifier = micModifier
                            ) {
                                val buttonGestureModifier = when {
                                    isComposing && canSendMessages -> Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .combinedClickable(
                                            onClick = { onSendMessage() },
                                            onLongClick = {
                                                sendHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                isSendSchedulePopoverOpen = true
                                            }
                                        )
                                    uiState.isRecordingVoice && uiState.isRecordingLocked -> Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .clickable(onClick = onSendVoiceRecording)
                                    else -> Modifier.fillMaxSize()
                                }
                                Box(
                                    modifier = buttonGestureModifier,
                                    contentAlignment = Alignment.Center
                                ) {
                                    AnimatedContent(
                                        targetState = showSendAction,
                                        transitionSpec = {
                                            (fadeIn(tween(160)) + scaleIn(tween(160))) togetherWith (fadeOut(tween(160)) + scaleOut(tween(160)))
                                        },
                                        label = "MicSendMorph"
                                    ) { sending ->
                                        if (sending) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.Send,
                                                contentDescription = "Send",
                                                tint = Color.White,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.Mic,
                                                contentDescription = "Voice Note",
                                                tint = Color.White,
                                                modifier = Modifier.size(22.dp)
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
    },
        containerColor = Color.Transparent
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                contentPadding = PaddingValues(
                    top = 8.dp,
                    bottom = innerPadding.calculateBottomPadding() + 12.dp
                )
            ) {
                // Privacy Notice Pill
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = cardWhite.copy(alpha = 0.88f),
                            shadowElevation = 1.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = primaryTeal,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "End-to-end encrypted",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = textSecondary
                                )
                            }
                        }
                    }
                }

                // Chat Messages Bubbles or Clean Empty State
                if (uiState.messages.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 44.dp, bottom = 24.dp)
                                .padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Surface(
                                modifier = app.platform.client.ui.theme.lithoqMaxWidth(
                                    app.platform.client.ui.theme.LithoqMetrics.maxFormWidth
                                ),
                                shape = RoundedCornerShape(22.dp),
                                color = cardWhite.copy(alpha = 0.92f),
                                shadowElevation = 2.dp
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 26.dp, horizontal = 22.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFE6F4F8)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ChatBubbleOutline,
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Text(
                                        text = "No messages yet",
                                        fontSize = 15.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "Say hello to ${uiState.peerName.ifBlank { "start chatting" }}. Messages stay private between you.",
                                        fontSize = 12.5.sp,
                                        color = textSecondary,
                                        textAlign = TextAlign.Center,
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                        }
                    }
                } else {
                    itemsIndexed(
                        items = timelineEntries,
                        key = { _, entry -> entry.stableKey }
                    ) { index, entry ->
                        // Dynamic Calendar-Aware Date Separator Header (Today, Yesterday, or Date)
                        val showDateSeparator = index == 0 || !ChatDateFormatter.isSameDay(
                            timelineEntries[index - 1].anchorTimestampMillis,
                            entry.anchorTimestampMillis
                        )

                        if (showDateSeparator) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = cardWhite.copy(alpha = 0.88f),
                                    shadowElevation = 1.dp
                                ) {
                                    Text(
                                        text = ChatDateFormatter.formatDateSeparator(entry.anchorTimestampMillis),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF475569),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                        letterSpacing = 0.3.sp
                                    )
                                }
                            }
                        }

                        val currentQuery = if (uiState.isSearchActive) uiState.searchQuery else ""
                        when (entry) {
                            is TimelineRenderEntry.BlockedFoldCluster -> {
                                val isExpanded = expandedBlockedClusterKeys[entry.clusterKey] == true
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    if (!isExpanded) {
                                        BlockedClusterFoldPill(
                                            count = entry.messages.size,
                                            onExpandClick = {
                                                expandedBlockedClusterKeys[entry.clusterKey] = true
                                            }
                                        )
                                    } else {
                                        BlockedClusterExpandedHeader(
                                            count = entry.messages.size,
                                            onCollapseClick = {
                                                expandedBlockedClusterKeys.remove(entry.clusterKey)
                                            }
                                        )
                                        entry.messages.forEach { quarantinedMsg ->
                                            val isFocusedMatch = quarantinedMsg.id == uiState.focusedMessageId
                                            if (quarantinedMsg.messageType == "POLL" || PollWireCodec.isPollMessage(quarantinedMsg.text)) {
                                                PollMessageBubble(
                                                    message = quarantinedMsg,
                                                    summary = uiState.pollSummariesByMessageId[quarantinedMsg.id],
                                                    isGroup = uiState.isGroup,
                                                    searchQuery = currentQuery,
                                                    isSearchFocused = isFocusedMatch,
                                                    isBlockedSender = true,
                                                    hasReminder = uiState.activeReminderMessageIds.contains(quarantinedMsg.id),
                                                    onVoteOptionClick = onTogglePollVote,
                                                    onViewVotesClick = onOpenViewVotes,
                                                    onWhyNoteClick = onOpenVoteNote,
                                                    onSuggestOptionClick = onOpenSuggestPollOption,
                                                    onLongPress = onMessageLongPress,
                                                    onSenderClick = if (uiState.isGroup) {
                                                        { clickedMsg ->
                                                            resolveGroupBubbleSenderTarget(
                                                                message = clickedMsg,
                                                                groupMembers = uiState.groupMembers,
                                                                groupPeerId = uiState.peerId,
                                                                blockedIdentifiers = uiState.blockedGroupIdentifiers
                                                            )?.let { target ->
                                                                memberProfileTarget = target
                                                            }
                                                        }
                                                    } else null
                                                )
                                            } else {
                                                ReceivedMessageBubble(
                                                message = quarantinedMsg,
                                                cardWhite = cardWhite,
                                                textPrimary = textPrimary,
                                                textSecondary = textSecondary,
                                                borderLight = borderLight,
                                                isGroup = uiState.isGroup,
                                                accentColor = primaryTeal,
                                                downloadingTicketIds = uiState.downloadingTicketIds,
                                                mediaTransfers = uiState.mediaTransfers,
                                                playingMessageId = uiState.playingMessageId,
                                                isAudioPlaying = uiState.isAudioPlaying,
                                                audioPositionMs = uiState.audioPositionMs,
                                                audioDurationMs = uiState.audioDurationMs,
                                                audioPlaybackSpeed = uiState.audioPlaybackSpeed,
                                                searchQuery = currentQuery,
                                                isSearchFocused = isFocusedMatch,
                                                onMediaClick = onMediaClick,
                                                onCancelTransfer = onCancelTransfer,
                                                onResumeTransfer = onResumeTransfer,
                                                onTransferErrorClick = onTransferErrorClick,
                                                onAudioToggleClick = onAudioToggleClick,
                                                onAudioSeek = onAudioSeek,
                                                onAudioSpeedClick = onAudioSpeedClick,
                                                onLongPress = onMessageLongPress,
                                                onSenderClick = if (uiState.isGroup) {
                                                    { clickedMsg ->
                                                        resolveGroupBubbleSenderTarget(
                                                            message = clickedMsg,
                                                            groupMembers = uiState.groupMembers,
                                                            groupPeerId = uiState.peerId,
                                                            blockedIdentifiers = uiState.blockedGroupIdentifiers
                                                        )?.let { target ->
                                                            memberProfileTarget = target
                                                        }
                                                    }
                                                } else null,
                                                onLinkClick = { _, clickedUrl ->
                                                    pendingChatLinkUrl = clickedUrl
                                                },
                                                onMentionClick = onMentionClickedInBubble,
                                                viewerAccountId = viewerAccountId,
                                                viewerUsername = viewerUsername,
                                                viewerGroupRole = viewerGroupRole,
                                                isBlockedSender = true,
                                                isBlockedReplyTarget = quarantinedMsg.isReplyTargetBlocked,
                                                isBlockedReplyPeeked = peekedReplyMessageIds[quarantinedMsg.id] == true,
                                                onToggleBlockedReplyPeek = {
                                                    if (peekedReplyMessageIds[quarantinedMsg.id] == true) {
                                                        peekedReplyMessageIds.remove(quarantinedMsg.id)
                                                    } else {
                                                        peekedReplyMessageIds[quarantinedMsg.id] = true
                                                    }
                                                }
                                            )
                                            }
                                        }
                                    }
                                }
                            }

                            is TimelineRenderEntry.StandardMessage -> {
                                val message = entry.message
                                val isFocusedMatch = message.id == uiState.focusedMessageId
                                val hasReminder = uiState.activeReminderMessageIds.contains(message.id)
                                if (message.messageType == "SYSTEM") {
                                    SystemEventMessageBubble(
                                        message = message,
                                        cardWhite = cardWhite,
                                        textSecondary = textSecondary,
                                        borderLight = borderLight
                                    )
                                } else {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        if (message.messageType == "POLL" || PollWireCodec.isPollMessage(message.text)) {
                                            PollMessageBubble(
                                                message = message,
                                                summary = uiState.pollSummariesByMessageId[message.id],
                                                isGroup = uiState.isGroup,
                                                searchQuery = currentQuery,
                                                isSearchFocused = isFocusedMatch,
                                                isBlockedSender = entry.isBlockedSender,
                                                hasReminder = hasReminder,
                                                onVoteOptionClick = onTogglePollVote,
                                                onViewVotesClick = onOpenViewVotes,
                                                onWhyNoteClick = onOpenVoteNote,
                                                onSuggestOptionClick = onOpenSuggestPollOption,
                                                onLongPress = onMessageLongPress,
                                                onSenderClick = if (uiState.isGroup && !message.isFromMe) {
                                                    { clickedMsg ->
                                                        resolveGroupBubbleSenderTarget(
                                                            message = clickedMsg,
                                                            groupMembers = uiState.groupMembers,
                                                            groupPeerId = uiState.peerId,
                                                            blockedIdentifiers = uiState.blockedGroupIdentifiers
                                                        )?.let { target ->
                                                            memberProfileTarget = target
                                                        }
                                                    }
                                                } else null
                                            )
                                        } else if (message.isFromMe) {
                                            SentMessageBubble(
                                                message = message,
                                                tealGradient = tealGradient,
                                                downloadingTicketIds = uiState.downloadingTicketIds,
                                                mediaTransfers = uiState.mediaTransfers,
                                                playingMessageId = uiState.playingMessageId,
                                                isAudioPlaying = uiState.isAudioPlaying,
                                                audioPositionMs = uiState.audioPositionMs,
                                                audioDurationMs = uiState.audioDurationMs,
                                                audioPlaybackSpeed = uiState.audioPlaybackSpeed,
                                                searchQuery = currentQuery,
                                                isSearchFocused = isFocusedMatch,
                                                onMediaClick = onMediaClick,
                                                onCancelTransfer = onCancelTransfer,
                                                onResumeTransfer = onResumeTransfer,
                                                onTransferErrorClick = onTransferErrorClick,
                                                onAudioToggleClick = onAudioToggleClick,
                                                onAudioSeek = onAudioSeek,
                                                onAudioSpeedClick = onAudioSpeedClick,
                                                onLongPress = onMessageLongPress,
                                                onLinkClick = { _, clickedUrl ->
                                                    pendingChatLinkUrl = clickedUrl
                                                },
                                                onMentionClick = onMentionClickedInBubble,
                                                isGroup = uiState.isGroup,
                                                viewerAccountId = viewerAccountId,
                                                viewerUsername = viewerUsername,
                                                viewerGroupRole = viewerGroupRole,
                                                isBlockedReplyTarget = message.isReplyTargetBlocked,
                                                isBlockedReplyPeeked = peekedReplyMessageIds[message.id] == true,
                                                onToggleBlockedReplyPeek = {
                                                    if (peekedReplyMessageIds[message.id] == true) {
                                                        peekedReplyMessageIds.remove(message.id)
                                                    } else {
                                                        peekedReplyMessageIds[message.id] = true
                                                    }
                                                },
                                                hasReminder = hasReminder
                                            )
                                        } else {
                                            ReceivedMessageBubble(
                                                message = message,
                                                cardWhite = cardWhite,
                                                textPrimary = textPrimary,
                                                textSecondary = textSecondary,
                                                borderLight = borderLight,
                                                isGroup = uiState.isGroup,
                                                accentColor = primaryTeal,
                                                downloadingTicketIds = uiState.downloadingTicketIds,
                                                mediaTransfers = uiState.mediaTransfers,
                                                playingMessageId = uiState.playingMessageId,
                                                isAudioPlaying = uiState.isAudioPlaying,
                                                audioPositionMs = uiState.audioPositionMs,
                                                audioDurationMs = uiState.audioDurationMs,
                                                audioPlaybackSpeed = uiState.audioPlaybackSpeed,
                                                searchQuery = currentQuery,
                                                isSearchFocused = isFocusedMatch,
                                                onMediaClick = onMediaClick,
                                                onCancelTransfer = onCancelTransfer,
                                                onResumeTransfer = onResumeTransfer,
                                                onTransferErrorClick = onTransferErrorClick,
                                                onAudioToggleClick = onAudioToggleClick,
                                                onAudioSeek = onAudioSeek,
                                                onAudioSpeedClick = onAudioSpeedClick,
                                                onLongPress = onMessageLongPress,
                                                onSenderClick = if (uiState.isGroup) {
                                                    { clickedMsg ->
                                                        resolveGroupBubbleSenderTarget(
                                                            message = clickedMsg,
                                                            groupMembers = uiState.groupMembers,
                                                            groupPeerId = uiState.peerId,
                                                            blockedIdentifiers = uiState.blockedGroupIdentifiers
                                                        )?.let { target ->
                                                            memberProfileTarget = target
                                                        }
                                                    }
                                                } else null,
                                                onLinkClick = { _, clickedUrl ->
                                                    pendingChatLinkUrl = clickedUrl
                                                },
                                                onMentionClick = onMentionClickedInBubble,
                                                viewerAccountId = viewerAccountId,
                                                viewerUsername = viewerUsername,
                                                viewerGroupRole = viewerGroupRole,
                                                isBlockedSender = entry.isBlockedSender,
                                                isBlockedReplyTarget = message.isReplyTargetBlocked,
                                                isBlockedReplyPeeked = peekedReplyMessageIds[message.id] == true,
                                                onToggleBlockedReplyPeek = {
                                                    if (peekedReplyMessageIds[message.id] == true) {
                                                        peekedReplyMessageIds.remove(message.id)
                                                    } else {
                                                        peekedReplyMessageIds[message.id] = true
                                                    }
                                                },
                                                hasReminder = hasReminder
                                            )
                                        }

                                        val reminderSuggestion = remember(
                                            message.id,
                                            message.text,
                                            message.timestampMillis,
                                            message.expiresAt,
                                            message.messageType,
                                            uiState.isConfidential,
                                            message.isConfidential,
                                            uiState.isBlocked,
                                            hasReminder,
                                            uiState.dismissedReminderSuggestionIds
                                        ) {
                                            val nowMs = System.currentTimeMillis()
                                            val eligible = !uiState.isBlocked &&
                                                !uiState.isConfidential &&
                                                !message.isConfidential &&
                                                !hasReminder &&
                                                !uiState.dismissedReminderSuggestionIds.contains(message.id) &&
                                                message.messageType == "TEXT" &&
                                                (nowMs - message.timestampMillis) <= 48L * 3_600_000L
                                            if (!eligible) {
                                                null
                                            } else {
                                                ReminderRuleCalculator.suggestReminder(
                                                    messageText = LithoqRichTextCodec.plainText(message.text),
                                                    nowMs = nowMs,
                                                    expiresAtMs = message.expiresAt,
                                                    isConfidential = false,
                                                    isViewOnce = false
                                                )
                                            }
                                        }

                                        if (reminderSuggestion != null) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(top = 3.dp, bottom = 2.dp),
                                                horizontalArrangement = if (message.isFromMe) Arrangement.End else Arrangement.Start
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(999.dp),
                                                    color = Color(0xFFE6F4F8),
                                                    border = BorderStroke(0.6.dp, Color(0xFFBAE0EA))
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        modifier = Modifier.padding(start = 9.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                                                    ) {
                                                        Row(
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                            modifier = Modifier.clickable {
                                                                onOpenReminderSheet(message, reminderSuggestion)
                                                            }
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Default.Alarm,
                                                                contentDescription = null,
                                                                tint = primaryTeal,
                                                                modifier = Modifier.size(13.dp)
                                                            )
                                                            Text(
                                                                text = reminderSuggestion.chipLabel,
                                                                fontSize = 11.5.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                color = primaryTealDark
                                                            )
                                                        }
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Icon(
                                                            imageVector = Icons.Default.Close,
                                                            contentDescription = "Dismiss suggestion",
                                                            tint = textSecondary,
                                                            modifier = Modifier
                                                                .size(14.dp)
                                                                .clip(CircleShape)
                                                                .clickable { onDismissReminderSuggestion(message.id) }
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
                }
            }

            // Stacked Bottom-End Jump FABs: Unread @Mention Jump + Scroll to Bottom
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 12.dp, bottom = innerPadding.calculateBottomPadding() + 12.dp)
            ) {
                UnreadMentionJumpFab(
                    unreadMentionCount = if (uiState.isGroup) uiState.unreadMentionMessageIds.size else 0,
                    onClick = onConsumeNextUnreadMention,
                    primaryTeal = primaryTeal,
                    cardWhite = cardWhite
                )

                AnimatedVisibility(
                    visible = isScrolledUp,
                    enter = scaleIn() + fadeIn(),
                    exit = scaleOut() + fadeOut()
                ) {
                    Surface(
                        onClick = {
                            scope.launch {
                                listState.animateScrollToItem((timelineEntries.size + 1).coerceAtLeast(0))
                            }
                        },
                        shape = CircleShape,
                        color = cardWhite,
                        shadowElevation = 3.dp,
                        border = BorderStroke(0.5.dp, Color(0xFFE1EBF0)),
                        modifier = Modifier.size(38.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Scroll to bottom",
                                tint = Color(0xFF54656F),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
    }

    // WhatsApp-Grade Safety Number Bottom Sheet
    SafetyNumberBottomSheet(
        isOpen = uiState.isSafetyNumberModalOpen,
        uiState = uiState,
        onDismiss = onDismissSafetyNumber,
        onVerifyClick = onVerifySafetyNumber,
        onScanQrClick = onScanQrClick,
        onVerifyScannedCode = onVerifyScannedCode,
        cardWhite = cardWhite,
        bgCream = bgCream,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        primaryTeal = primaryTeal,
        borderLight = borderLight
    )

    // WhatsApp-Grade Attachment Modal Bottom Sheet
    AttachmentBottomSheet(
        isOpen = uiState.isAttachmentSheetOpen,
        onDismiss = onDismissAttachmentSheet,
        onDocumentClick = onDocumentOptionClick,
        onGalleryClick = onGalleryOptionClick,
        onCameraClick = onCameraOptionClick,
        onAudioClick = onAudioOptionClick,
        onPollClick = onOpenCreatePoll,
        isViewOnceEnabled = uiState.isViewOnceUploadEnabled,
        onViewOnceToggle = onViewOnceToggle,
        isStrictFlattenPdfEnabled = uiState.isStrictFlattenPdfEnabled,
        onStrictFlattenPdfToggle = onStrictFlattenPdfToggle,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        primaryTeal = primaryTeal
    )

    // Batch Multi-File Send Confirmation Sheet
    BatchMediaSendSheet(
        isOpen = uiState.isBatchSheetOpen && uiState.pendingBatchAttachments.isNotEmpty(),
        items = uiState.pendingBatchAttachments,
        isViewOnceEnabled = uiState.isViewOnceUploadEnabled,
        onViewOnceToggle = onViewOnceToggle,
        isStrictFlattenPdfEnabled = uiState.isStrictFlattenPdfEnabled,
        onStrictFlattenPdfToggle = onStrictFlattenPdfToggle,
        onRemoveItem = onRemoveBatchItem,
        onAddMorePhotos = onGalleryOptionClick,
        onAddMoreDocuments = onDocumentOptionClick,
        onDismiss = onClearBatch,
        onSendBatch = onConfirmSendBatch,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        primaryTeal = primaryTeal
    )

    // Group Information Modal (Right-to-Left Slide)
    if (uiState.isGroup) {
        val groupModalContext = androidx.compose.ui.platform.LocalContext.current
        val myAccountId = remember(groupModalContext) {
            SessionManager.getInstance(groupModalContext).getAccountId().orEmpty()
        }
        val myMember = uiState.groupMembers.firstOrNull {
            (myAccountId.isNotBlank() && it.id == myAccountId) || it.id == "self"
        }
        val isGroupAdminOrOwner = myMember == null ||
            myMember.role == GroupRole.OWNER ||
            myMember.role == GroupRole.ADMIN
        val canEditGroupIcon = isGroupAdminOrOwner ||
            uiState.groupPolicies.editSettingsRole == "ALL_MEMBERS" ||
            uiState.groupPolicies.editSettingsRole == "ALL"
        val canAddGroupMembers = isGroupAdminOrOwner ||
            uiState.groupPolicies.addMemberRole == "ALL"

        GroupInfoModal(
            isOpen = isGroupInfoOpen,
            onDismiss = { isGroupInfoOpen = false },
            groupName = uiState.peerName,
            groupInitials = uiState.peerInitials,
            groupAvatarLocalPath = uiState.peerAvatarUrl,
            members = uiState.groupMembers,
            isMuted = uiState.isMuted,
            isConfidential = uiState.isConfidential,
            onConfidentialClick = onOpenConfidentialInfo,
            canEditGroupAvatar = canEditGroupIcon,
            canManageMembers = isGroupAdminOrOwner,
            canAddMembers = canAddGroupMembers,
            onAddMemberClick = {
                onOpenAddGroupMemberPicker()
                isAddMemberPickerOpen = true
            },
            onUploadGroupAvatar = onUploadGroupAvatar,
            onRemoveGroupAvatar = onRemoveGroupAvatar,
            onRemoveMember = onRemoveGroupMember,
            onAvatarScrubError = onAvatarScrubError,
            onMemberProfileClick = { member ->
                if (member.id != "self") {
                    val normId = member.id.trim().lowercase()
                    val normHandle = member.username.trim().removePrefix("@").lowercase()
                    val memberBlocked = (normId.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normId)) ||
                        (normHandle.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normHandle))
                    memberProfileTarget = PeerProfileNavTarget(
                        peerId = member.id,
                        displayName = member.name,
                        username = member.username,
                        isBlocked = memberBlocked
                    )
                }
            },
            blockedIdentifiers = uiState.blockedGroupIdentifiers,
            onOpenMediaLinks = {
                isMediaLinksOpen = true
            },
            onOpenGroupNotifications = {
                isChatNotificationsOpen = true
            },
            onOpenGroupSettings = {
                isGroupSettingsOpen = true
            },
            onLeaveGroupClick = {
                isGroupInfoOpen = false
                onLeaveGroupConfirmed()
            }
        )

        // Dedicated Group Settings Screen (Right-to-Left Slide over Group Info)
        app.platform.client.ui.screens.chat.settings.GroupSettingsScreen(
            isOpen = isGroupSettingsOpen,
            onDismiss = { isGroupSettingsOpen = false },
            groupName = uiState.peerName,
            groupInitials = uiState.peerInitials,
            groupAvatarLocalPath = uiState.peerAvatarUrl,
            members = uiState.groupMembers,
            policies = uiState.groupPolicies,
            canManageConfidential = canManageConfidential,
            notificationSummaryText = if (uiState.isMuted) "Muted" else "Active",
            onOpenNotifications = { isChatNotificationsOpen = true },
            onUpdatePolicies = onUpdateGroupPolicies,
            onSaveAdmins = onSaveGroupAdmins
        )

        // Add Member Picker (Reuses cardless ContactListScreen over Group Info)
        ContactListScreen(
            isOpen = isAddMemberPickerOpen,
            onDismiss = { isAddMemberPickerOpen = false },
            onNextClick = { selected ->
                isAddMemberPickerOpen = false
                onAddGroupMembers(selected)
            },
            contacts = uiState.eligibleGroupAddCandidates,
            blockedIdentifiers = uiState.blockedGroupIdentifiers,
            titleText = "Add members",
            emptyMessage = "All your contacts are already in this group, or add peers from the Contacts tab."
        )
    }

    // Message Actions Bottom Sheet Modal (Style 3 - No Emoji Picker)
    MessageFunctionModal(
        isOpen = uiState.isMessageActionsOpen,
        message = uiState.selectedMessageForActions,
        isConfidentialChat = uiState.isConfidential,
        hasReminder = uiState.selectedMessageForActions?.id?.let {
            uiState.activeReminderMessageIds.contains(it)
        } == true,
        onDismiss = onDismissMessageActions,
        onReply = onReplyMessage,
        onForward = onForwardMessage,
        onCopy = onCopyMessage,
        onStarToggle = onToggleStar,
        onPinToggle = onTogglePin,
        onInfo = onOpenMessageInfo,
        onDeleteClick = { msg -> messagePendingDelete = msg },
        onRemindClick = { msg -> onOpenReminderSheet(msg, null) },
        primaryTeal = primaryTeal,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        textSecondary = textSecondary
    )

    val isDemoChatSession = remember(uiState.peerId, context) {
        val sm = SessionManager.getInstance(context)
        uiState.peerId.startsWith("demo_") ||
            sm.getAccountId() == "TEST-8842-DEM9" ||
            sm.getAccessToken()?.startsWith("test_") == true
    }
    SavedRemindersScreen(
        isOpen = uiState.isSavedRemindersOpen,
        conversationIdFilter = uiState.peerId,
        overrideItems = if (isDemoChatSession) uiState.demoSavedReminderItems else null,
        onOverrideEdit = if (isDemoChatSession) {
            { item ->
                uiState.messages.firstOrNull { it.id == item.messageId }?.let { msg ->
                    onOpenReminderSheet(msg, null)
                }
            }
        } else null,
        onOverrideDelete = if (isDemoChatSession) {
            { item -> onDeleteDemoReminder(item.messageId) }
        } else null,
        onClose = onCloseSavedReminders,
        onJumpToMessage = { item ->
            onCloseSavedReminders()
            onJumpToMessageById(item.messageId)
        },
        onRemindersMutated = onRefreshReminders,
        primaryTeal = primaryTeal,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        borderLight = borderLight
    )

    SetReminderBottomSheet(
        target = uiState.reminderSheetTarget,
        onDismiss = onDismissReminderSheet,
        onSaveReminder = onSaveReminder,
        onDeleteReminder = onDeleteReminder,
        primaryTeal = primaryTeal,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        textSecondary = textSecondary
    )

    SavedScheduledMessagesScreen(
        isOpen = uiState.isSavedScheduledOpen,
        conversationIdFilter = uiState.peerId,
        overrideItems = if (isDemoChatSession) uiState.demoSavedScheduledItems else null,
        onOverrideEdit = if (isDemoChatSession) onSaveDemoSchedule else null,
        onOverridePause = if (isDemoChatSession) { item -> onPauseDemoSchedule(item.scheduleId) } else null,
        onOverrideResume = if (isDemoChatSession) { item -> onResumeDemoSchedule(item.scheduleId) } else null,
        onOverrideSkipNext = if (isDemoChatSession) { item -> onSkipDemoSchedule(item.scheduleId) } else null,
        onOverrideDelete = if (isDemoChatSession) { item -> onDeleteDemoSchedule(item.scheduleId) } else null,
        onCreateNew = if (canSendMessages && !uiState.isBlocked) {
            { onOpenScheduleComposer() }
        } else null,
        onClose = onCloseSavedScheduledMessages,
        onSchedulesMutated = onRefreshScheduledSummary,
        primaryTeal = primaryTeal,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        borderLight = borderLight
    )

    ScheduleMessageBottomSheet(
        target = uiState.scheduleSheetTarget,
        onDismiss = onDismissScheduleSheet,
        onSaveSchedule = onSaveScheduledMessage,
        onDeleteSchedule = onDeleteScheduledMessage,
        primaryTeal = primaryTeal,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        textSecondary = textSecondary
    )

    // Delete Message Confirmation Dialog
    DeleteMessageConfirmationDialog(
        isOpen = messagePendingDelete != null,
        message = messagePendingDelete,
        onDismiss = { messagePendingDelete = null },
        onDeleteForMe = { msg ->
            onDeleteMessage(msg, false)
            messagePendingDelete = null
        },
        onDeleteForEveryone = { msg ->
            onDeleteMessage(msg, true)
            messagePendingDelete = null
        }
    )

    // Message Info Dialog
    MessageInfoDialog(
        isOpen = uiState.infoMessage != null,
        message = uiState.infoMessage,
        onDismiss = onCloseMessageInfo
    )

    // Message Forwarding Screen (Opens on Forward action with collapsible search and standalone Send FAB)
    ChatMessageForwardScreen(
        isOpen = uiState.forwardingMessage != null,
        message = uiState.forwardingMessage,
        chats = uiState.availableChatsForForward,
        onDismiss = onCancelForward,
        onForwardConfirmed = onConfirmForward,
        primaryTeal = primaryTeal,
        bgCream = bgCream,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        borderLight = borderLight
    )

    // Starred Messages Screen (Connected to SQLCipher Database)
    StarMessageInfoScreen(
        isOpen = uiState.isStarredMessagesOpen,
        starredMessages = uiState.starredMessages,
        onClose = onCloseStarredMessages,
        onUnstarMessage = onUnstarMessage,
        onJumpToMessage = onJumpToMessage,
        primaryTeal = primaryTeal,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        borderLight = borderLight
    )

    // Real Seamless Peer User Profile Screen (1-to-1 chat header / overflow entry)
    UserProfileOverlay(
        isOpen = uiState.isContactInfoOpen && !uiState.isGroup,
        peerId = uiState.peerId,
        initialDisplayName = uiState.peerName,
        initialUsername = uiState.peerUsername,
        initialIsBlocked = uiState.isBlocked,
        externalIsConfidential = uiState.isConfidential,
        onClose = onCloseContactInfo,
        onMessageClick = { _, _, _ -> onCloseContactInfo() },
        onAudioCallClick = { peerId, name ->
            if (uiState.isBlocked) {
                android.widget.Toast.makeText(context, "Unblock $name to start a call.", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                startEncryptedCall(name, peerId.ifBlank { uiState.peerId }, false)
            }
        },
        onVideoCallClick = { peerId, name ->
            if (uiState.isBlocked) {
                android.widget.Toast.makeText(context, "Unblock $name to start a video call.", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                startEncryptedCall(name, peerId.ifBlank { uiState.peerId }, true)
            }
        },
        onBlockStateChanged = { peerId, nowBlocked ->
            onSyncBlockStateFromProfile(peerId, nowBlocked)
        },
        onMuteStateChanged = { _, muted -> onUpdateChatMuted(muted) },
        onDisappearingTimerChanged = { _, seconds -> onSelectDisappearingDuration(seconds) },
        onConfidentialChanged = { _, enabled -> onToggleConfidentialMode(enabled) },
        onJumpToChatMessage = { _, msgId, _, _ ->
            onCloseContactInfo()
            onJumpToMessageById(msgId)
        }
    )

    // Group Member Profile Overlay opened from GroupInfoModal
    val selectedMemberProfile = memberProfileTarget
    val selectedMemberIsBlocked = selectedMemberProfile?.let { target ->
        val normId = target.peerId.trim().lowercase()
        val normHandle = target.username.trim().removePrefix("@").lowercase()
        target.isBlocked ||
            (normId.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normId)) ||
            (normHandle.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normHandle))
    } ?: false
    UserProfileOverlay(
        isOpen = selectedMemberProfile != null,
        peerId = selectedMemberProfile?.peerId.orEmpty(),
        initialDisplayName = selectedMemberProfile?.displayName.orEmpty(),
        initialUsername = selectedMemberProfile?.username.orEmpty(),
        initialIsBlocked = selectedMemberIsBlocked,
        onClose = { memberProfileTarget = null },
        onMessageClick = { peerId, displayName, username ->
            memberProfileTarget = null
            isGroupInfoOpen = false
            onOpenPeerChatFromProfile?.invoke(peerId, displayName, username)
        },
        onAudioCallClick = { peerId, name ->
            if (selectedMemberIsBlocked) {
                android.widget.Toast.makeText(context, "Unblock $name to start a call.", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                startEncryptedCall(name, peerId, false)
            }
        },
        onVideoCallClick = { peerId, name ->
            if (selectedMemberIsBlocked) {
                android.widget.Toast.makeText(context, "Unblock $name to start a video call.", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                startEncryptedCall(name, peerId, true)
            }
        },
        onBlockStateChanged = { peerId, nowBlocked ->
            onSyncBlockStateFromProfile(peerId, nowBlocked)
        }
    )

    // Bottom-to-Up Block / Unblock confirmation sheet from 3-dot overflow menu
    SettingsBottomSheet(
        isOpen = showOverflowBlockConfirm && !uiState.isGroup,
        onDismiss = { showOverflowBlockConfirm = false },
        title = if (uiState.isBlocked) "Unblock ${uiState.peerName}?" else "Block ${uiState.peerName}?",
        subtitle = uiState.peerUsername,
        icon = if (uiState.isBlocked) Icons.Default.CheckCircle else Icons.Default.Block,
        iconTint = if (uiState.isBlocked) primaryTeal else Color(0xFFDC2626),
        iconBgColor = if (uiState.isBlocked) Color(0xFFE6F4F8) else Color(0xFFFEF2F2),
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { showOverflowBlockConfirm = false },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Cancel", color = textPrimary, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        showOverflowBlockConfirm = false
                        onToggleBlockUser()
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (uiState.isBlocked) primaryTeal else Color(0xFFDC2626)
                    )
                ) {
                    Text(
                        text = if (uiState.isBlocked) "Unblock" else "Block",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    ) {
        Text(
            text = if (uiState.isBlocked) {
                "Messages and calls from ${uiState.peerName} will be delivered again once unblocked."
            } else {
                "Blocked contacts cannot send you messages or start encrypted calls with you. Their profile photo is hidden on this device, and they will not be notified."
            },
            color = textSecondary,
            fontSize = 13.5.sp,
            lineHeight = 20.sp
        )
    }

    // WhatsApp Disappearing Messages Duration Modal
    DisappearingMessagesModal(
        isOpen = uiState.isDisappearingModalOpen,
        currentSeconds = uiState.disappearingSeconds,
        onDismiss = onCloseDisappearingModal,
        onSelectDuration = onSelectDisappearingDuration,
        primaryTeal = primaryTeal,
        cardWhite = cardWhite,
        textPrimary = textPrimary,
        textSecondary = textSecondary,
        borderLight = borderLight
    )

    MediaLinkScreen(
        isOpen = isMediaLinksOpen,
        conversationId = uiState.peerId,
        title = uiState.peerName,
        subtitle = "Media, links, and docs",
        liveScopedMessages = uiState.messages,
        blockedIdentifiers = if (uiState.isGroup) uiState.blockedGroupIdentifiers else emptySet(),
        downloadingTicketIds = uiState.downloadingTicketIds,
        mediaTransfers = uiState.mediaTransfers,
        isConfidentialChat = uiState.isConfidential,
        viewerWatermarkLabel = viewerWatermarkLabel,
        onClose = { isMediaLinksOpen = false },
        onJumpToMessage = { _, targetMsgId ->
            isMediaLinksOpen = false
            isGroupInfoOpen = false
            onJumpToMessageById(targetMsgId)
        },
        onOpenMediaInLightbox = { filteredMedia, idx ->
            filteredMedia.getOrNull(idx)?.let { onOpenMediaByDescriptor(it.text) }
        },
        onOpenDocumentMessage = { docMsg ->
            if (uiState.isConfidential || docMsg.isConfidential) {
                onMediaClick(docMsg.text)
            } else {
                onSaveOrOpenMedia(docMsg.text)
            }
        },
        onPlayAudioMessage = { audioMsg ->
            onAudioToggleClick(audioMsg.id, audioMsg.text)
        },
        onToggleStarMedia = onToggleStar,
        onForwardMedia = onForwardMessage
    )

    ExternalLinkWarningSheet(
        pendingUrl = pendingChatLinkUrl,
        chatName = uiState.peerName,
        onDismiss = { pendingChatLinkUrl = null }
    )

    // Fullscreen In-App Protected Media & Document Viewer / Lightbox
    val mediaItems = remember(uiState.activeSingleViewerMessage, uiState.messages, uiState.conversationMediaMessages) {
        val single = uiState.activeSingleViewerMessage
        if (single != null) {
            listOf(single)
        } else {
            val liveMedia = uiState.messages.filter {
                (it.text.startsWith("[MEDIA:") || it.messageType == "MEDIA") &&
                    !SovereignChunkCrypto.isViewOnceDescriptor(it.text)
            }
            liveMedia.ifEmpty {
                uiState.conversationMediaMessages.filterNot {
                    SovereignChunkCrypto.isViewOnceDescriptor(it.text)
                }
            }
        }
    }
    MediaLightBoxViewer(
        isOpen = uiState.isMediaLightboxOpen,
        mediaList = mediaItems,
        initialIndex = if (uiState.activeSingleViewerMessage != null) 0 else uiState.lightboxMediaIndex,
        downloadingTicketIds = uiState.downloadingTicketIds,
        mediaTransfers = uiState.mediaTransfers,
        viewOnceLocalFilePath = uiState.viewOnceLocalFilePath,
        isConfidentialChat = uiState.isConfidential,
        viewerWatermarkLabel = viewerWatermarkLabel,
        onClose = onCloseMediaLightbox,
        onToggleStar = onToggleStar,
        onForward = onForwardMessage,
        onSaveToDownloads = { msg ->
            onSaveOrOpenMedia(msg.text)
        },
        onOpenExternalDocument = { msg ->
            onSaveOrOpenMedia(msg.text)
        },
        onViewOnceContentReady = onViewOnceContentReady,
        onDownloadMedia = { msg ->
            onDownloadMedia(msg.text)
        },
        onCancelTransfer = onCancelTransfer,
        onResumeTransfer = onResumeTransfer,
        primaryTeal = primaryTeal
    )

    // Bottom-to-Up Complete File & Media Error Dialog
    val sheetContext = androidx.compose.ui.platform.LocalContext.current
    FileTransferErrorBottomSheet(
        error = uiState.activeFileError,
        onDismiss = onDismissFileError,
        onPrimaryAction = { err ->
            onDismissFileError()
            when (err.reason) {
                FileTransferFailureReason.FILE_TOO_LARGE,
                FileTransferFailureReason.EMPTY_OR_UNREADABLE,
                FileTransferFailureReason.UNSUPPORTED_OR_CORRUPT_MEDIA -> {
                    if (!err.fileName.contains("icon", ignoreCase = true)) {
                        onAttachClick()
                    }
                }
                FileTransferFailureReason.CHAT_RESTRICTED_OR_MIC_DENIED -> {
                    if (err.isVoiceRecordingError) {
                        onRequestAudioPermission()
                    }
                }
                FileTransferFailureReason.NO_VIEWER_APP -> {
                    if (!uiState.isConfidential) {
                        val path = err.localFilePath
                        if (!path.isNullOrBlank()) {
                            ChatFileHelper.shareDecryptedFile(sheetContext, File(path), err.mimeType)
                        }
                    }
                }
                FileTransferFailureReason.FILE_EXPIRED_OR_CONSUMED -> Unit
                FileTransferFailureReason.CONNECTION_LOST_OR_TIMEOUT,
                FileTransferFailureReason.PRIVATE_ROUTE_UNAVAILABLE,
                FileTransferFailureReason.SERVER_BUSY_OR_RATE_LIMITED,
                FileTransferFailureReason.SESSION_EXPIRED_OR_DELIVERY_FAILED,
                FileTransferFailureReason.DEVICE_STORAGE_FULL,
                FileTransferFailureReason.SAFETY_CHECK_FAILED,
                FileTransferFailureReason.UNKNOWN_TRANSFER_ERROR -> {
                    when {
                        err.transferKey != null -> onResumeTransfer(err.transferKey)
                        !err.rawDescriptor.isNullOrBlank() -> onDownloadMedia(err.rawDescriptor)
                    }
                }
            }
        },
        onSecondaryAction = { err ->
            onDismissFileError()
            if (err.transferKey != null && err.secondaryActionLabel == "Remove Failed Message") {
                onRemoveFailedUpload(err.transferKey)
            }
        }
    )

    // Dedicated Right-to-Left Chat Notifications Screen (Mute + Snapchat Hide Message Content)
    MessageMuteNotificationsScreen(
        isOpen = isChatNotificationsOpen,
        conversationId = uiState.peerId,
        chatName = uiState.peerName,
        chatSubtitle = uiState.peerUsername,
        isGroup = uiState.isGroup,
        onClose = { isChatNotificationsOpen = false },
        onMuteStateChanged = onUpdateChatMuted
    )

    val tappedMember = uiState.tappedMentionMember
    val tappedMemberIsBlocked = tappedMember?.let { m ->
        val normId = m.id.trim().lowercase()
        val normHandle = m.username.trim().removePrefix("@").lowercase()
        (normId.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normId)) ||
            (normHandle.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normHandle))
    } ?: false
    TappedMentionMemberSheet(
        member = tappedMember,
        viewerAccountId = viewerAccountId,
        isBlocked = tappedMemberIsBlocked,
        onDismiss = onDismissTappedMentionMember,
        onOpenProfile = { selected ->
            val normId = selected.id.trim().lowercase()
            val normHandle = selected.username.trim().removePrefix("@").lowercase()
            val blocked = (normId.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normId)) ||
                (normHandle.isNotBlank() && uiState.blockedGroupIdentifiers.contains(normHandle))
            memberProfileTarget = PeerProfileNavTarget(
                peerId = selected.id,
                displayName = selected.name,
                username = selected.username,
                isBlocked = blocked
            )
        },
        primaryTeal = primaryTeal,
        textPrimary = textPrimary,
        textSecondary = textSecondary
    )

    ConfidentialChatInfoSheet(
        isOpen = uiState.isConfidentialInfoOpen,
        isConfidential = uiState.isConfidential,
        isGroup = uiState.isGroup,
        canToggle = canManageConfidential,
        onTurnOnRequested = { onToggleConfidentialMode(true) },
        onTurnOffRequested = { showTurnOffConfidentialConfirm = true },
        onDismiss = onDismissConfidentialInfo
    )

    TurnOffConfidentialConfirmationSheet(
        isOpen = showTurnOffConfidentialConfirm,
        onConfirmTurnOff = { onToggleConfidentialMode(false) },
        onDismiss = { showTurnOffConfidentialConfirm = false }
    )

    val activeVotesSummary = uiState.activeViewVotesPollId?.let { pid ->
        uiState.pollSummariesByMessageId.values.firstOrNull { it.poll.pollId == pid }
    }
    ViewVotesBottomSheet(
        summary = activeVotesSummary,
        isMessagePinned = activeVotesSummary?.poll?.messageId == uiState.pinnedMessage?.id,
        onDismiss = onDismissViewVotes,
        onClosePollNow = onClosePollNow,
        onPinWinner = onPinWinningPollDecision,
        onSetReminder = onScheduleReminderForPollWinner
    )

    val activeNoteSummary = uiState.activeVoteNotePollId?.let { pid ->
        uiState.pollSummariesByMessageId.values.firstOrNull { it.poll.pollId == pid }
    }
    VoteNoteBottomSheet(
        pollId = uiState.activeVoteNotePollId,
        initialNote = activeNoteSummary?.viewerNote.orEmpty(),
        onDismiss = onDismissVoteNote,
        onSaveNote = onSaveVoteNote
    )

    val activeSuggestSummary = uiState.activeSuggestOptionPollId?.let { pid ->
        uiState.pollSummariesByMessageId.values.firstOrNull { it.poll.pollId == pid }
    }
    SuggestOptionBottomSheet(
        pollId = uiState.activeSuggestOptionPollId,
        currentOptionCount = activeSuggestSummary?.options?.size ?: PollLimits.MIN_OPTIONS,
        onDismiss = onDismissSuggestPollOption,
        onSubmitOption = onSubmitSuggestedPollOption
    )

    CreatePollScreen(
        createState = uiState.createPollState,
        isGroup = uiState.isGroup,
        groupMemberCount = uiState.groupMembers.size,
        onHandleBack = onHandleCreatePollBack,
        onSelectMode = onSelectCreatePollMode,
        onJumpStep = onJumpCreatePollStep,
        onUpdateQuestion = onUpdateCreatePollQuestion,
        onUpdateChoiceCap = onUpdateCreatePollChoiceCap,
        onAddOption = onAddCreatePollOption,
        onRemoveOption = onRemoveCreatePollOption,
        onUpdateOptionText = onUpdateCreatePollOptionText,
        onUpdateDraft = onUpdateCreatePollDraft,
        onCreatePollClick = onCreateAndStagePoll,
        onSendPollClick = onSendStagedPoll
    )

    val isConfidentialAccessibilityBlocked = uiState.isConfidential && accessibilityAudit.hasUntrustedServices
    if (uiState.isConfidential && (isExternalDisplayActive || isConfidentialAccessibilityBlocked)) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0F172A)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Confidential chat hidden",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = when {
                        isExternalDisplayActive && isConfidentialAccessibilityBlocked ->
                            "Disconnect screen casting and disable non-system Accessibility service (${accessibilityAudit.primaryAppLabel}) to view this chat."
                        isConfidentialAccessibilityBlocked ->
                            "Disable non-system screen-reading Accessibility service (${accessibilityAudit.primaryAppLabel}) to view this chat."
                        else ->
                            "Disconnect screen casting or external displays to view this chat."
                    },
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 13.5.sp,
                    textAlign = TextAlign.Center
                )
                if (isConfidentialAccessibilityBlocked) {
                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = { AccessibilitySpywareGuard.openAccessibilitySettings(context) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                    ) {
                        Text("Open Accessibility Settings", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

/**
 * Pinned Message Header Banner displayed directly beneath the TopAppBar.
 */
private sealed interface TimelineRenderEntry {
    val stableKey: String
    val anchorTimestampMillis: Long

    data class StandardMessage(
        val message: ChatMessage,
        val isBlockedSender: Boolean
    ) : TimelineRenderEntry {
        override val stableKey: String = "msg_${message.id}"
        override val anchorTimestampMillis: Long = message.timestampMillis
    }

    data class BlockedFoldCluster(
        val clusterKey: String,
        val messages: List<ChatMessage>,
        override val anchorTimestampMillis: Long
    ) : TimelineRenderEntry {
        override val stableKey: String = "blocked_cluster_$clusterKey"
    }
}

private fun isMessageFromBlockedMember(
    message: ChatMessage,
    blockedIdentifiers: Set<String>
): Boolean {
    if (message.isFromMe || message.messageType == "SYSTEM" || blockedIdentifiers.isEmpty()) return false
    val cleanId = message.senderAccountId.trim().lowercase()
    val cleanHandle = message.senderUsername.trim().removePrefix("@").lowercase()
    val nameHandle = message.senderName.trim().removePrefix("@").lowercase()
    return (cleanId.isNotBlank() && blockedIdentifiers.contains(cleanId)) ||
        (cleanHandle.isNotBlank() && blockedIdentifiers.contains(cleanHandle)) ||
        (nameHandle.isNotBlank() && message.senderName.trim().startsWith("@") && blockedIdentifiers.contains(nameHandle))
}

private fun buildBlockedAwareTimeline(
    messages: List<ChatMessage>,
    isGroup: Boolean,
    blockedIdentifiers: Set<String>,
    mode: BlockedGroupMessageMode
): List<TimelineRenderEntry> {
    if (!isGroup || blockedIdentifiers.isEmpty()) {
        return messages.map { TimelineRenderEntry.StandardMessage(it, isBlockedSender = false) }
    }
    val entries = mutableListOf<TimelineRenderEntry>()
    val clusterBuffer = mutableListOf<ChatMessage>()

    fun flushCluster() {
        if (clusterBuffer.isNotEmpty()) {
            val first = clusterBuffer.first()
            entries.add(
                TimelineRenderEntry.BlockedFoldCluster(
                    clusterKey = first.id,
                    messages = clusterBuffer.toList(),
                    anchorTimestampMillis = first.timestampMillis
                )
            )
            clusterBuffer.clear()
        }
    }

    for (msg in messages) {
        val blocked = isMessageFromBlockedMember(msg, blockedIdentifiers)
        if (!blocked) {
            flushCluster()
            entries.add(TimelineRenderEntry.StandardMessage(msg, isBlockedSender = false))
        } else if (mode == BlockedGroupMessageMode.ALWAYS_HIGHLIGHT_RED) {
            flushCluster()
            entries.add(TimelineRenderEntry.StandardMessage(msg, isBlockedSender = true))
        } else {
            val prevInCluster = clusterBuffer.lastOrNull()
            if (prevInCluster != null && !ChatDateFormatter.isSameDay(prevInCluster.timestampMillis, msg.timestampMillis)) {
                flushCluster()
            }
            clusterBuffer.add(msg)
        }
    }
    flushCluster()
    return entries
}

@Composable
private fun BlockedClusterFoldPill(
    count: Int,
    onExpandClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            onClick = onExpandClick,
            shape = RoundedCornerShape(999.dp),
            color = Color(0xFFFEF2F2),
            border = BorderStroke(1.dp, Color(0xFFFECACA)),
            shadowElevation = 0.5.dp
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = "Blocked member messages",
                    tint = Color(0xFFDC2626),
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = if (count == 1) "1 message from a blocked member" else "$count messages from a blocked member",
                    fontSize = 11.5.sp,
                    color = Color(0xFF991B1B),
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "•",
                    fontSize = 11.5.sp,
                    color = Color(0xFFFCA5A5)
                )
                Text(
                    text = "Show",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFDC2626)
                )
            }
        }
    }
}

@Composable
private fun BlockedClusterExpandedHeader(
    count: Int,
    onCollapseClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            onClick = onCollapseClick,
            shape = RoundedCornerShape(999.dp),
            color = Color(0xFFFEF2F2),
            border = BorderStroke(0.8.dp, Color(0xFFFECACA))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.5.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = "Quarantined",
                    tint = Color(0xFFDC2626),
                    modifier = Modifier.size(11.dp)
                )
                Text(
                    text = "Showing $count quarantined",
                    fontSize = 10.5.sp,
                    color = Color(0xFF991B1B),
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "•",
                    fontSize = 10.5.sp,
                    color = Color(0xFFFCA5A5)
                )
                Text(
                    text = "Hide",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFDC2626)
                )
            }
        }
    }
}

private fun resolveGroupBubbleSenderTarget(
    message: ChatMessage,
    groupMembers: List<GroupMemberItem>,
    groupPeerId: String,
    blockedIdentifiers: Set<String> = emptySet()
): PeerProfileNavTarget? {
    if (message.isFromMe || message.messageType == "SYSTEM") return null
    val rawHandle = message.senderUsername.ifBlank { message.senderName }.trim()
    val normalizedHandleKey = rawHandle.removePrefix("@").lowercase()
    val cleanMsgId = message.senderAccountId.trim()

    val matchedMember = groupMembers.firstOrNull { member ->
        (cleanMsgId.isNotBlank() && member.id.equals(cleanMsgId, ignoreCase = true)) ||
            (normalizedHandleKey.isNotBlank() &&
                member.username.removePrefix("@").equals(normalizedHandleKey, ignoreCase = true)) ||
            (!message.senderDisplayName.isNullOrBlank() &&
                member.name.equals(message.senderDisplayName, ignoreCase = true)) ||
            member.name.equals(message.senderName.removePrefix("@"), ignoreCase = true)
    }

    val resolvedPeerId = when {
        cleanMsgId.isNotBlank() && !cleanMsgId.startsWith("group_") && cleanMsgId != groupPeerId -> cleanMsgId
        matchedMember != null && matchedMember.id != "self" -> matchedMember.id
        normalizedHandleKey.isNotBlank() -> normalizedHandleKey
        else -> return null
    }
    if (resolvedPeerId == "self") return null

    val resolvedDisplayName = message.senderDisplayName?.takeIf { it.isNotBlank() }
        ?: matchedMember?.name?.takeIf { it.isNotBlank() }
        ?: message.senderName.removePrefix("@").ifBlank { resolvedPeerId }

    val handleCandidate = message.senderUsername.takeIf { it.isNotBlank() }
        ?: matchedMember?.username?.takeIf { it.isNotBlank() }
        ?: message.senderName.takeIf { it.startsWith("@") }
        ?: "@${normalizedHandleKey.ifBlank { resolvedPeerId.lowercase() }}"
    val resolvedUsername = if (handleCandidate.startsWith("@")) handleCandidate else "@$handleCandidate"

    val normResolvedId = resolvedPeerId.trim().lowercase()
    val normResolvedHandle = resolvedUsername.trim().removePrefix("@").lowercase()
    val resolvedBlocked = blockedIdentifiers.isNotEmpty() &&
        (blockedIdentifiers.contains(normResolvedId) || blockedIdentifiers.contains(normResolvedHandle))

    return PeerProfileNavTarget(
        peerId = resolvedPeerId,
        displayName = resolvedDisplayName,
        username = resolvedUsername,
        isBlocked = resolvedBlocked
    )
}

@Composable
fun PinnedMessageBanner(
    pinnedMessage: ChatMessage,
    onUnpinClick: () -> Unit,
    primaryTeal: Color,
    textPrimary: Color,
    cardWhite: Color,
    borderLight: Color,
    isBlockedSender: Boolean = false
) {
    var peekBlockedPin by remember(pinnedMessage.id, isBlockedSender) { mutableStateOf(false) }
    val bannerBg = if (isBlockedSender) Color(0xFFFEF2F2) else cardWhite
    val bannerBorder = if (isBlockedSender) BorderStroke(0.8.dp, Color(0xFFFECACA)) else BorderStroke(0.5.dp, borderLight)
    val accentTint = if (isBlockedSender) Color(0xFFDC2626) else primaryTeal

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isBlockedSender) Modifier.clickable { peekBlockedPin = !peekBlockedPin } else Modifier),
        color = bannerBg,
        shadowElevation = 1.dp,
        border = bannerBorder
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isBlockedSender) Icons.Default.Block else Icons.Default.PushPin,
                contentDescription = if (isBlockedSender) "Blocked pinned message" else "Pinned",
                tint = accentTint,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        isBlockedSender && peekBlockedPin -> "Pinned • Blocked member (Tap to hide)"
                        isBlockedSender -> "Pinned Message"
                        else -> "Pinned Message"
                    },
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentTint
                )
                val snippetContext = androidx.compose.ui.platform.LocalContext.current
                val snippet = ChatFileHelper.formatMediaSnippet(
                    context = snippetContext,
                    rawText = pinnedMessage.text,
                    isFromMe = pinnedMessage.isFromMe
                )
                Text(
                    text = if (isBlockedSender && !peekBlockedPin) {
                        "Pinned message from blocked member • Tap to peek"
                    } else {
                        snippet
                    },
                    fontSize = 12.sp,
                    color = if (isBlockedSender && !peekBlockedPin) Color(0xFF991B1B) else textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onUnpinClick,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Unpin",
                    tint = Color(0xFF64748B),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * Displays Key Transparency Gossip split-view alerts, unverified Trust Reset warnings,
 * or verified ML-DSA-44 master-key re-key continuity confirmations.
 */
@Composable
fun TrustAndGossipBanner(
    title: String,
    message: String,
    severityIsCriticalRed: Boolean?,
    onActionClick: () -> Unit,
    onDismissClick: (() -> Unit)?
) {
    val bgColor = when (severityIsCriticalRed) {
        true -> Color(0xFFFEF2F2)
        false -> Color(0xFFFFFBEB)
        null -> Color(0xFFF0FDF4)
    }
    val borderColor = when (severityIsCriticalRed) {
        true -> Color(0xFFFECACA)
        false -> Color(0xFFFDE68A)
        null -> Color(0xFFBBF7D0)
    }
    val accentColor = when (severityIsCriticalRed) {
        true -> Color(0xFFDC2626)
        false -> Color(0xFFD97706)
        null -> Color(0xFF059669)
    }
    val icon = when (severityIsCriticalRed) {
        true, false -> Icons.Default.Warning
        null -> Icons.Default.VerifiedUser
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onActionClick() },
        color = bgColor,
        border = BorderStroke(0.6.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = accentColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor
                )
                Text(
                    text = message,
                    fontSize = 11.5.sp,
                    color = Color(0xFF1E293B),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onDismissClick != null) {
                IconButton(
                    onClick = onDismissClick,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss",
                        tint = Color(0xFF64748B),
                        modifier = Modifier.size(16.dp)
                    )
                }
            } else {
                Text(
                    text = "Inspect",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
    }
}

/**
 * Quoted Reply Preview Bar shown directly above the input composer when replying to a message.
 */
@Composable
fun QuotedReplyPreviewBar(
    replyingMessage: ChatMessage,
    onCancelReply: () -> Unit,
    primaryTeal: Color,
    cardWhite: Color,
    textPrimary: Color,
    textSecondary: Color,
    borderLight: Color
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = cardWhite,
        border = BorderStroke(0.5.dp, Color(0xFFDCE7EE)),
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(44.dp)
                    .background(primaryTeal)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp)
            ) {
                Text(
                    text = "Replying to ${if (replyingMessage.isFromMe) "You" else replyingMessage.senderName}",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = primaryTeal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val replyContext = androidx.compose.ui.platform.LocalContext.current
                val snippet = ChatFileHelper.formatMediaSnippet(
                    context = replyContext,
                    rawText = replyingMessage.text,
                    isFromMe = replyingMessage.isFromMe
                )
                Text(
                    text = snippet,
                    fontSize = 12.sp,
                    color = textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onCancelReply,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cancel reply",
                    tint = Color(0xFF64748B),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

/**
 * System event badge message rendered centered in chat (e.g. member joins, group creation).
 */
@Composable
fun SystemEventMessageBubble(
    message: ChatMessage,
    cardWhite: Color,
    textSecondary: Color,
    borderLight: Color
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = CircleShape,
            color = cardWhite.copy(alpha = 0.88f),
            shadowElevation = 1.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Groups,
                    contentDescription = null,
                    tint = Color(0xFF1E758C),
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = message.text,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = textSecondary,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun VoiceRecordingComposerBar(
    durationMs: Long,
    amplitude: Float,
    isLocked: Boolean,
    onCancelClick: () -> Unit,
    onLockClick: () -> Unit,
    primaryTeal: Color,
    cardWhite: Color,
    textPrimary: Color,
    textSecondary: Color,
    modifier: Modifier = Modifier
) {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val timerText = String.format(java.util.Locale.US, "%d:%02d", totalSec / 60L, totalSec % 60L)
    val clampedAmp = amplitude.coerceIn(0.08f, 1.0f)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(26.dp),
        color = cardWhite,
        shadowElevation = 1.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFDC2626))
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = timerText,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = textPrimary
            )
            Spacer(modifier = Modifier.width(10.dp))

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(22.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                for (i in 0 until 14) {
                    val wave = ((i % 4) + 1) / 4f * clampedAmp
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height((5 + 16 * wave).dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(primaryTeal.copy(alpha = 0.72f))
                    )
                }
            }

            Spacer(modifier = Modifier.width(8.dp))
            if (isLocked) {
                Surface(
                    onClick = onCancelClick,
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFFFEE2E2)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Cancel voice note",
                            tint = Color(0xFFDC2626),
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Cancel",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFDC2626)
                        )
                    }
                }
            } else {
                Text(
                    text = "← Slide • ↑ Lock",
                    fontSize = 11.5.sp,
                    color = textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { onLockClick() }
                )
            }
        }
    }
}

