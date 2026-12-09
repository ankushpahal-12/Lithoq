package app.platform.client.ui.screens.chat.components.group

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.chat.components.SovereignCircularAvatar
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactListScreen(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onNextClick: (List<GroupMemberItem>) -> Unit,
    contacts: List<GroupMemberItem> = emptyList(),
    blockedIdentifiers: Set<String> = emptySet(),
    titleText: String = "New group",
    emptyMessage: String = "No contacts available yet. Sync contacts or search by @username in Contacts."
) {
    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val metrics = LithoqMetrics
        val primaryTeal = Color(0xFF1E758C)
        val surfaceMuted = Color(0xFFF4F7F9)
        val dividerSubtle = Color(0xFFF1F5F9)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val textMuted = Color(0xFF94A3B8)

        var searchQuery by remember { mutableStateOf("") }
        val selectedContactIds = remember { mutableStateListOf<String>() }

        val selectedMembers = remember(selectedContactIds.size, contacts) {
            contacts.filter { selectedContactIds.contains(it.id) }
        }

        val filteredContacts = remember(searchQuery, contacts) {
            if (searchQuery.isBlank()) {
                contacts
            } else {
                contacts.filter {
                    it.name.contains(searchQuery, ignoreCase = true) ||
                    it.username.contains(searchQuery, ignoreCase = true)
                }
            }
        }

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
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                IconButton(onClick = onDismiss) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = "Back",
                                        tint = textPrimary
                                    )
                                }

                                Spacer(modifier = Modifier.width(4.dp))

                                Column {
                                    Text(
                                        text = titleText,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary
                                    )
                                    Text(
                                        text = if (selectedContactIds.isEmpty()) "Choose contacts" else "${selectedContactIds.size} selected",
                                        fontSize = 12.sp,
                                        color = textSecondary
                                    )
                                }
                            }

                            IconButton(
                                onClick = {
                                    if (selectedMembers.isNotEmpty()) {
                                        onNextClick(selectedMembers)
                                    }
                                },
                                enabled = selectedContactIds.isNotEmpty(),
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(if (selectedContactIds.isNotEmpty()) primaryTeal else Color(0xFFE2E8F0))
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Next",
                                    tint = if (selectedContactIds.isNotEmpty()) Color.White else textMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        HorizontalDivider(color = dividerSubtle)
                    }
                }
            },
            containerColor = Color.White
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding()
            ) {
                // Removable Selected Chips Tray
                AnimatedVisibility(
                    visible = selectedContactIds.isNotEmpty(),
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(horizontal = metrics.screenPaddingH, vertical = 10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(selectedMembers, key = { it.id }) { member ->
                                val hasCustomBg = member.avatarBg != Color(0xFFE2E8F0)
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .clickable { selectedContactIds.remove(member.id) }
                                        .padding(horizontal = 2.dp)
                                ) {
                                    Box(modifier = Modifier.size(46.dp)) {
                                        SovereignCircularAvatar(
                                            identifier = member.id,
                                            initials = member.initials.ifBlank { member.name.take(2).uppercase() },
                                            localPath = null,
                                            size = 46.dp,
                                            fontSize = 14.sp,
                                            containerColor = if (hasCustomBg) member.avatarBg else null,
                                            textColor = if (hasCustomBg) member.avatarColor else Color.White,
                                            fontWeight = FontWeight.Bold
                                        )

                                        Box(
                                            modifier = Modifier
                                                .size(17.dp)
                                                .clip(CircleShape)
                                                .background(textSecondary)
                                                .border(1.5.dp, Color.White, CircleShape)
                                                .align(Alignment.TopEnd),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove",
                                                tint = Color.White,
                                                modifier = Modifier.size(10.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(4.dp))

                                    Text(
                                        text = member.name.split(" ").firstOrNull() ?: member.name,
                                        fontSize = 11.5.sp,
                                        color = textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = dividerSubtle)
                    }
                }

                // Clean Pill Search Field
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = metrics.screenPaddingH, vertical = 10.dp)
                        .clip(CircleShape)
                        .background(surfaceMuted)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Search contacts",
                                color = textMuted,
                                fontSize = 14.sp
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            cursorBrush = SolidColor(primaryTeal),
                            textStyle = TextStyle(color = textPrimary, fontSize = 14.sp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Clear search",
                            tint = textSecondary,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { searchQuery = "" }
                        )
                    }
                }

                HorizontalDivider(color = dividerSubtle)

                // Scrollable Contacts List
                if (filteredContacts.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (searchQuery.isBlank()) {
                                emptyMessage
                            } else {
                                "No contacts matching \"$searchQuery\"."
                            },
                            fontSize = 13.5.sp,
                            color = textSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(filteredContacts, key = { it.id }) { contact ->
                            val isChecked = selectedContactIds.contains(contact.id)
                            val normId = contact.id.trim().lowercase()
                            val normHandle = contact.username.trim().removePrefix("@").lowercase()
                            val isBlockedContact = blockedIdentifiers.isNotEmpty() &&
                                ((normId.isNotBlank() && blockedIdentifiers.contains(normId)) ||
                                    (normHandle.isNotBlank() && blockedIdentifiers.contains(normHandle)))
                            val hasCustomBg = contact.avatarBg != Color(0xFFE2E8F0)

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (isChecked) {
                                            selectedContactIds.remove(contact.id)
                                        } else {
                                            selectedContactIds.add(contact.id)
                                        }
                                    }
                                    .padding(horizontal = metrics.screenPaddingH, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    SovereignCircularAvatar(
                                        identifier = contact.id,
                                        initials = contact.initials.ifBlank { contact.name.take(2).uppercase() },
                                        localPath = null,
                                        size = 44.dp,
                                        fontSize = 15.sp,
                                        isHidden = isBlockedContact,
                                        containerColor = when {
                                            isBlockedContact -> Color(0xFFF1F5F9)
                                            hasCustomBg -> contact.avatarBg
                                            else -> null
                                        },
                                        textColor = when {
                                            isBlockedContact -> Color(0xFF64748B)
                                            hasCustomBg -> contact.avatarColor
                                            else -> Color.White
                                        },
                                        fontWeight = FontWeight.Bold
                                    )

                                    Spacer(modifier = Modifier.width(12.dp))

                                    Column {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = contact.name,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (isBlockedContact) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = Color(0xFFFEF2F2)
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Block,
                                                            contentDescription = "Blocked",
                                                            tint = Color(0xFFDC2626),
                                                            modifier = Modifier.size(10.dp)
                                                        )
                                                        Text(
                                                            text = "Blocked",
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = Color(0xFFDC2626)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        Text(
                                            text = contact.username,
                                            fontSize = 12.sp,
                                            color = textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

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
                                            contentDescription = "Selected",
                                            tint = Color.White,
                                            modifier = Modifier.size(15.dp)
                                        )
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

@Preview(showBackground = true)
@Composable
fun ContactListScreenPreview() {
    val sampleContacts = listOf(
        GroupMemberItem("1", "Alex Vance", "@alex", initials = "AV", avatarBg = Color(0xFFE0E7FF), avatarColor = Color(0xFF4338CA)),
        GroupMemberItem("2", "Sarah Connor", "@sarah", initials = "SC", avatarBg = Color(0xFFEDE9FE), avatarColor = Color(0xFF6D28D9)),
        GroupMemberItem("3", "David Miller", "@david", initials = "DM", avatarBg = Color(0xFFE0F2FE), avatarColor = Color(0xFF0369A1)),
        GroupMemberItem("4", "Marcus Kane", "@marcus", initials = "MK"),
        GroupMemberItem("5", "Elena Rostova", "@elena", initials = "ER")
    )

    ContactListScreen(
        isOpen = true,
        onDismiss = {},
        onNextClick = {},
        contacts = sampleContacts
    )
}
