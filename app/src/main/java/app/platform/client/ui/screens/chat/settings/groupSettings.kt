package app.platform.client.ui.screens.chat.settings

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.dao.GroupPolicyRecord
import app.platform.client.core.security.privacy.ConfidentialChatPolicy
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.chat.components.TurnOffConfidentialConfirmationSheet
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.screens.chat.components.group.GroupRole
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupSettingsScreen(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    groupName: String,
    groupInitials: String = "",
    groupAvatarLocalPath: String? = null,
    members: List<GroupMemberItem> = emptyList(),
    policies: GroupPolicyRecord = GroupPolicyRecord(groupId = ""),
    canManageConfidential: Boolean = true,
    notificationSummaryText: String? = null,
    onOpenNotifications: (() -> Unit)? = null,
    onUpdatePolicies: (GroupPolicyRecord) -> Unit = {},
    onSaveAdmins: (Set<String>) -> Unit = {}
) {
    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val metrics = LithoqMetrics
        val primaryTeal = Color(0xFF1E758C)
        val tealSoft = Color(0xFFE6F4F8)
        val dividerSubtle = Color(0xFFF1F5F9)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val textMuted = Color(0xFF94A3B8)

        val displayInitials = groupInitials.ifBlank {
            groupName.take(2).uppercase()
        }

        // Reactive Policy States synchronized with SQLCipher persistence
        var addMemberOption by remember(policies.addMemberRole) {
            mutableStateOf(if (policies.addMemberRole == "ADMINS") "Only admins" else "All members")
        }
        var requireAdminApproval by remember(policies.requireAdminApproval) {
            mutableStateOf(policies.requireAdminApproval)
        }
        var sendMessagesOption by remember(policies.sendMessagesRole) {
            mutableStateOf(if (policies.sendMessagesRole == "ADMINS") "Only admins" else "All members")
        }
        var sendHistoryOption by remember(policies.sendHistoryRole) {
            mutableStateOf(if (policies.sendHistoryRole == "ALL") "All members" else "Only admins & owner")
        }
        var editSettingsOption by remember(policies.editSettingsRole) {
            mutableStateOf(if (policies.editSettingsRole == "ALL") "All members" else "Only admins")
        }
        var isConfidential by remember(policies.isConfidential) {
            mutableStateOf(policies.isConfidential)
        }
        var showTurnOffConfidentialConfirm by remember { mutableStateOf(false) }

        // Group Admins Dialog State
        var isAdminSheetOpen by remember { mutableStateOf(false) }
        val initialAdminIds = remember(members) {
            members.filter { it.role == GroupRole.ADMIN }.map { it.id }.toSet()
        }
        var selectedAdminIds by remember(members) { mutableStateOf(initialAdminIds) }

        Scaffold(
            topBar = {
                Surface(
                    color = Color.White,
                    shape = RectangleShape,
                    shadowElevation = 0.dp
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onDismiss) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = textPrimary
                                )
                            }

                            Spacer(modifier = Modifier.width(4.dp))

                            SovereignCircularAvatar(
                                identifier = groupName,
                                initials = displayInitials,
                                localPath = groupAvatarLocalPath,
                                size = 36.dp,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = groupName,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Group settings",
                                    fontSize = 12.sp,
                                    color = textSecondary
                                )
                            }
                        }
                        HorizontalDivider(color = dividerSubtle)
                    }
                }
            },
            containerColor = Color.White
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)
            ) {
                // SECTION 1: Joining the group
                item {
                    SettingsCategoryBlock(
                        title = "JOINING THE GROUP",
                        headerColor = textSecondary,
                        horizontalPadding = metrics.screenPaddingH
                    ) {
                        SettingActionRow(
                            icon = Icons.Default.PersonAdd,
                            title = "Add members",
                            value = addMemberOption,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = {
                                val next = if (addMemberOption == "All members") "Only admins" else "All members"
                                addMemberOption = next
                                onUpdatePolicies(policies.copy(addMemberRole = if (next == "Only admins") "ADMINS" else "ALL"))
                            }
                        )

                        val toggleApproval = {
                            val next = !requireAdminApproval
                            requireAdminApproval = next
                            onUpdatePolicies(policies.copy(requireAdminApproval = next))
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { toggleApproval() }
                                .padding(horizontal = metrics.screenPaddingH, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Security,
                                    contentDescription = null,
                                    tint = textSecondary,
                                    modifier = Modifier.size(21.dp)
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                                Text(
                                    text = "Approve new members",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = textPrimary
                                )
                            }

                            Switch(
                                checked = requireAdminApproval,
                                onCheckedChange = { toggleApproval() },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = primaryTeal,
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = Color(0xFFCBD5E1)
                                )
                            )
                        }
                    }
                    HorizontalDivider(color = dividerSubtle)
                }

                // SECTION 2: Messaging
                item {
                    SettingsCategoryBlock(
                        title = "MESSAGING",
                        headerColor = textSecondary,
                        horizontalPadding = metrics.screenPaddingH
                    ) {
                        SettingActionRow(
                            icon = Icons.Default.Chat,
                            title = "Send messages",
                            value = sendMessagesOption,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = {
                                val next = if (sendMessagesOption == "All members") "Only admins" else "All members"
                                sendMessagesOption = next
                                onUpdatePolicies(policies.copy(sendMessagesRole = if (next == "Only admins") "ADMINS" else "ALL"))
                            }
                        )

                        val historyOptions = listOf("Only admins & owner", "Only admins", "All members")
                        SettingActionRow(
                            icon = Icons.Default.History,
                            title = "Share message history",
                            value = sendHistoryOption,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = {
                                val nextIndex = (historyOptions.indexOf(sendHistoryOption) + 1) % historyOptions.size
                                val next = historyOptions[nextIndex]
                                sendHistoryOption = next
                                onUpdatePolicies(policies.copy(sendHistoryRole = if (next == "All members") "ALL" else "ADMINS"))
                            }
                        )

                        if (onOpenNotifications != null) {
                            SettingActionRow(
                                icon = Icons.Default.Notifications,
                                title = "Mute & @mention alerts",
                                value = notificationSummaryText ?: "Active",
                                horizontalPadding = metrics.screenPaddingH,
                                onClick = onOpenNotifications
                            )
                        }
                    }
                    HorizontalDivider(color = dividerSubtle)
                }

                // SECTION: Confidentiality
                item {
                    SettingsCategoryBlock(
                        title = "PRIVACY",
                        headerColor = textSecondary,
                        horizontalPadding = metrics.screenPaddingH
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = canManageConfidential) {
                                    if (isConfidential) {
                                        showTurnOffConfidentialConfirm = true
                                    } else {
                                        isConfidential = true
                                        onUpdatePolicies(policies.copy(isConfidential = true))
                                    }
                                }
                                .padding(horizontal = metrics.screenPaddingH, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = if (canManageConfidential) primaryTeal else textMuted,
                                    modifier = Modifier.size(21.dp)
                                )
                                Spacer(modifier = Modifier.width(16.dp))
                                Column {
                                    Text(
                                        text = "Confidential chat",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = textPrimary
                                    )
                                    Text(
                                        text = if (!canManageConfidential) {
                                            "Only group admins can change this setting"
                                        } else {
                                            ConfidentialChatPolicy.formatSettingSubtitle(isConfidential)
                                        },
                                        fontSize = 12.sp,
                                        color = if (isConfidential && canManageConfidential) primaryTeal else textSecondary
                                    )
                                }
                            }
                            Switch(
                                checked = isConfidential,
                                enabled = canManageConfidential,
                                onCheckedChange = { checked ->
                                    if (checked) {
                                        isConfidential = true
                                        onUpdatePolicies(policies.copy(isConfidential = true))
                                    } else {
                                        showTurnOffConfidentialConfirm = true
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = primaryTeal,
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = Color(0xFFCBD5E1),
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                    }
                    HorizontalDivider(color = dividerSubtle)
                }

                // SECTION 3: Managing the group
                item {
                    SettingsCategoryBlock(
                        title = "MANAGING THE GROUP",
                        headerColor = textSecondary,
                        horizontalPadding = metrics.screenPaddingH
                    ) {
                        SettingActionRow(
                            icon = Icons.Default.Edit,
                            title = "Edit group info",
                            value = editSettingsOption,
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = {
                                val next = if (editSettingsOption == "Only admins") "All members" else "Only admins"
                                editSettingsOption = next
                                onUpdatePolicies(policies.copy(editSettingsRole = if (next == "All members") "ALL" else "ADMINS"))
                            }
                        )

                        val adminCount = selectedAdminIds.size
                        SettingActionRow(
                            icon = Icons.Default.People,
                            title = "Group admins",
                            value = "$adminCount admin${if (adminCount == 1) "" else "s"}",
                            horizontalPadding = metrics.screenPaddingH,
                            onClick = {
                                isAdminSheetOpen = true
                            }
                        )
                    }
                }
            }
        }

        TurnOffConfidentialConfirmationSheet(
            isOpen = showTurnOffConfidentialConfirm,
            onConfirmTurnOff = {
                isConfidential = false
                onUpdatePolicies(policies.copy(isConfidential = false))
            },
            onDismiss = { showTurnOffConfidentialConfirm = false }
        )

        // Group Admins Selection Sheet
        if (isAdminSheetOpen) {
            var draftAdmins by remember { mutableStateOf(selectedAdminIds) }

            ModalBottomSheet(
                onDismissRequest = { isAdminSheetOpen = false },
                containerColor = Color.White,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                app.platform.client.ui.screens.settings.components.SecureModalWindowEffect()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.82f)
                        .padding(horizontal = 20.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { isAdminSheetOpen = false }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close",
                                    tint = textSecondary
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Group admins",
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                        }

                        IconButton(
                            onClick = {
                                selectedAdminIds = draftAdmins
                                onSaveAdmins(draftAdmins)
                                isAdminSheetOpen = false
                            },
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(primaryTeal)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Save admins",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    HorizontalDivider(color = dividerSubtle)

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        items(members, key = { it.id }) { member ->
                            val isOwner = member.role == GroupRole.OWNER
                            val isChecked = isOwner || draftAdmins.contains(member.id)
                            val hasCustomBg = member.avatarBg != Color(0xFFE2E8F0)

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isOwner) {
                                        draftAdmins = if (draftAdmins.contains(member.id)) {
                                            draftAdmins - member.id
                                        } else {
                                            draftAdmins + member.id
                                        }
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    SovereignCircularAvatar(
                                        identifier = member.id,
                                        initials = member.initials.ifBlank { member.name.take(2).uppercase() },
                                        localPath = null,
                                        size = 42.dp,
                                        fontSize = 14.sp,
                                        containerColor = if (hasCustomBg) member.avatarBg else null,
                                        textColor = if (hasCustomBg) member.avatarColor else Color.White,
                                        fontWeight = FontWeight.Bold
                                    )

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column {
                                        Text(
                                            text = member.name,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = textPrimary
                                        )
                                        Text(
                                            text = member.username + if (isOwner) " • Creator" else "",
                                            fontSize = 12.sp,
                                            color = textSecondary
                                        )
                                    }
                                }

                                if (isOwner) {
                                    Surface(
                                        shape = CircleShape,
                                        color = tealSoft
                                    ) {
                                        Text(
                                            text = "Owner",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = primaryTeal,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(if (isChecked) primaryTeal else Color.Transparent)
                                            .border(
                                                width = 2.dp,
                                                color = if (isChecked) primaryTeal else Color(0xFFCBD5E1),
                                                shape = CircleShape
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isChecked) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Selected admin",
                                                tint = Color.White,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = dividerSubtle)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryBlock(
    title: String,
    headerColor: Color,
    horizontalPadding: Dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 6.dp)
    ) {
        Text(
            text = title,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = headerColor,
            letterSpacing = 0.8.sp,
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 4.dp)
        )
        Column(content = content)
    }
}

@Composable
private fun SettingActionRow(
    icon: ImageVector,
    title: String,
    value: String,
    horizontalPadding: Dp,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = horizontalPadding, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color(0xFF64748B),
                modifier = Modifier.size(21.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF0F172A)
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF1E758C)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = Color(0xFF94A3B8),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
fun GroupSettingsScreenPreview() {
    val sampleMembers = listOf(
        GroupMemberItem("1", "Alex Vance", "@alex", GroupRole.OWNER, "AV", Color(0xFFE0E7FF), Color(0xFF4338CA)),
        GroupMemberItem("2", "Sarah Connor", "@sarah", GroupRole.ADMIN, "SC", Color(0xFFEDE9FE), Color(0xFF6D28D9)),
        GroupMemberItem("3", "David Miller", "@david", GroupRole.ADMIN, "DM", Color(0xFFE0F2FE), Color(0xFF0369A1)),
        GroupMemberItem("4", "Marcus Kane", "@marcus", GroupRole.MEMBER, "MK")
    )

    GroupSettingsScreen(
        isOpen = true,
        onDismiss = {},
        groupName = "Engineering Core",
        members = sampleMembers
    )
}
