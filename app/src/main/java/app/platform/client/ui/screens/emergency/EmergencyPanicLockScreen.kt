package app.platform.client.ui.screens.emergency

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Phone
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.ui.screens.login.BottomDialogModal
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * Unauthenticated Emergency Account Lockout Screen.
 * Lets users freeze a lost/stolen account using Phone Number (or Account ID) + 8-digit Vault PIN.
 */
@Composable
fun EmergencyPanicLockScreen(
    isOpen: Boolean,
    onBackClick: () -> Unit,
    onRestoreClick: () -> Unit = {},
    viewModel: EmergencyPanicLockViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsState()

    BackHandler(enabled = isOpen) {
        if (uiState.activeBottomDialog != null) {
            if (!uiState.isLoading) {
                viewModel.dismissBottomDialog()
            }
        } else {
            onBackClick()
        }
    }

    AnimatedVisibility(
        visible = isOpen,
        enter = LithoqMotion.overlayPushEnter(),
        exit = LithoqMotion.overlayPopExit()
    ) {
        val context = LocalContext.current
        val focusManager = LocalFocusManager.current
        val metrics = LithoqMetrics

        val bgScreen = Color.White
        val surfaceMuted = Color(0xFFF4F6F8)
        val borderLight = Color(0xFFE2E8F0)
        val primaryTeal = Color(0xFF1E758C)
        val tealSoft = Color(0xFFE6F4F8)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val textMuted = Color(0xFF94A3B8)
        val dangerRed = Color(0xFFDC2626)
        val dangerDark = Color(0xFFB91C1C)
        val dangerSoft = Color(0xFFFEF2F2)
        val dangerBorder = Color(0xFFFCA5A5)
        val emeraldAccent = Color(0xFF059669)
        val emeraldSoft = Color(0xFFECFDF5)
        val amberAccent = Color(0xFFD97706)
        val amberSoft = Color(0xFFFFFBEB)

        val toggleBg by animateColorAsState(
            targetValue = if (uiState.wipeAllDevices) dangerSoft else surfaceMuted,
            animationSpec = tween(200),
            label = "wipeToggleBg"
        )
        val toggleBorder by animateColorAsState(
            targetValue = if (uiState.wipeAllDevices) dangerBorder else borderLight,
            animationSpec = tween(200),
            label = "wipeToggleBorder"
        )
        val buttonColor by animateColorAsState(
            targetValue = if (uiState.wipeAllDevices) dangerDark else dangerRed,
            animationSpec = tween(200),
            label = "lockButtonColor"
        )

        val textFieldColors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = primaryTeal,
            unfocusedBorderColor = borderLight,
            focusedContainerColor = surfaceMuted,
            unfocusedContainerColor = surfaceMuted,
            focusedTextColor = textPrimary,
            unfocusedTextColor = textPrimary,
            cursorColor = primaryTeal
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgScreen)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Minimal Flat Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .heightIn(min = 54.dp)
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        focusManager.clearFocus()
                        onBackClick()
                    }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = textPrimary
                        )
                    }

                    Text(
                        text = "Emergency",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = dangerRed,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                }

                // Cardless Scroll Body
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = metrics.formPaddingH, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth)) {
                        Text(
                            text = "Lock a lost account",
                            fontSize = metrics.displaySp(25f),
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Text(
                            text = "Freeze sign-ins immediately and end active sessions across all your devices.",
                            fontSize = 14.sp,
                            color = textSecondary,
                            lineHeight = 20.sp
                        )

                        Spacer(modifier = Modifier.height(26.dp))

                        // 1. Registered Phone Number OR Account ID
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (uiState.isAccountIdMode) "Account ID" else "Phone number",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textPrimary
                            )
                            Text(
                                text = if (uiState.isAccountIdMode) "Use phone number" else "Use Account ID",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = primaryTeal,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { viewModel.toggleIdentifierMode() }
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = uiState.identifier,
                            onValueChange = { viewModel.onIdentifierChange(it) },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    text = if (uiState.isAccountIdMode) "AC-XXXX-XXXX-XXXX" else "+91 98765 43210",
                                    color = textMuted,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (uiState.isAccountIdMode) Icons.Default.Key else Icons.Default.Phone,
                                    contentDescription = null,
                                    tint = if (uiState.identifier.isNotBlank()) primaryTeal else textMuted,
                                    modifier = Modifier.size(19.dp)
                                )
                            },
                            trailingIcon = if (uiState.identifier.isNotEmpty()) {
                                {
                                    IconButton(onClick = { viewModel.onIdentifierChange("") }) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Clear",
                                            tint = textMuted,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            } else null,
                            textStyle = LocalTextStyle.current.copy(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = if (uiState.isAccountIdMode) FontFamily.Monospace else FontFamily.Default,
                                color = textPrimary
                            ),
                            shape = RoundedCornerShape(14.dp),
                            colors = textFieldColors,
                            singleLine = true,
                            maxLines = 1,
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = !uiState.isAccountIdMode,
                                keyboardType = if (uiState.isAccountIdMode) KeyboardType.Ascii else KeyboardType.Phone,
                                imeAction = ImeAction.Next
                            )
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        // 2. 8-Digit Vault PIN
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
                                text = "${uiState.pin.length}/8",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = FontFamily.Monospace,
                                color = if (uiState.pin.length == 8) emeraldAccent else textMuted
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = uiState.pin,
                            onValueChange = { viewModel.onPinChange(it) },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    text = "Enter 8-digit PIN",
                                    color = textMuted,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = if (uiState.pin.isNotEmpty()) primaryTeal else textMuted,
                                    modifier = Modifier.size(19.dp)
                                )
                            },
                            trailingIcon = {
                                IconButton(onClick = { viewModel.togglePinVisibility() }) {
                                    Icon(
                                        imageVector = if (uiState.isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (uiState.isPinVisible) "Hide PIN" else "Show PIN",
                                        tint = textSecondary,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            },
                            singleLine = true,
                            visualTransformation = if (uiState.isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.NumberPassword,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    focusManager.clearFocus()
                                    viewModel.validateAndShowConfirmation()
                                }
                            ),
                            textStyle = LocalTextStyle.current.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = if (uiState.pin.isNotEmpty() && !uiState.isPinVisible) 3.sp else 0.5.sp,
                                color = textPrimary
                            ),
                            shape = RoundedCornerShape(14.dp),
                            colors = textFieldColors
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        // 3. Flat Remote Erase Toggle Row
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { viewModel.toggleWipeAllDevices() },
                            shape = RoundedCornerShape(14.dp),
                            color = toggleBg,
                            border = BorderStroke(1.dp, toggleBorder)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = null,
                                    tint = if (uiState.wipeAllDevices) dangerRed else textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Erase data on signed-out devices",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (uiState.wipeAllDevices) dangerRed else textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = if (uiState.wipeAllDevices) {
                                            "Chats and local keys will erase on all devices when online."
                                        } else {
                                            "Freeze logins only. Local chats stay intact."
                                        },
                                        fontSize = 12.sp,
                                        color = textSecondary,
                                        lineHeight = 16.sp
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Switch(
                                    checked = uiState.wipeAllDevices,
                                    onCheckedChange = { viewModel.toggleWipeAllDevices() },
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

                        Spacer(modifier = Modifier.height(24.dp))

                        // 4. Primary Solid Action Button
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                viewModel.validateAndShowConfirmation()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = metrics.buttonMinHeight),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = buttonColor,
                                contentColor = Color.White
                            )
                        ) {
                            Text(
                                text = if (uiState.wipeAllDevices) "Lock & Erase All Devices" else "Lock Account",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Spacer(modifier = Modifier.height(26.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            HorizontalDivider(
                                modifier = Modifier.weight(1f),
                                color = borderLight
                            )
                            Text(
                                text = "OR RECOVER ACCESS",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.6.sp,
                                color = textMuted
                            )
                            HorizontalDivider(
                                modifier = Modifier.weight(1f),
                                color = borderLight
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Surface(
                            onClick = {
                                if (!uiState.isLoading) {
                                    focusManager.clearFocus()
                                    viewModel.resetState()
                                    onBackClick()
                                    onRestoreClick()
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, borderLight)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 13.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(tealSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Key,
                                        contentDescription = null,
                                        tint = primaryTeal,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = "Restore account",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary
                                    )
                                    Text(
                                        text = "Recover identity & chats with your 24-word phrase",
                                        fontSize = 12.sp,
                                        color = textSecondary,
                                        lineHeight = 16.sp
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = "Open restore account",
                                    tint = textMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Shared Modal Handling (Processing / Error / Destructive Confirm / Success)
            if (uiState.isLoading) {
                BottomDialogModal(
                    isOpen = true,
                    onDismiss = {},
                    title = if (uiState.wipeAllDevices) "Locking & queuing wipe" else "Locking account",
                    description = "Ending active sessions across all devices...",
                    isProcessing = true,
                    showOutsideCloseButton = false
                )
            } else {
                when (val dialog = uiState.activeBottomDialog) {
                    is BottomDialogType.Warning -> {
                        SettingsBottomSheet(
                            isOpen = true,
                            onDismiss = { viewModel.dismissBottomDialog() },
                            title = dialog.title,
                            subtitle = "Emergency verification passed",
                            icon = Icons.Default.WarningAmber,
                            iconTint = amberAccent,
                            iconBgColor = amberSoft
                        ) {
                            Text(
                                text = dialog.message,
                                fontSize = 13.5.sp,
                                color = textSecondary,
                                lineHeight = 20.sp
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = { viewModel.confirmLockout(context) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = metrics.buttonMinHeight),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = dangerRed,
                                    contentColor = Color.White
                                )
                            ) {
                                Text(
                                    text = if (uiState.wipeAllDevices) "Lock & Erase All Devices" else "Confirm Lock Account",
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            OutlinedButton(
                                onClick = { viewModel.dismissBottomDialog() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = metrics.smallButtonMinHeight),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, borderLight)
                            ) {
                                Text(
                                    text = "Cancel",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = textPrimary
                                )
                            }
                        }
                    }

                    is BottomDialogType.Error -> {
                        BottomDialogModal(
                            isOpen = true,
                            onDismiss = { viewModel.dismissBottomDialog() },
                            title = dialog.title,
                            description = dialog.message,
                            icon = Icons.Default.ErrorOutline,
                            iconColor = dangerRed,
                            iconBgColor = dangerSoft,
                            primaryButtonText = "Try again",
                            onPrimaryClick = { viewModel.dismissBottomDialog() }
                        )
                    }

                    is BottomDialogType.Success -> {
                        BottomDialogModal(
                            isOpen = true,
                            onDismiss = {
                                viewModel.resetState()
                                onBackClick()
                            },
                            title = dialog.title,
                            description = dialog.message,
                            icon = Icons.Default.CheckCircle,
                            iconColor = emeraldAccent,
                            iconBgColor = emeraldSoft,
                            primaryButtonText = "Done",
                            onPrimaryClick = {
                                viewModel.resetState()
                                onBackClick()
                            },
                            showOutsideCloseButton = false
                        )
                    }

                    null -> {}
                }
            }
        }
    }
}
