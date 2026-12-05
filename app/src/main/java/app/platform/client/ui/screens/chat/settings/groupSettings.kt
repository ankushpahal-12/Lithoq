package app.platform.client.ui.screens.chat.settings

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.dao.GroupPolicyRecord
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
    members: List<GroupMemberItem> = emptyList(),
    policies: GroupPolicyRecord = GroupPolicyRecord(groupId = ""),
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
        val cardWhite = Color(0xFFFFFFFF)
        val bgCanvas = Color(0xFFF8FAFC)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val borderLight = Color(0xFFE2E8F0)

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

        // Group Admins Dialog State
        var isAdminSheetOpen by remember { mutableStateOf(false) }
        val initialAdminIds = remember(members) {
            members.filter { it.role == GroupRole.ADMIN }.map { it.id }.toSet()
        }
        var selectedAdminIds by remember(members) { mutableStateOf(initialAdminIds) }

        Scaffold(
            topBar = {
                Surface(
                    color = cardWhite,
                    shadowElevation = 1.dp,
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .heightIn(min = 60.dp)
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

                        // Corner Profile: Group photo on left, group name in front of photo
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(primaryTeal),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = displayInitials,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp
                            )
                        }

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
                }
            },
            containerColor = bgCanvas
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(vertical = 12.dp, horizontal = 0.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // SECTION 1: Joining the group
                item {
                    SettingsCategoryBlock(
                        title = "Joining the group",
                        primaryTeal = primaryTeal,
                        cardWhite = cardWhite,
                        borderLight = borderLight
                    ) {
                        // 1. Add new member (Icon in front, Clean, No subtext)
                        SettingActionRow(
                            icon = Icons.Default.PersonAdd,
                            title = "Add new member",
                            value = addMemberOption,
                            onClick = {
                                val next = if (addMemberOption == "All members") "Only admins" else "All members"
                                addMemberOption = next
                                onUpdatePolicies(policies.copy(addMemberRole = if (next == "Only admins") "ADMINS" else "ALL"))
                            }
                        )

                        HorizontalDivider(color = Color(0xFFF1F5F9))

                        // 2. Require Admin approval (Icon in front, Clean, Switch toggle)
                        val toggleApproval = {
                            val next = !requireAdminApproval
                            requireAdminApproval = next
                            onUpdatePolicies(policies.copy(requireAdminApproval = next))
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { toggleApproval() }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                SettingIconBox(icon = Icons.Default.Security, primaryTeal = primaryTeal)
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Require admin approval",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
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
                }

                // SECTION 2: Messaging
                item {
                    SettingsCategoryBlock(
                        title = "Messaging",
                        primaryTeal = primaryTeal,
                        cardWhite = cardWhite,
                        borderLight = borderLight
                    ) {
                        // 1. Send new messages (Icon in front, Clean, Selector)
                        SettingActionRow(
                            icon = Icons.Default.Chat,
                            title = "Send new messages",
                            value = sendMessagesOption,
                            onClick = {
                                val next = if (sendMessagesOption == "All members") "Only admins" else "All members"
                                sendMessagesOption = next
                                onUpdatePolicies(policies.copy(sendMessagesRole = if (next == "Only admins") "ADMINS" else "ALL"))
                            }
                        )

                        HorizontalDivider(color = Color(0xFFF1F5F9))

                        // 2. Send Everyone History (Icon in front, Selector, NO toggle)
                        val historyOptions = listOf("Only admins & owner", "Only admins", "All members")
                        SettingActionRow(
                            icon = Icons.Default.History,
                            title = "Send everyone history",
                            value = sendHistoryOption,
                            onClick = {
                                val nextIndex = (historyOptions.indexOf(sendHistoryOption) + 1) % historyOptions.size
                                val next = historyOptions[nextIndex]
                                sendHistoryOption = next
                                onUpdatePolicies(policies.copy(sendHistoryRole = if (next == "All members") "ALL" else "ADMINS"))
                            }
                        )
                    }
                }

                // SECTION 3: Managing the group
                item {
                    SettingsCategoryBlock(
                        title = "Managing the group",
                        primaryTeal = primaryTeal,
                        cardWhite = cardWhite,
                        borderLight = borderLight
                    ) {
                        // 1. Edit group settings (Icon in front, Clean, Selector)
                        SettingActionRow(
                            icon = Icons.Default.Edit,
                            title = "Edit group settings",
                            value = editSettingsOption,
                            onClick = {
                                val next = if (editSettingsOption == "Only admins") "All members" else "Only admins"
                                editSettingsOption = next
                                onUpdatePolicies(policies.copy(editSettingsRole = if (next == "All members") "ALL" else "ADMINS"))
                            }
                        )

                        HorizontalDivider(color = Color(0xFFF1F5F9))

                        // 2. Group admins (Opens bottom-to-top sheet with save icon in right corner)
                        val adminCount = selectedAdminIds.size
                        SettingActionRow(
                            icon = Icons.Default.People,
                            title = "Group admins",
                            value = "$adminCount admin${if (adminCount == 1) "" else "s"}",
                            onClick = {
                                isAdminSheetOpen = true
                            }
                        )
                    }
                }
            }
        }

        // =====================================================================
        // BOTTOM-TO-UP GROUP ADMINS DIALOG (With SAVE ICON in Right Corner)
        // =====================================================================
        if (isAdminSheetOpen) {
            var draftAdmins by remember { mutableStateOf(selectedAdminIds) }

            ModalBottomSheet(
                onDismissRequest = { isAdminSheetOpen = false },
                containerColor = cardWhite,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(0.82f)
                        .padding(horizontal = 18.dp)
                ) {
                    // Header Row with Save Icon in the Right Corner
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

                        // Save Icon in Right Corner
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
                                contentDescription = "Save Admins",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    HorizontalDivider(color = Color(0xFFF1F5F9))

                    // Members List with Admin Checkboxes
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp)
                    ) {
                        items(members) { member ->
                            val isOwner = member.role == GroupRole.OWNER
                            val isChecked = isOwner || draftAdmins.contains(member.id)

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
                                    Box(
                                        modifier = Modifier
                                            .size(42.dp)
                                            .clip(CircleShape)
                                            .background(member.avatarBg),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = member.initials.ifBlank { member.name.take(2).uppercase() },
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 14.sp,
                                            color = member.avatarColor
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column {
                                        Text(
                                            text = member.name,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = textPrimary
                                        )
                                        Text(
                                            text = member.username + if (isOwner) " • Group Creator" else "",
                                            fontSize = 12.sp,
                                            color = textSecondary
                                        )
                                    }
                                }

                                if (isOwner) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = Color(0xFFF8FAFC),
                                        border = BorderStroke(1.dp, Color(0xFFCBD5E1))
                                    ) {
                                        Text(
                                            text = "Owner",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = textSecondary,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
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
                                                contentDescription = "Selected Admin",
                                                tint = Color.White,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = Color(0xFFF8FAFC))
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
    primaryTeal: Color,
    cardWhite: Color,
    borderLight: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Column {
        Text(
            text = title,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            color = primaryTeal,
            letterSpacing = 0.5.sp,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
        )
        Surface(
            color = cardWhite,
            modifier = Modifier.fillMaxWidth(),
            border = BorderStroke(1.dp, borderLight)
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun SettingActionRow(
    icon: ImageVector,
    title: String,
    value: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            SettingIconBox(icon = icon, primaryTeal = Color(0xFF1E758C))
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF0F172A)
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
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

@Composable
private fun SettingIconBox(icon: ImageVector, primaryTeal: Color) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(Color(0xFFF1F5F9))
            .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(9.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = primaryTeal,
            modifier = Modifier.size(18.dp)
        )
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
