package app.platform.client.ui.screens.components

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.platform.client.core.crypto.prekey.PrekeyReplenishmentManager
import app.platform.client.core.network.api.ChatBackupStatusResponse
import app.platform.client.core.network.api.PeerProfileResponse
import app.platform.client.core.network.model.NetworkResult
import app.platform.client.core.notifications.ChatNotificationSettingsManager
import app.platform.client.core.notifications.PushNotificationCoordinator
import app.platform.client.core.notifications.SovereignNotificationChannels
import app.platform.client.core.session.SessionManager
import app.platform.client.repository.AccountRepository
import app.platform.client.repository.ChatBackupRepository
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
    val chatDecryptError: String? = null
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
                            if (it.id == convId) it.copy(unreadCount = 0) else it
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
                val dbChats = messageRepository.getConversations(context)
                val dbContacts = contactRepository.getLocalContacts(context)
                _uiState.update { it.copy(chats = dbChats, contacts = dbContacts) }
                // Flush any offline queued messages when opening the app
                messageRepository.flushQueuedOfflineMessages(context)
                // Sovereign Push Engine: Batch sync active mailbox hashes (POST /api/v1/messages/sync/batch)
                val batchSyncMessages = messageRepository.executeBatchSync(context)
                if (batchSyncMessages.isNotEmpty()) {
                    val refreshedChats = messageRepository.getConversations(context)
                    _uiState.update { it.copy(chats = refreshedChats) }
                }
                // Start binary socket and observe realtime incoming messages / handshakes
                startObservingRealtime(context)
                PushNotificationCoordinator.initializeAndSync(context)

                // Silent Process-Scoped 7-Day Prekey Rotation & Replenishment Daemon
                PrekeyReplenishmentManager.initialize(context)

                val sessionManager = SessionManager.getInstance(context)
                if (sessionManager.consumeReactivatedNotice()) {
                    _uiState.update {
                        it.copy(
                            reactivatedBannerMessage = "Welcome back! Your deactivated account was automatically reactivated and is now visible again."
                        )
                    }
                }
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
                            if (dbChats.any { !it.isGroup && it.id.startsWith("peer_", ignoreCase = true) }) {
                                var healedAny = false
                                for (legacyChat in dbChats) {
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
                            if (dbChats.isEmpty() && !chatBackupRepository.isZeroFrictionCustodyArmed(context)) {
                                val statusRes = chatBackupRepository.getChatBackupStatus(context)
                                if (statusRes is NetworkResult.Success &&
                                    statusRes.data.configured &&
                                    !statusRes.data.shredded
                                ) {
                                    _uiState.update { it.copy(pendingChatRestoreStatus = statusRes.data) }
                                }
                            }
                        } catch (_: Exception) {}
                    }
                }
            } catch (_: Exception) {}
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
                    if (it.id == chat.id) it.copy(unreadCount = 0) else it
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
                        if (it.id == existing.id) it.copy(unreadCount = 0) else it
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

    fun closeChat() {
        _uiState.update { it.copy(activeChat = null, pendingFocusedMessageId = null) }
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
                    if (it.id == chat.id) it.copy(unreadCount = if (it.unreadCount > 0) 0 else 1) else it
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
                isBlocked = profile.isBlocked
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

    fun downloadAndDecryptChatsOnNewPhone(context: Context) {
        val pin = _uiState.value.chatDecryptPinInput.trim()
        if (pin.length != 6) {
            _uiState.update { it.copy(chatDecryptError = "Enter your full 6-digit Backup PIN to decrypt chats.") }
            return
        }
        if (_uiState.value.isDecryptingChats) return

        _uiState.update { it.copy(isDecryptingChats = true, chatDecryptError = null) }
        viewModelScope.launch {
            val res = chatBackupRepository.downloadAndDecryptChatsWithPin(context, pin)
            res.onSuccess { outcome ->
                val restoredChats = messageRepository.getConversations(context)
                val restoredContacts = contactRepository.getLocalContacts(context)
                _uiState.update {
                    it.copy(
                        isDecryptingChats = false,
                        showChatDecryptDialog = false,
                        chatDecryptPinInput = "",
                        chatDecryptError = null,
                        pendingChatRestoreStatus = null,
                        chats = restoredChats,
                        contacts = restoredContacts,
                        reactivatedBannerMessage = outcome.message
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isDecryptingChats = false,
                        chatDecryptError = err.message ?: "Incorrect 6-digit PIN."
                    )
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
