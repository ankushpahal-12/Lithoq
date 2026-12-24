package app.platform.client.ui.screens.components

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.crypto.prekey.PrekeyReplenishmentManager
import app.platform.client.core.crypto.vault.BackupStoragePreferences
import app.platform.client.core.network.api.ChatBackupStatusResponse
import app.platform.client.core.network.api.PeerProfileResponse
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.notifications.ChatNotificationSettingsManager
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.network.NetworkModule
import app.platform.client.core.session.ClientSessionState
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.ChatBackupConsentRequiredException
import app.platform.client.repository.ChatBackupDriveAccountMismatchException
import app.platform.client.repository.ChatBackupLocalFileRequiredException
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.repository.ChatBackupWebDavCredentialsRequiredException
import app.platform.client.repository.backup.GoogleDriveAuthManager
import app.platform.client.repository.ContactRepository
import app.platform.client.repository.KeyTransparencyRepository
import app.platform.client.repository.MessageRepository
import app.platform.client.repository.PeerLookupResult
import app.platform.client.ui.navigation.LithoqTab
import app.platform.client.ui.screens.chat.ChatItem
import app.platform.client.ui.screens.chat.DemoTestChatData
import app.platform.client.ui.screens.chat.components.ContactEntry
import app.platform.client.ui.screens.profile.PeerProfileNavTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * UI State for the Main Screen and all associated modal dialogs.
 */
data class MainUiState(
    val selectedTab: LithoqTab = LithoqTab.CHATS,
    val chats: List<ChatItem> = emptyList(),
    val contacts: List<ContactEntry> = emptyList(),
    val isDiscoveringContacts: Boolean = false,
    val contactsSearchQuery: String = "",
    val isContactsSearching: Boolean = false,
    val contactsLookupResult: PeerProfileResponse? = null,
    val contactsLookupError: String? = null,
    val contactDiscoveryMessage: String? = null,
    val activeChat: ChatItem? = null,
    val pendingFocusedMessageId: String? = null,
    val selectedChatForActions: ChatItem? = null,
    val chatNotificationsTarget: ChatItem? = null,
    val activeUserProfileTarget: PeerProfileNavTarget? = null,
    val isSearchModalOpen: Boolean = false,
    val isNewChatSheetOpen: Boolean = false,
    val newChatLookupQuery: String = "",
    val isNewChatSearching: Boolean = false,
    val newChatLookupResult: PeerProfileResponse? = null,
    val newChatLookupError: String? = null,
    val safetyNumberTargetChat: ChatItem? = null,
    val reactivatedBannerMessage: String? = null,
    val pendingChatRestoreStatus: ChatBackupStatusResponse? = null,
    val showChatDecryptDialog: Boolean = false,
    val chatDecryptPinInput: String = "",
    val isDecryptingChats: Boolean = false,
    val chatDecryptError: String? = null,
    val pendingChatDriveConsentIntent: PendingIntent? = null,
    val pendingChatLocalRestorePicker: Boolean = false,
    val showChatDriveAccountMismatchSwitch: Boolean = false,
    val showChatWebDavInputs: Boolean = false,
    val chatWebDavUrlInput: String = "",
    val chatWebDavUsernameInput: String = "",
    val chatWebDavPasswordInput: String = "",
    // Private @username / QR Chat PIN Gate & QR Scanner
    val pendingPinGatePeer: PeerProfileResponse? = null,
    val pendingPinGateQrToken: String? = null,
    val isVerifyingPeerPin: Boolean = false,
    val peerPinError: String? = null,
    val peerPinAttemptsRemaining: Int? = null,
    val peerPinCooldownSeconds: Long = 0L,
    val showQrScannerSheet: Boolean = false,
    val isResolvingScannedQr: Boolean = false,
    val qrScannerError: String? = null
)

