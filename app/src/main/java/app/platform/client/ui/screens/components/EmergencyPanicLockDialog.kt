package app.platform.client.ui.screens.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.repository.AccountRepository
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.launch

/**
 * Emergency Account Panic Lockdown Bottom Sheet.
 *
 * Implements WhatsApp/Signal-grade kill-switch defense with bottom-to-up presentation:
 * 1. Prompts for 8-digit Sovereign PIN to prevent accidental or malicious triggering.
 * 2. Contacts Spring Boot identity-service (/api/v1/auth/panic-lock).
 * 3. Freezes SMS/Email OTP logins and purges all active session tokens across Redis & PostgreSQL.
 * 4. Optionally performs multi-pass shredding of local SQLCipher keys and storage.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmergencyPanicLockDialog(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onLockdownActivated: () -> Unit,
    accountRepository: AccountRepository = remember { AccountRepository() }
) {
    if (!isOpen) return

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var sovereignPin by remember { mutableStateOf("") }
    var wipeLocalStorage by remember { mutableStateOf(false) }
    var confirmationChecked by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // Minimalist Crimson Security Theme
    val darkSurface = Color(0xFF0F1420)
    val cardSurface = Color(0xFF161E2E)
    val borderCrimson = Color(0xFF5A1E24)
    val alertCrimson = Color(0xFFDC2626)
    val crimsonBadgeContainer = Color(0xFF2E1216)
    val crimsonBadgeText = Color(0xFFF87171)
    val textPrimary = Color(0xFFF1F5F9)
    val textSecondary = Color(0xFF94A3B8)
    val borderSubtle = Color(0xFF263248)

    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !isLoading }
    )

    ModalBottomSheet(
        onDismissRequest = { if (!isLoading) onDismiss() },
        sheetState = sheetState,
        containerColor = darkSurface,
        scrimColor = Color.Black.copy(alpha = 0.72f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF334155))
            )
        }
    ) {
        val metrics = LithoqMetrics
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .responsiveMaxWidth(metrics.maxSheetWidth)
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.modalPaddingH, vertical = 12.dp)
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Top Row: Dismiss X & Alert Emblem
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Pill Badge
                    Surface(
                        color = crimsonBadgeContainer,
                        shape = RoundedCornerShape(20.dp),
                        border = androidx.compose.foundation.BorderStroke(0.8.dp, borderCrimson)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(alertCrimson)
                            )
                            Text(
                                text = "KILL-SWITCH DIRECTIVE",
                                color = crimsonBadgeText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        enabled = !isLoading,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Alert Shield Emblem
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(crimsonBadgeContainer)
                        .border(1.2.dp, alertCrimson.copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = "Emergency Lockdown Alert",
                        tint = alertCrimson,
                        modifier = Modifier.size(28.dp)
                    )
                }

                // Header & Warning Prose
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Engage Emergency Panic Lock",
                        color = textPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Immediately freezes account OTP channels, annihilates active sessions on all companion devices, and locks your identity in Redis & PostgreSQL. Restoring requires your 24-Word Master Seed.",
                        color = textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center
                    )
                }

                // Sovereign PIN Input Field
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "8-Digit Sovereign PIN",
                        color = textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp
                    )

                    OutlinedTextField(
                        value = sovereignPin,
                        onValueChange = { if (it.length <= 8 && it.all { ch -> ch.isDigit() }) sovereignPin = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = {
                            Text("Enter 8-digit PIN", color = textSecondary.copy(alpha = 0.5f), fontSize = 13.sp)
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = textSecondary, modifier = Modifier.size(16.dp))
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        visualTransformation = PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = textPrimary,
                            unfocusedTextColor = textPrimary,
                            focusedBorderColor = alertCrimson,
                            unfocusedBorderColor = borderSubtle,
                            focusedContainerColor = cardSurface,
                            unfocusedContainerColor = cardSurface
                        ),
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                // Local Wipe Toggle Card
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = cardSurface,
                    border = androidx.compose.foundation.BorderStroke(0.8.dp, borderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Zeroize Local Device Storage",
                                color = textPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Shreds local SQLCipher databases and KeyStore keys",
                                color = textSecondary,
                                fontSize = 10.sp
                            )
                        }

                        Switch(
                            checked = wipeLocalStorage,
                            onCheckedChange = { wipeLocalStorage = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = alertCrimson,
                                uncheckedTrackColor = borderSubtle
                            )
                        )
                    }
                }

                // Confirmation Checkbox
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { confirmationChecked = !confirmationChecked },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = confirmationChecked,
                        onCheckedChange = { confirmationChecked = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = alertCrimson,
                            uncheckedColor = textSecondary
                        )
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "I understand this terminates all sessions and locks access immediately.",
                        color = textSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp
                    )
                }

                // Error Message Display
                AnimatedVisibility(visible = errorMessage != null) {
                    Text(
                        text = errorMessage ?: "",
                        color = alertCrimson,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center
                    )
                }

                // Action Buttons
                Button(
                    onClick = {
                        if (sovereignPin.length != 8) {
                            errorMessage = "Please enter your full 8-digit Sovereign PIN."
                            return@Button
                        }
                        if (!confirmationChecked) {
                            errorMessage = "Please confirm the lockdown acknowledgment."
                            return@Button
                        }

                        isLoading = true
                        errorMessage = null

                        coroutineScope.launch {
                            val result = accountRepository.triggerPanicLock(
                                context = context,
                                sovereignPin = sovereignPin,
                                wipeLocalData = wipeLocalStorage
                            )

                            isLoading = false
                            result.onSuccess { map ->
                                val msg = map["message"] ?: map["status"] ?: "Panic lock activated successfully"
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                onLockdownActivated()
                            }.onFailure { err ->
                                errorMessage = err.message ?: "Failed to activate emergency panic lock."
                            }
                        }
                    },
                    enabled = !isLoading && confirmationChecked && sovereignPin.length == 8,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = metrics.buttonMinHeight),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = alertCrimson,
                        disabledContainerColor = alertCrimson.copy(alpha = 0.35f)
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isLoading) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Locking...",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else {
                        Text(
                            text = "ACTIVATE PANIC LOCKDOWN",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
