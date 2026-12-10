package app.platform.client.ui.screens.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.repository.AccountRepository
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import kotlinx.coroutines.launch

/**
 * In-app Settings Emergency Panic Lock Bottom Sheet.
 * Matches light pure-white cardless SettingsBottomSheet conventions.
 */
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
    var isPinVisible by remember { mutableStateOf(false) }
    var wipeLocalStorage by remember { mutableStateOf(false) }
    var confirmationChecked by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val primaryTeal = Color(0xFF1E758C)
    val surfaceMuted = Color(0xFFF4F6F8)
    val borderLight = Color(0xFFE2E8F0)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val textMuted = Color(0xFF94A3B8)
    val dangerRed = Color(0xFFDC2626)
    val dangerSoft = Color(0xFFFEF2F2)
    val dangerBorder = Color(0xFFFCA5A5)
    val emeraldAccent = Color(0xFF059669)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Emergency panic lock",
        subtitle = "Freeze sign-ins and end all sessions immediately",
        icon = Icons.Default.WarningAmber,
        iconTint = dangerRed,
        iconBgColor = dangerSoft,
        isDismissBlocked = isLoading
    ) {
        Text(
            text = "All active sessions across devices will be signed out and new logins blocked until you recover with your 24-word recovery phrase and 8-digit Vault PIN.",
            fontSize = 13.sp,
            color = textSecondary,
            lineHeight = 19.sp
        )

        Spacer(modifier = Modifier.height(4.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "8-digit Vault PIN",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary
                )
                Text(
                    text = "${sovereignPin.length}/8",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                    color = if (sovereignPin.length == 8) emeraldAccent else textMuted
                )
            }

            OutlinedTextField(
                value = sovereignPin,
                onValueChange = {
                    if (it.length <= 8 && it.all { ch -> ch.isDigit() }) {
                        sovereignPin = it
                        errorMessage = null
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !isLoading,
                singleLine = true,
                placeholder = {
                    Text(
                        text = "Enter 8-digit PIN",
                        color = textMuted,
                        fontSize = 14.sp
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = if (sovereignPin.isNotEmpty()) primaryTeal else textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    IconButton(onClick = { isPinVisible = !isPinVisible }) {
                        Icon(
                            imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (isPinVisible) "Hide PIN" else "Show PIN",
                            tint = textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textPrimary
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = dangerRed,
                    unfocusedBorderColor = borderLight,
                    focusedContainerColor = surfaceMuted,
                    unfocusedContainerColor = surfaceMuted,
                    focusedTextColor = textPrimary,
                    unfocusedTextColor = textPrimary,
                    cursorColor = dangerRed
                ),
                shape = RoundedCornerShape(14.dp)
            )
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(enabled = !isLoading) { wipeLocalStorage = !wipeLocalStorage },
            shape = RoundedCornerShape(14.dp),
            color = if (wipeLocalStorage) dangerSoft else surfaceMuted,
            border = BorderStroke(1.dp, if (wipeLocalStorage) dangerBorder else borderLight)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Erase local data on this phone",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (wipeLocalStorage) dangerRed else textPrimary
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Deletes encrypted chats and local keys stored on this device.",
                        fontSize = 12.sp,
                        color = textSecondary,
                        lineHeight = 16.sp
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = wipeLocalStorage,
                    onCheckedChange = { if (!isLoading) wipeLocalStorage = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = dangerRed,
                        uncheckedThumbColor = Color.White,
                        uncheckedTrackColor = Color(0xFFCBD5E1),
                        uncheckedBorderColor = Color.Transparent
                    )
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = !isLoading) { confirmationChecked = !confirmationChecked }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = confirmationChecked,
                onCheckedChange = { if (!isLoading) confirmationChecked = it },
                colors = CheckboxDefaults.colors(
                    checkedColor = dangerRed,
                    uncheckedColor = textMuted
                )
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "I understand this ends all active sessions immediately.",
                color = textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 17.sp
            )
        }

        AnimatedVisibility(visible = errorMessage != null) {
            Text(
                text = errorMessage ?: "",
                color = dangerRed,
                fontSize = 12.5.sp,
                lineHeight = 17.sp
            )
        }

        Button(
            onClick = {
                if (sovereignPin.length != 8) {
                    errorMessage = "Enter your full 8-digit Vault PIN."
                    return@Button
                }
                if (!confirmationChecked) {
                    errorMessage = "Confirm that you want to end all active sessions."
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
                        sovereignPin = ""
                        val msg = map["message"] ?: "Account locked and sessions signed out."
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        onLockdownActivated()
                    }.onFailure { err ->
                        errorMessage = err.message?.takeIf { it.isNotBlank() }
                            ?: "Could not activate emergency lock."
                    }
                }
            },
            enabled = !isLoading && confirmationChecked && sovereignPin.length == 8,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LithoqMetrics.buttonMinHeight),
            colors = ButtonDefaults.buttonColors(
                containerColor = dangerRed,
                contentColor = Color.White,
                disabledContainerColor = dangerRed.copy(alpha = 0.35f),
                disabledContentColor = Color.White
            ),
            shape = RoundedCornerShape(14.dp)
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
                        text = "Locking account...",
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Text(
                    text = if (wipeLocalStorage) "Lock & Erase Local Data" else "Lock Account",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}