class MainViewModel(
    private val messageRepository: MessageRepository = MessageRepository(),
    private val contactRepository: ContactRepository = ContactRepository(),
    private val keyTransparencyRepository: KeyTransparencyRepository = KeyTransparencyRepository(),
    private val chatBackupRepository: ChatBackupRepository = ChatBackupRepository()
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var isObservingRealtime = false
    private var newChatLookupJob: Job? = null
    private var contactsLookupJob: Job? = null

    init {
        viewModelScope.launch {
            PushNotificationCoordinator.conversationReadEvents.collect { convId ->
                _uiState.update { state ->
                    state.copy(
                        chats = state.chats.map {
                            if (it.id == convId) it.copy(unreadCount = 0, unreadMentionCount = 0) else it
                        }
                    )
                }
            }
        }
        viewModelScope.launch {
            PushNotificationCoordinator.conversationMuteChangedEvents.collect { (convId, muted) ->
                updateChatMuteState(convId, muted)
            }
        }
    }

    private fun isUiTestSession(context: Context): Boolean {
        val sm = SessionManager.getInstance(context)
        val accountId = sm.getAccountId()
        val token = sm.getAccessToken()
        return accountId == "TEST-8842-DEM9" || (token != null && token.startsWith("test_"))
    }

    fun loadConversations(context: Context) {
        viewModelScope.launch {
            try {
                if (isUiTestSession(context)) {
                    _uiState.update { state ->
                        state.copy(
                            chats = if (state.chats.isEmpty()) DemoTestChatData.demoChats else state.chats,
                            contacts = if (state.contacts.isEmpty()) DemoTestChatData.demoContacts else state.contacts
                        )
                    }
                    return@launch
                }
                val sessionManager = SessionManager.getInstance(context)
                if (sessionManager.currentClientState(context) != ClientSessionState.ACTIVE) {
                    return@launch
                }

                // Offline-tolerant first paint: immediately load local SQLCipher chats & contacts even in airplane mode
                val dbChats = messageRepository.getConversations(context)
                val dbContacts = contactRepository.getLocalContacts(context)
                _uiState.update { it.copy(chats = dbChats, contacts = dbContacts) }

                if (sessionManager.consumeReactivatedNotice()) {
                    _uiState.update {
                        it.copy(
                            reactivatedBannerMessage = "Welcome back! Your deactivated account was automatically reactivated and is now visible again."
                        )
                    }
                }

                // Silent network catchup only when online; queued sends & /refresh wait until connectivity returns
                if (!NetworkModule.isOnline(context)) {
                    return@launch
                }

                syncOnlineConversationState(context, dbChats)
            } catch (_: Exception) {}
        }
    }

    fun syncWhenNetworkRestored(context: Context) {
        viewModelScope.launch {
            try {
                if (isUiTestSession(context)) return@launch
                val sessionManager = SessionManager.getInstance(context)
                if (sessionManager.currentClientState(context) != ClientSessionState.ACTIVE) {
                    return@launch
                }
                if (!NetworkModule.isOnline(context)) return@launch
                val dbChats = messageRepository.getConversations(context)
                syncOnlineConversationState(context, dbChats)
            } catch (_: Exception) {}
        }
    }

    private suspend fun syncOnlineConversationState(
        context: Context,
        initialDbChats: List<ChatItem>
    ) {
        val sessionManager = SessionManager.getInstance(context)
        messageRepository.flushQueuedOfflineMessages(context)
        val batchSyncMessages = messageRepository.executeBatchSync(context)
        if (batchSyncMessages.isNotEmpty()) {
            val refreshedChats = messageRepository.getConversations(context)
            _uiState.update { it.copy(chats = refreshedChats) }
        }
        startObservingRealtime(context)
        PushNotificationCoordinator.initializeAndSync(context)
        PrekeyReplenishmentManager.initialize(context)

        val accessToken = sessionManager.getAccessToken()
        if (sessionManager.isLoggedIn() && !accessToken.isNullOrBlank() && !accessToken.startsWith("test_")) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    keyTransparencyRepository.runSilentBackgroundAudits(context, force = true)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
                try {
                    AccountRepository().verifySimBindingWithServer(context)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
                try {
                    if (initialDbChats.any { !it.isGroup && it.id.startsWith("peer_", ignoreCase = true) }) {
                        var healedAny = false
                        for (legacyChat in initialDbChats) {
                            if (!legacyChat.isGroup && legacyChat.id.startsWith("peer_", ignoreCase = true)) {
                                val (healedConvId, _) = messageRepository.healLegacyPeerConversation(
                                    context = context,
                                    conversationId = legacyChat.id,
                                    peerAccountId = legacyChat.id
                                )
                                if (healedConvId != legacyChat.id) {
                                    healedAny = true
                                }
                            }
                        }
                        if (healedAny) {
                            val refreshedChats = messageRepository.getConversations(context)
                            _uiState.update { it.copy(chats = refreshedChats) }
                        }
                    }
                } catch (_: Exception) {}
                try {
                    if (initialDbChats.isEmpty() && !chatBackupRepository.isZeroFrictionCustodyArmed(context)) {
                        val statusRes = chatBackupRepository.getChatBackupStatus(context)
                        if (statusRes is NetworkResult.Success &&
                            statusRes.data.configured &&
                            !statusRes.data.shredded
                        ) {
                            _uiState.update { it.copy(pendingChatRestoreStatus = statusRes.data) }
                        }
                    } else if (initialDbChats.isNotEmpty() && chatBackupRepository.isZeroFrictionCustodyArmed(context)) {
                        chatBackupRepository.silentZeroFrictionBackupSync(context)
                    }
                } catch (_: Exception) {}
            }
        }
    }

    fun startObservingRealtime(context: Context) {
        if (isObservingRealtime) return
        isObservingRealtime = true
        messageRepository.startRealtimeSocket(context)
        viewModelScope.launch {
            try {
                messageRepository.observeRealtimeMessages(context).collect {
                    val updatedChats = messageRepository.getConversations(context)
                    _uiState.update { state -> state.copy(chats = updatedChats) }
                }
            } catch (_: Exception) {}
        }
    }

    fun discoverContacts(context: Context, candidateNumbers: List<String> = emptyList()) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDiscoveringContacts = true,
                    contactDiscoveryMessage = null
                )
            }
            try {
                if (isUiTestSession(context)) {
                    _uiState.update {
                        it.copy(
                            contacts = if (it.contacts.isEmpty()) DemoTestChatData.demoContacts else it.contacts,
                            isDiscoveringContacts = false
                        )
                    }
                    return@launch
                }
                val numbers = if (candidateNumbers.isNotEmpty()) {
                    candidateNumbers
                } else {
                    contactRepository.readDeviceContactsIfPermitted(context)
                }
                if (numbers.isEmpty()) {
                    _uiState.update {
                        it.copy(
                            isDiscoveringContacts = false,
                            contactDiscoveryMessage = "No phone numbers found in device contacts. You can still find people by @username above."
                        )
                    }
                    return@launch
                }
                val result = contactRepository.syncContactsWithServer(context, numbers)
                if (result.isSuccess) {
                    val discoveredCount = result.getOrNull()?.size ?: 0
                    val updatedContacts = contactRepository.getLocalContacts(context)
                    _uiState.update {
                        it.copy(
                            contacts = updatedContacts,
                            isDiscoveringContacts = false,
                            contactDiscoveryMessage = if (discoveredCount > 0) {
                                "$discoveredCount sovereign contact${if (discoveredCount == 1) "" else "s"} synced."
                            } else {
                                "No matching Lithoq contacts found in your address book."
                            }
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isDiscoveringContacts = false,
                            contactDiscoveryMessage = result.exceptionOrNull()?.message ?: "Contact discovery failed."
                        )
                    }
                }
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        isDiscoveringContacts = false,
                        contactDiscoveryMessage = "Contact discovery failed."
                    )
                }
            }
        }
    }

    fun handleContactsPermissionDenied() {
        _uiState.update {
            it.copy(
                isDiscoveringContacts = false,
                contactDiscoveryMessage = "Contacts permission was denied. Enable it in Settings or find peers by @username above."
            )
        }
    }

    fun clearContactDiscoveryMessage() {
        _uiState.update { it.copy(contactDiscoveryMessage = null) }
    }

    // Tab Navigation
    fun selectTab(tab: LithoqTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    // Active Chat Conversation
    fun openChat(chat: ChatItem) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id == chat.id) it.copy(unreadCount = 0, unreadMentionCount = 0) else it
                },
                activeChat = chat,
                pendingFocusedMessageId = null
            )
        }
    }

    fun openChatById(context: Context, conversationId: String) {
        val targetId = conversationId.trim()
        if (targetId.isBlank()) return
        val existing = _uiState.value.chats.firstOrNull { it.id == targetId }
        if (existing != null) {
            openChat(existing)
            SovereignNotificationChannels.cancelChatNotification(context, targetId)
            return
        }
        viewModelScope.launch {
            try {
                val loaded = messageRepository.getConversations(context)
                val matched = loaded.firstOrNull { it.id == targetId }
                _uiState.update { state ->
                    state.copy(
                        chats = if (loaded.isNotEmpty()) loaded else state.chats,
                        activeChat = matched ?: state.activeChat,
                        pendingFocusedMessageId = null
                    )
                }
                SovereignNotificationChannels.cancelChatNotification(context, targetId)
            } catch (_: Exception) {}
        }
    }

    fun openChatAtMessage(context: Context, conversationId: String, messageId: String) {
        val targetId = conversationId.trim()
        val targetMsgId = messageId.trim().takeIf { it.isNotBlank() }
        if (targetId.isBlank()) return
        val existing = _uiState.value.chats.firstOrNull { it.id == targetId }
        if (existing != null) {
            _uiState.update { state ->
                state.copy(
                    chats = state.chats.map {
                        if (it.id == existing.id) it.copy(unreadCount = 0, unreadMentionCount = 0) else it
                    },
                    activeChat = existing,
                    isSearchModalOpen = false,
                    activeUserProfileTarget = null,
                    pendingFocusedMessageId = targetMsgId
                )
            }
            SovereignNotificationChannels.cancelChatNotification(context, targetId)
            return
        }
        viewModelScope.launch {
            try {
                val loaded = messageRepository.getConversations(context)
                val matched = loaded.firstOrNull { it.id == targetId }
                _uiState.update { state ->
                    state.copy(
                        chats = if (loaded.isNotEmpty()) loaded else state.chats,
                        activeChat = matched ?: state.activeChat,
                        isSearchModalOpen = false,
                        activeUserProfileTarget = null,
                        pendingFocusedMessageId = if (matched != null) targetMsgId else state.pendingFocusedMessageId
                    )
                }
                SovereignNotificationChannels.cancelChatNotification(context, targetId)
            } catch (_: Exception) {}
        }
    }

    fun consumePendingFocusedMessage() {
        _uiState.update { it.copy(pendingFocusedMessageId = null) }
    }

    fun closeChat(context: Context? = null) {
        _uiState.update { it.copy(activeChat = null, pendingFocusedMessageId = null) }
        if (context != null && !isUiTestSession(context)) {
            viewModelScope.launch {
                runCatching {
                    val refreshed = messageRepository.getConversations(context)
                    _uiState.update { it.copy(chats = refreshed) }
                }
            }
        }
    }

    fun onGroupLeft(context: Context? = null, groupId: String) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.filterNot { it.id == groupId },
                activeChat = null,
                pendingFocusedMessageId = null
            )
        }
        if (context != null && !isUiTestSession(context)) {
            viewModelScope.launch {
                runCatching {
                    val refreshed = messageRepository.getConversations(context)
                    _uiState.update { it.copy(chats = refreshed) }
                }
            }
        }
    }

    // Quick Actions Modal
    fun openActions(chat: ChatItem) {
        _uiState.update { it.copy(selectedChatForActions = chat) }
    }

    fun closeActions() {
        _uiState.update { it.copy(selectedChatForActions = null) }
    }

    fun openChatNotificationsScreen(chat: ChatItem) {
        _uiState.update {
            it.copy(
                selectedChatForActions = null,
                chatNotificationsTarget = chat
            )
        }
    }

    fun closeChatNotificationsScreen() {
        _uiState.update { it.copy(chatNotificationsTarget = null) }
    }

    fun openPeerProfile(
        peerId: String,
        displayName: String = "",
        username: String = "",
        isBlocked: Boolean = false
    ) {
        if (peerId.isBlank()) return
        val existingChat = _uiState.value.chats.firstOrNull {
            it.id.equals(peerId, ignoreCase = true)
        }
        _uiState.update {
            it.copy(
                selectedChatForActions = null,
                activeUserProfileTarget = PeerProfileNavTarget(
                    peerId = peerId,
                    displayName = displayName.ifBlank { existingChat?.name.orEmpty() },
                    username = username.ifBlank { existingChat?.username.orEmpty() },
                    isBlocked = existingChat?.isBlocked ?: isBlocked
                )
            )
        }
    }

    fun openPeerProfileFromChat(chat: ChatItem) {
        if (chat.isGroup) return
        openPeerProfile(
            peerId = chat.id,
            displayName = chat.name,
            username = chat.username,
            isBlocked = chat.isBlocked
        )
    }

    fun closePeerProfile() {
        _uiState.update { it.copy(activeUserProfileTarget = null) }
    }

    fun syncPeerBlockState(peerId: String, isBlocked: Boolean, context: Context? = null) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id.equals(peerId, ignoreCase = true)) {
                        it.copy(isBlocked = isBlocked)
                    } else {
                        it
                    }
                },
                activeChat = state.activeChat?.let {
                    if (it.id.equals(peerId, ignoreCase = true)) it.copy(isBlocked = isBlocked) else it
                },
                activeUserProfileTarget = state.activeUserProfileTarget?.let {
                    if (it.peerId.equals(peerId, ignoreCase = true)) it.copy(isBlocked = isBlocked) else it
                }
            )
        }
        if (context != null && !isUiTestSession(context)) {
            viewModelScope.launch {
                runCatching {
                    val refreshedChats = messageRepository.getConversations(context)
                    _uiState.update { it.copy(chats = refreshedChats) }
                }
            }
        }
    }

    fun toggleBlockChatFromActions(chat: ChatItem, context: Context) {
        if (chat.isGroup) return
        val nextBlocked = !chat.isBlocked
        _uiState.update { it.copy(selectedChatForActions = null) }
        if (isUiTestSession(context)) {
            syncPeerBlockState(chat.id, nextBlocked, context = null)
            return
        }
        viewModelScope.launch {
            val ok = if (nextBlocked) {
                messageRepository.blockUser(context, chat.id, chat.name, chat.username)
            } else {
                messageRepository.unblockUser(context, chat.id, chat.username)
            }
            if (ok) {
                syncPeerBlockState(chat.id, nextBlocked, context)
            }
        }
    }

    fun openOrStartPeerChat(
        context: Context,
        peerId: String,
        displayName: String,
        username: String
    ) {
        val cleanId = peerId.trim()
        if (cleanId.isBlank()) return
        val cleanHandle = username.trim().removePrefix("@")
        val existing = _uiState.value.chats.firstOrNull {
            !it.isGroup && (
                it.id.equals(cleanId, ignoreCase = true) ||
                    (cleanHandle.isNotBlank() && it.username.removePrefix("@").equals(cleanHandle, ignoreCase = true))
                )
        }
        if (existing != null && !existing.id.startsWith("peer_", ignoreCase = true)) {
            _uiState.update {
                it.copy(
                    activeUserProfileTarget = null,
                    activeChat = existing
                )
            }
            return
        }
        if (cleanId.startsWith("peer_", ignoreCase = true) && !isUiTestSession(context)) {
            val lookupCandidate = cleanHandle.ifBlank { cleanId.removePrefix("peer_") }
            viewModelScope.launch {
                when (val res = contactRepository.resolvePeerProfile(context, lookupCandidate)) {
                    is PeerLookupResult.Found -> {
                        if (existing != null) {
                            messageRepository.healLegacyPeerConversation(context, existing.id, existing.id)
                        }
                        startVerifiedPeerChat(context, res.profile)
                    }
                    else -> {
                        val refreshed = messageRepository.getConversations(context)
                        _uiState.update { it.copy(chats = refreshed, activeUserProfileTarget = null) }
                    }
                }
            }
            return
        }
        val effectiveName = displayName.ifBlank { cleanHandle.ifBlank { cleanId } }
        val handle = username.trim().let { u ->
            when {
                u.startsWith("@") -> u
                u.isNotBlank() -> "@$u"
                else -> "@${cleanId.lowercase()}"
            }
        }
        val initials = computeInitials(effectiveName, cleanId)
        val newPeer = ChatItem(
            id = cleanId,
            name = effectiveName,
            username = handle,
            initials = initials,
            isGroup = false,
            lastMessage = "",
            time = "Now"
        )
        _uiState.update { it.copy(activeUserProfileTarget = null) }
        addNewChatPeer(newPeer, context)
        if (!isUiTestSession(context) && !cleanId.startsWith("group_")) {
            viewModelScope.launch {
                runCatching {
                    contactRepository.saveManualPeerContact(
                        context,
                        PeerProfileResponse(
                            accountId = cleanId,
                            username = handle.removePrefix("@"),
                            displayName = effectiveName,
                            status = "ACTIVE"
                        )
                    )
                    val refreshedContacts = contactRepository.getLocalContacts(context)
                    _uiState.update { it.copy(contacts = refreshedContacts) }
                }
            }
        }
    }

    fun updateChatMuteState(conversationId: String, isMuted: Boolean) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id == conversationId) it.copy(isMuted = isMuted) else it
                },
                activeChat = state.activeChat?.let {
                    if (it.id == conversationId) it.copy(isMuted = isMuted) else it
                },
                chatNotificationsTarget = state.chatNotificationsTarget?.let {
                    if (it.id == conversationId) it.copy(isMuted = isMuted) else it
                }
            )
        }
    }

    fun updateChatConfidentialState(conversationId: String, isConfidential: Boolean) {
        if (conversationId.isBlank()) return
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id.equals(conversationId, ignoreCase = true)) {
                        it.copy(isConfidential = isConfidential)
                    } else {
                        it
                    }
                },
                activeChat = state.activeChat?.let {
                    if (it.id.equals(conversationId, ignoreCase = true)) {
                        it.copy(isConfidential = isConfidential)
                    } else {
                        it
                    }
                }
            )
        }
    }

    fun toggleConfidentialFromProfile(context: Context, peerId: String, enabled: Boolean) {
        if (peerId.isBlank()) return
        updateChatConfidentialState(peerId, enabled)
        if (isUiTestSession(context)) return
        viewModelScope.launch {
            runCatching {
                messageRepository.updateConfidentialMode(context, peerId, enabled)
                val refreshed = messageRepository.getConversations(context)
                _uiState.update { it.copy(chats = refreshed) }
            }
        }
    }

    // Pin / Unpin (Max 5 Guard)
    fun togglePin(chat: ChatItem): Boolean {
        val currentPinned = _uiState.value.chats.count { it.isPinned }
        if (!chat.isPinned && currentPinned >= 5) {
            return false // Max limit reached
        }
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id == chat.id) it.copy(isPinned = !it.isPinned) else it
                },
                selectedChatForActions = null
            )
        }
        return true
    }

    // Mute / Unmute
    fun toggleMute(chat: ChatItem) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id == chat.id) it.copy(isMuted = !it.isMuted) else it
                },
                selectedChatForActions = null
            )
        }
    }

    // Mark as Read / Unread
    fun toggleRead(chat: ChatItem) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id == chat.id) {
                        it.copy(
                            unreadCount = if (it.unreadCount > 0) 0 else 1,
                            unreadMentionCount = if (it.unreadCount > 0) 0 else it.unreadMentionCount
                        )
                    } else {
                        it
                    }
                },
                selectedChatForActions = null
            )
        }
    }

    // Delete & Zeroize Chat
    fun deleteChat(chat: ChatItem, context: Context? = null) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.filter { it.id != chat.id },
                selectedChatForActions = null
            )
        }
        if (context != null && !isUiTestSession(context)) {
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    messageRepository.clearConversationMessages(context, chat.id, deleteConversation = true)
                } catch (_: Exception) {}
            }
        }
    }

    // Safety Number Verification Sheet
    fun openSafetyNumber(chat: ChatItem) {
        _uiState.update { it.copy(selectedChatForActions = null, safetyNumberTargetChat = chat) }
    }

    fun confirmSafetyNumber(chat: ChatItem) {
        _uiState.update { state ->
            state.copy(
                chats = state.chats.map {
                    if (it.id == chat.id) it.copy(isVerified = true) else it
                },
                safetyNumberTargetChat = null
            )
        }
    }

    fun closeSafetyNumber() {
        _uiState.update { it.copy(safetyNumberTargetChat = null) }
    }

    // Search Modal
    fun openSearch() {
        _uiState.update { it.copy(isSearchModalOpen = true) }
    }

    fun closeSearch() {
        _uiState.update { it.copy(isSearchModalOpen = false) }
    }

    // New Chat Sheet & Canonical Peer Lookup
    fun openNewChat() {
        newChatLookupJob?.cancel()
        _uiState.update {
            it.copy(
                isNewChatSheetOpen = true,
                newChatLookupQuery = "",
                isNewChatSearching = false,
                newChatLookupResult = null,
                newChatLookupError = null
            )
        }
    }

    fun closeNewChat() {
        newChatLookupJob?.cancel()
        _uiState.update {
            it.copy(
                isNewChatSheetOpen = false,
                newChatLookupQuery = "",
                isNewChatSearching = false,
                newChatLookupResult = null,
                newChatLookupError = null
            )
        }
    }

    fun onNewChatQueryChanged(context: Context, query: String) {
        launchNewChatLookup(context, query, debounceMs = 320L)
    }

    fun triggerImmediateNewChatLookup(context: Context) {
        val currentQuery = _uiState.value.newChatLookupQuery
        if (currentQuery.trim().removePrefix("@").isNotBlank()) {
            launchNewChatLookup(context, currentQuery, debounceMs = 0L)
        }
    }

    private fun launchNewChatLookup(context: Context, query: String, debounceMs: Long) {
        newChatLookupJob?.cancel()
        val trimmed = query.trim()
        val bare = trimmed.removePrefix("@").trim()
        val hasSearchableQuery = bare.length >= 2 || (debounceMs == 0L && bare.isNotBlank())
        _uiState.update {
            it.copy(
                newChatLookupQuery = query,
                newChatLookupError = null,
                newChatLookupResult = if (hasSearchableQuery) it.newChatLookupResult else null,
                isNewChatSearching = hasSearchableQuery
            )
        }
        if (!hasSearchableQuery) return

        newChatLookupJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val result = performPeerLookup(context, trimmed)
            if (_uiState.value.newChatLookupQuery.trim() != trimmed) return@launch
            val (found, error) = unwrapPeerLookupResult(result)
            _uiState.update {
                it.copy(
                    isNewChatSearching = false,
                    newChatLookupResult = found,
                    newChatLookupError = error
                )
            }
        }
    }

    fun startVerifiedPeerChat(context: Context, profile: PeerProfileResponse) {
        if (!profile.isAuthorized || profile.accountId.isBlank()) {
            openPeerPinGate(profile, qrToken = null)
            return
        }
        val canonicalId = profile.accountId.trim().uppercase()
        if (canonicalId.isBlank()) return
        val handle = profile.username.trim().let {
            if (it.startsWith("@")) it else "@$it"
        }
        val displayName = profile.displayName.trim().ifBlank { handle.removePrefix("@") }
        val initials = computeInitials(displayName, canonicalId)

        newChatLookupJob?.cancel()
        val existingCanonical = _uiState.value.chats.firstOrNull {
            !it.isGroup && it.id.equals(canonicalId, ignoreCase = true)
        }
        val existingLegacy = if (existingCanonical == null) {
            _uiState.value.chats.firstOrNull {
                !it.isGroup && it.username.removePrefix("@").equals(handle.removePrefix("@"), ignoreCase = true)
            }
        } else null

        if (existingCanonical != null) {
            _uiState.update { state ->
                state.copy(
                    isNewChatSheetOpen = false,
                    newChatLookupQuery = "",
                    isNewChatSearching = false,
                    newChatLookupResult = null,
                    newChatLookupError = null,
                    activeUserProfileTarget = null,
                    activeChat = existingCanonical
                )
            }
        } else {
            val newPeer = ChatItem(
                id = canonicalId,
                name = displayName,
                username = handle,
                initials = initials,
                isGroup = false,
                lastMessage = existingLegacy?.lastMessage.orEmpty(),
                time = existingLegacy?.time ?: "Now",
                unreadCount = existingLegacy?.unreadCount ?: 0,
                isBlocked = profile.isBlocked,
                isConfidential = existingLegacy?.isConfidential ?: false
            )
            addNewChatPeer(newPeer, context)
            _uiState.update { state ->
                state.copy(
                    newChatLookupQuery = "",
                    isNewChatSearching = false,
                    newChatLookupResult = null,
                    newChatLookupError = null,
                    activeUserProfileTarget = null,
                    chats = if (existingLegacy != null) {
                        state.chats.filterNot { it.id == existingLegacy.id }
                    } else {
                        state.chats
                    }
                )
            }
            if (existingLegacy != null && !isUiTestSession(context)) {
                viewModelScope.launch {
                    runCatching {
                        messageRepository.healLegacyPeerConversation(context, existingLegacy.id, existingLegacy.id)
                        val refreshedChats = messageRepository.getConversations(context)
                        _uiState.update { state ->
                            val updatedActive = refreshedChats.firstOrNull { it.id == canonicalId } ?: state.activeChat
                            state.copy(chats = refreshedChats, activeChat = updatedActive)
                        }
                    }
                }
            }
        }

        // Auto-save resolved non-blocked peer to Contacts so they remain visible in Contacts & Create Group
        if (!profile.isBlocked) {
            persistPeerContactInBackground(context, profile, displayName, handle, canonicalId)
        }
    }

    fun onContactsSearchQueryChanged(context: Context, query: String) {
        contactsLookupJob?.cancel()
        val trimmed = query.trim()
        val hasQuery = trimmed.removePrefix("@").trim().length >= 2
        _uiState.update {
            it.copy(
                contactsSearchQuery = query,
                contactsLookupError = null,
                contactsLookupResult = if (hasQuery) it.contactsLookupResult else null,
                isContactsSearching = hasQuery
            )
        }
        if (!hasQuery) return

        contactsLookupJob = viewModelScope.launch {
            delay(320L)
            val result = performPeerLookup(context, trimmed)
            if (_uiState.value.contactsSearchQuery.trim() != trimmed) return@launch
            val (found, error) = unwrapPeerLookupResult(result)
            _uiState.update {
                it.copy(
                    isContactsSearching = false,
                    contactsLookupResult = found,
                    contactsLookupError = error
                )
            }
        }
    }

    private fun unwrapPeerLookupResult(result: PeerLookupResult): Pair<PeerProfileResponse?, String?> {
        return when (result) {
            is PeerLookupResult.Found -> result.profile to null
            is PeerLookupResult.NotFound -> null to result.message
            is PeerLookupResult.Invalid -> null to result.message
            is PeerLookupResult.NetworkFailure -> null to result.message
        }
    }

    fun clearContactsSearch() {
        contactsLookupJob?.cancel()
        _uiState.update {
            it.copy(
                contactsSearchQuery = "",
                isContactsSearching = false,
                contactsLookupResult = null,
                contactsLookupError = null
            )
        }
    }

    fun addOrChatContactFromSearch(
        context: Context,
        profile: PeerProfileResponse,
        openChatImmediately: Boolean
    ) {
        if (!profile.isAuthorized || profile.accountId.isBlank()) {
            openPeerPinGate(profile, qrToken = null)
            return
        }
        val canonicalId = profile.accountId.trim().uppercase()
        if (canonicalId.isBlank()) return
        val handle = profile.username.trim().let {
            if (it.startsWith("@")) it else "@$it"
        }
        val displayName = profile.displayName.trim().ifBlank { handle.removePrefix("@") }

        clearContactsSearch()
        if (!profile.isBlocked) {
            persistPeerContactInBackground(context, profile, displayName, handle, canonicalId)
        }
        if (openChatImmediately) {
            startVerifiedPeerChat(context, profile)
        } else {
            _uiState.update {
                it.copy(contactDiscoveryMessage = "$displayName added to Contacts.")
            }
        }
    }

    private fun persistPeerContactInBackground(
        context: Context,
        profile: PeerProfileResponse,
        displayName: String,
        handle: String,
        canonicalId: String
    ) {
        if (isUiTestSession(context)) {
            _uiState.update { state ->
                val exists = state.contacts.any {
                    it.accountId.equals(canonicalId, ignoreCase = true) ||
                        it.sovereignId.substringBefore(" • ").removePrefix("@")
                            .equals(handle.removePrefix("@"), ignoreCase = true)
                }
                if (exists) state else state.copy(
                    contacts = listOf(ContactEntry(displayName, handle, isVerified = true, accountId = canonicalId)) + state.contacts
                )
            }
            return
        }
        viewModelScope.launch {
            runCatching {
                contactRepository.saveManualPeerContact(context, profile)
                val updatedContacts = contactRepository.getLocalContacts(context)
                _uiState.update { it.copy(contacts = updatedContacts) }
            }
        }
    }

    private suspend fun performPeerLookup(context: Context, query: String): PeerLookupResult {
        if (isUiTestSession(context)) {
            val clean = query.trim().removePrefix("@")
            val demoChat = DemoTestChatData.demoChats.firstOrNull {
                !it.isGroup && (
                    it.id.equals(clean, ignoreCase = true) ||
                        it.username.removePrefix("@").equals(clean, ignoreCase = true) ||
                        it.name.equals(clean, ignoreCase = true)
                    )
            }
            return if (demoChat != null) {
                PeerLookupResult.Found(
                    PeerProfileResponse(
                        accountId = demoChat.id,
                        username = demoChat.username.removePrefix("@"),
                        displayName = demoChat.name,
                        status = "ACTIVE",
                        isBlocked = demoChat.isBlocked
                    )
                )
            } else {
                PeerLookupResult.NotFound("No Lithoq user found for \"${query.trim()}\".")
            }
        }
        return contactRepository.resolvePeerProfile(context, query)
    }

    fun openPeerPinGate(peer: PeerProfileResponse, qrToken: String? = null) {
        _uiState.update {
            it.copy(
                pendingPinGatePeer = peer,
                pendingPinGateQrToken = qrToken,
                isVerifyingPeerPin = false,
                peerPinError = null,
                peerPinAttemptsRemaining = peer.pinAttemptsRemaining,
                peerPinCooldownSeconds = peer.pinCooldownSeconds ?: 0L
            )
        }
    }

    fun dismissPeerPinGate() {
        _uiState.update {
            it.copy(
                pendingPinGatePeer = null,
                pendingPinGateQrToken = null,
                isVerifyingPeerPin = false,
                peerPinError = null,
                peerPinAttemptsRemaining = null,
                peerPinCooldownSeconds = 0L
            )
        }
    }

    fun submitPeerChatPin(context: Context, pin: String) {
        val state = _uiState.value
        val target = state.pendingPinGatePeer ?: return
        if (state.isVerifyingPeerPin) return
        val cleanPin = pin.trim()
        if (cleanPin.length != 4 || !cleanPin.all { it.isDigit() }) {
            _uiState.update { it.copy(peerPinError = "Enter all 4 digits of this user's Chat PIN.") }
            return
        }

        if (isUiTestSession(context)) {
            val unlocked = target.copy(isAuthorized = true, pinRequired = false)
            dismissPeerPinGate()
            closeNewChat()
            clearContactsSearch()
            startVerifiedPeerChat(context, unlocked)
            return
        }

        _uiState.update { it.copy(isVerifyingPeerPin = true, peerPinError = null) }
        viewModelScope.launch {
            val res = contactRepository.authorizePeerWithChatPin(
                context = context,
                targetIdentifier = if (state.pendingPinGateQrToken.isNullOrBlank()) target.username else null,
                qrToken = state.pendingPinGateQrToken,
                pin = cleanPin
            )
            when (res) {
                is NetworkResult.Success -> {
                    val unlocked = res.data
                    dismissPeerPinGate()
                    closeNewChat()
                    clearContactsSearch()
                    startVerifiedPeerChat(context, unlocked)
                }
                is NetworkResult.Failure.RateLimited -> {
                    _uiState.update {
                        it.copy(
                            isVerifyingPeerPin = false,
                            peerPinError = res.message,
                            peerPinAttemptsRemaining = 0,
                            peerPinCooldownSeconds = res.retryAfterSeconds ?: 300L
                        )
                    }
                }
                is NetworkResult.Failure.HttpError -> {
                    var parsedMsg = res.message
                    var parsedAttempts: Int? = null
                    var parsedRetry: Long? = null
                    runCatching {
                        val raw = res.rawError
                        if (!raw.isNullOrBlank()) {
                            val json = org.json.JSONObject(raw)
                            parsedMsg = json.optString("message").takeIf { it.isNotBlank() } ?: parsedMsg
                            if (json.has("attemptsRemaining") && !json.isNull("attemptsRemaining")) {
                                parsedAttempts = json.optInt("attemptsRemaining")
                            }
                            if (json.has("retryAfterSeconds") && !json.isNull("retryAfterSeconds")) {
                                parsedRetry = json.optLong("retryAfterSeconds")
                            }
                        }
                    }
                    if (parsedAttempts == null) {
                        val m = Regex("(\\d+)\\s+attempts? left", RegexOption.IGNORE_CASE).find(parsedMsg)
                        parsedAttempts = m?.groupValues?.getOrNull(1)?.toIntOrNull()
                    }
                    _uiState.update {
                        it.copy(
                            isVerifyingPeerPin = false,
                            peerPinError = parsedMsg,
                            peerPinAttemptsRemaining = parsedAttempts ?: it.peerPinAttemptsRemaining,
                            peerPinCooldownSeconds = parsedRetry ?: it.peerPinCooldownSeconds
                        )
                    }
                }
                is NetworkResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isVerifyingPeerPin = false,
                            peerPinError = res.message
                        )
                    }
                }
            }
        }
    }

    fun openQrScannerSheet() {
        _uiState.update {
            it.copy(
                showQrScannerSheet = true,
                isResolvingScannedQr = false,
                qrScannerError = null
            )
        }
    }

    fun dismissQrScannerSheet() {
        _uiState.update {
            it.copy(
                showQrScannerSheet = false,
                isResolvingScannedQr = false,
                qrScannerError = null
            )
        }
    }

    fun resolveScannedQrInvite(context: Context, rawQrPayload: String) {
        val trimmed = rawQrPayload.trim()
        if (trimmed.length < 8) {
            _uiState.update { it.copy(qrScannerError = "Enter a valid QR invite code.") }
            return
        }
        _uiState.update { it.copy(isResolvingScannedQr = true, qrScannerError = null) }
        viewModelScope.launch {
            when (val res = contactRepository.resolveQrInviteProfile(context, trimmed)) {
                is PeerLookupResult.Found -> {
                    _uiState.update {
                        it.copy(
                            showQrScannerSheet = false,
                            isResolvingScannedQr = false,
                            qrScannerError = null
                        )
                    }
                    val profile = res.profile
                    if (profile.isAuthorized && profile.accountId.isNotBlank()) {
                        closeNewChat()
                        clearContactsSearch()
                        startVerifiedPeerChat(context, profile)
                    } else {
                        openPeerPinGate(profile, qrToken = trimmed)
                    }
                }
                is PeerLookupResult.Invalid -> {
                    _uiState.update { it.copy(isResolvingScannedQr = false, qrScannerError = res.message) }
                }
                is PeerLookupResult.NotFound -> {
                    _uiState.update { it.copy(isResolvingScannedQr = false, qrScannerError = res.message) }
                }
                is PeerLookupResult.NetworkFailure -> {
                    _uiState.update { it.copy(isResolvingScannedQr = false, qrScannerError = res.message) }
                }
            }
        }
    }

    private fun computeInitials(displayName: String, fallbackId: String): String {
        return displayName.trim().split(Regex("\\s+")).take(2)
            .mapNotNull { it.firstOrNull()?.uppercaseChar() }
            .joinToString("")
            .ifBlank { fallbackId.take(2).uppercase() }
    }

    fun dismissReactivatedBanner() {
        _uiState.update { it.copy(reactivatedBannerMessage = null) }
    }

    fun setChatDecryptDialogVisible(visible: Boolean) {
        _uiState.update {
            it.copy(
                showChatDecryptDialog = visible,
                chatDecryptPinInput = if (!visible) "" else it.chatDecryptPinInput,
                chatDecryptError = null
            )
        }
    }

    fun onChatDecryptPinChanged(pin: String) {
        _uiState.update {
            it.copy(
                chatDecryptPinInput = pin.filter(Char::isDigit).take(6),
                chatDecryptError = null
            )
        }
    }

    fun dismissPendingChatRestoreBanner() {
        _uiState.update { it.copy(pendingChatRestoreStatus = null) }
    }

    fun consumePendingChatDriveConsent() {
        _uiState.update { it.copy(pendingChatDriveConsentIntent = null) }
    }

    fun consumePendingChatLocalRestorePicker() {
        _uiState.update { it.copy(pendingChatLocalRestorePicker = false) }
    }

    fun onChatDriveConsentActivityResult(context: Context, resultCode: Int, data: Intent?) {
        _uiState.update { it.copy(pendingChatDriveConsentIntent = null) }
        if (resultCode != Activity.RESULT_OK || data == null) {
            _uiState.update { it.copy(chatDecryptError = "Google Drive authorization cancelled.") }
            return
        }
        viewModelScope.launch {
            GoogleDriveAuthManager.parseResolutionResult(context, data).fold(
                onSuccess = { token ->
                    downloadAndDecryptChatsOnNewPhone(context, driveAccessToken = token)
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(chatDecryptError = err.message ?: "Google Drive authorization failed.")
                    }
                }
            )
        }
    }

    fun onChatLocalRestoreUriSelected(context: Context, uri: Uri?) {
        _uiState.update { it.copy(pendingChatLocalRestorePicker = false) }
        if (uri == null) return
        downloadAndDecryptChatsOnNewPhone(context, localFileUri = uri)
    }

    fun onChatWebDavUrlChanged(url: String) {
        _uiState.update { it.copy(chatWebDavUrlInput = url, chatDecryptError = null) }
    }

    fun onChatWebDavUsernameChanged(user: String) {
        _uiState.update { it.copy(chatWebDavUsernameInput = user, chatDecryptError = null) }
    }

    fun onChatWebDavPasswordChanged(pass: String) {
        _uiState.update { it.copy(chatWebDavPasswordInput = pass, chatDecryptError = null) }
    }

    fun switchGoogleAccountForChatRestore(context: Context) {
        if (_uiState.value.isDecryptingChats) return
        viewModelScope.launch {
            when (val auth = GoogleDriveAuthManager.authorizeDriveAppData(context, forceAccountPicker = true)) {
                is GoogleDriveAuthManager.DriveAuthOutcome.Authorized -> {
                    _uiState.update { it.copy(showChatDriveAccountMismatchSwitch = false) }
                    downloadAndDecryptChatsOnNewPhone(context, driveAccessToken = auth.accessToken)
                }
                is GoogleDriveAuthManager.DriveAuthOutcome.ResolutionRequired -> {
                    _uiState.update {
                        it.copy(
                            showChatDriveAccountMismatchSwitch = false,
                            pendingChatDriveConsentIntent = auth.pendingIntent
                        )
                    }
                }
                is GoogleDriveAuthManager.DriveAuthOutcome.Unavailable -> {
                    _uiState.update { it.copy(chatDecryptError = auth.reason) }
                }
            }
        }
    }

    fun downloadAndDecryptChatsOnNewPhone(
        context: Context,
        driveAccessToken: String? = null,
        localFileUri: Uri? = null
    ) {
        val state = _uiState.value
        val pin = state.chatDecryptPinInput.trim()
        if (pin.length != 6) {
            _uiState.update { it.copy(chatDecryptError = "Enter your full 6-digit Backup PIN to decrypt chats.") }
            return
        }
        if (state.isDecryptingChats) return

        val webDavCfg = state.chatWebDavUrlInput.trim().takeIf { it.isNotEmpty() }?.let { url ->
            val user = state.chatWebDavUsernameInput.trim()
            val pass = state.chatWebDavPasswordInput
            if (user.isNotEmpty() && pass.isNotEmpty()) {
                BackupStoragePreferences.WebDavConfig(url, user, pass)
            } else {
                null
            }
        }

        _uiState.update {
            it.copy(
                isDecryptingChats = true,
                chatDecryptError = null,
                showChatDriveAccountMismatchSwitch = false
            )
        }
        viewModelScope.launch {
            val res = chatBackupRepository.downloadAndDecryptChatsWithPin(
                context = context,
                pin6 = pin,
                driveAccessToken = driveAccessToken,
                localFileUri = localFileUri,
                webDavOverride = webDavCfg
            )
            res.onSuccess { outcome ->
                val restoredChats = messageRepository.getConversations(context)
                val restoredContacts = contactRepository.getLocalContacts(context)
                _uiState.update {
                    it.copy(
                        isDecryptingChats = false,
                        showChatDecryptDialog = false,
                        chatDecryptPinInput = "",
                        chatDecryptError = null,
                        showChatDriveAccountMismatchSwitch = false,
                        showChatWebDavInputs = false,
                        pendingChatRestoreStatus = null,
                        chats = restoredChats,
                        contacts = restoredContacts,
                        reactivatedBannerMessage = outcome.message
                    )
                }
            }.onFailure { err ->
                when (err) {
                    is ChatBackupConsentRequiredException -> {
                        _uiState.update {
                            it.copy(
                                isDecryptingChats = false,
                                pendingChatDriveConsentIntent = err.pendingIntent
                            )
                        }
                    }
                    is ChatBackupDriveAccountMismatchException -> {
                        _uiState.update {
                            it.copy(
                                isDecryptingChats = false,
                                showChatDriveAccountMismatchSwitch = true,
                                chatDecryptError = err.message
                            )
                        }
                    }
                    is ChatBackupLocalFileRequiredException -> {
                        _uiState.update {
                            it.copy(
                                isDecryptingChats = false,
                                pendingChatLocalRestorePicker = true
                            )
                        }
                    }
                    is ChatBackupWebDavCredentialsRequiredException -> {
                        _uiState.update {
                            it.copy(
                                isDecryptingChats = false,
                                showChatWebDavInputs = true,
                                chatDecryptError = err.message
                            )
                        }
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                isDecryptingChats = false,
                                chatDecryptError = err.message ?: "Incorrect 6-digit PIN."
                            )
                        }
                    }
                }
            }
        }
    }

    fun addNewChatPeer(
        peer: ChatItem,
        context: Context? = null,
        groupAvatarCleanBytes: ByteArray? = null,
        groupAvatarRotateDays: Int = 0
    ) {
        val avatarBytesCopy = groupAvatarCleanBytes?.copyOf()
        _uiState.update { state ->
            val updated = if (state.chats.none { it.id == peer.id }) listOf(peer) + state.chats else state.chats
            state.copy(
                chats = updated,
                isNewChatSheetOpen = false,
                activeChat = peer
            )
        }
        if (context != null) {
            viewModelScope.launch {
                try {
                    if (peer.isGroup) {
                        val created = messageRepository.createGroupSquad(
                            context = context,
                            groupId = peer.id,
                            groupDisplayName = peer.name,
                            members = peer.groupMembers,
                            groupAvatarCleanBytes = avatarBytesCopy,
                            groupAvatarRotateDays = groupAvatarRotateDays
                        )
                        created.getOrNull()?.let { record ->
                            val newAvatarPath = record.peerAvatarLocalPath
                            if (!newAvatarPath.isNullOrBlank()) {
                                _uiState.update { state ->
                                    state.copy(
                                        chats = state.chats.map { c ->
                                            if (c.id == peer.id) c.copy(avatarUrl = newAvatarPath) else c
                                        },
                                        activeChat = if (state.activeChat?.id == peer.id) {
                                            state.activeChat.copy(avatarUrl = newAvatarPath)
                                        } else {
                                            state.activeChat
                                        }
                                    )
                                }
                            }
                        }
                    } else {
                        messageRepository.getOrCreateConversation(
                            context = context,
                            conversationId = peer.id,
                            peerAccountId = peer.id,
                            peerUsername = peer.username,
                            peerDisplayName = peer.name
                        )
                    }
                } catch (_: Exception) {
                } finally {
                    avatarBytesCopy?.let {
                        app.platform.client.core.security.antiforensic.SecureZeroizer.wipe(it)
                    }
                }
            }
        } else {
            avatarBytesCopy?.let {
                app.platform.client.core.security.antiforensic.SecureZeroizer.wipe(it)
            }
        }
    }
}
