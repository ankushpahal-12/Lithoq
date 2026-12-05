package app.platform.client.ui.screens.chat.components.group

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.chat.components.group.GroupMemberItem
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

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
        val cardWhite = Color(0xFFFFFFFF)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val borderLight = Color(0xFFE2E8F0)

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
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = textPrimary
                                )
                                Text(
                                    text = if (selectedContactIds.isEmpty()) "Add members" else "${selectedContactIds.size} of ${contacts.size} selected",
                                    fontSize = 12.sp,
                                    color = textSecondary
                                )
                            }
                        }

                        // Top-Right Corner Save Icon [✓] (Moves to Step 2)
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
                                .background(if (selectedContactIds.isNotEmpty()) primaryTeal else Color(0xFFCBD5E1))
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Next: Group Details",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            },
            containerColor = Color.White
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                // Removable Selected Chips Tray
                AnimatedVisibility(
                    visible = selectedContactIds.isNotEmpty(),
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Surface(
                        color = Color(0xFFF8FAFC),
                        border = BorderStroke(1.dp, borderLight),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            items(selectedMembers, key = { it.id }) { member ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .clickable { selectedContactIds.remove(member.id) }
                                        .padding(horizontal = 2.dp)
                                ) {
                                    Box(modifier = Modifier.size(46.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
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

                                        // Tiny Close Badge (✕)
                                        Box(
                                            modifier = Modifier
                                                .size(17.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF64748B))
                                                .align(Alignment.TopEnd),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove",
                                                tint = Color.White,
                                                modifier = Modifier.size(11.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(3.dp))

                                    Text(
                                        text = member.name.split(" ").firstOrNull() ?: member.name,
                                        fontSize = 11.sp,
                                        color = textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // Search Field
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    placeholder = { Text("Search by name or @username...", fontSize = 13.5.sp) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primaryTeal,
                        unfocusedBorderColor = borderLight,
                        focusedContainerColor = Color(0xFFF8FAFC),
                        unfocusedContainerColor = Color(0xFFF8FAFC)
                    )
                )

                HorizontalDivider(color = Color(0xFFF1F5F9))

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
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(if (isBlockedContact) Color(0xFFF1F5F9) else contact.avatarBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = contact.initials.ifBlank { contact.name.take(2).uppercase() },
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        color = if (isBlockedContact) Color(0xFF64748B) else contact.avatarColor
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = contact.name,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (isBlockedContact) {
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = Color(0xFFFEF2F2),
                                                border = BorderStroke(0.6.dp, Color(0xFFFECACA))
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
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
                                                        fontWeight = FontWeight.Bold,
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

                            // Circular Checkbox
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
                        HorizontalDivider(color = Color(0xFFF8FAFC))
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
