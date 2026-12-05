package app.platform.client.ui.screens.emergency

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.LithoqMotion
import app.platform.client.ui.theme.responsiveMaxWidth

/**
 * LITHOQ Unauthenticated Emergency Panic Lock Screen.
 *
 * Features:
 * - Clean edge-to-edge sticky top strip with Back button and title.
 * - Minimalist Light Theme elevated card for manual credential verification
 *   (Sovereign Account ID, Username, 8-digit PIN).
 * - Fixed-height animated toggle card for optional all-device hardware zeroization
 *   (no layout jumping or width overflow when toggled ON/OFF).
 * - Bottom-to-Up Dialog Box system for all validation errors, warnings, and
 *   progressive execution states ("Locking account..." / "Removing...").
 */
@Composable
fun EmergencyPanicLockScreen(
    isOpen: Boolean,
    onBackClick: () -> Unit,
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

        // Light Theme Palette
        val bgCream = Color(0xFFF8FAFC)
        val cardWhite = Color(0xFFFFFFFF)
        val fieldBg = Color(0xFFFAFAFA)
        val primaryTeal = Color(0xFF1E758C)
        val textPrimary = Color(0xFF0F172A)
        val textSecondary = Color(0xFF64748B)
        val textMuted = Color(0xFF94A3B8)
        val borderLight = Color(0xFFE2E8F0)
        val crimsonRed = Color(0xFFDC2626)
        val crimsonDark = Color(0xFFB91C1C)
        val crimsonBg = Color(0xFFFEF2F2)
        val crimsonBorder = Color(0xFFFCA5A5)
        val amberWarning = Color(0xFFD97706)
        val amberBg = Color(0xFFFFFBEB)
        val amberBorder = Color(0xFFFDE68A)
        val emeraldActive = Color(0xFF10B981)
        val emeraldBg = Color(0xFFECFDF5)
        val emeraldBorder = Color(0xFFA7F3D0)

        // Smooth transitions for toggle card and action button
        val toggleCardBg by animateColorAsState(
            targetValue = if (uiState.wipeAllDevices) crimsonBg else cardWhite,
            animationSpec = tween(220),
            label = "toggleBg"
        )
        val toggleCardBorder by animateColorAsState(
            targetValue = if (uiState.wipeAllDevices) crimsonBorder else borderLight,
            animationSpec = tween(220),
            label = "toggleBorder"
        )
        val toggleIconBg by animateColorAsState(
            targetValue = if (uiState.wipeAllDevices) Color(0xFFFEE2E2) else Color(0xFFF1F5F9),
            animationSpec = tween(220),
            label = "toggleIconBg"
        )
        val actionBtnColor by animateColorAsState(
            targetValue = if (uiState.wipeAllDevices) crimsonDark else crimsonRed,
            animationSpec = tween(220),
            label = "actionBtnColor"
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgCream)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {

                // ── 1. CLEAN STICKY TOP STRIP (Zero border radius) ──
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RectangleShape,
                    color = cardWhite,
                    shadowElevation = 2.dp
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = {
                                focusManager.clearFocus()
                                onBackClick()
                            }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back to Welcome Screen",
                                    tint = textPrimary
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Emergency Lockout",
                                color = textPrimary,
                                fontSize = 18.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = (-0.3).sp
                            )
                        }
                        HorizontalDivider(thickness = 1.dp, color = borderLight)
                    }
                }

                // ── 2. SCROLLABLE FORM CONTENT ──
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = metrics.formPaddingH, vertical = metrics.sectionSpacing),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Column(
                        modifier = Modifier.responsiveMaxWidth(metrics.maxFormWidth),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                    // Minimal concise helper subtitle
                    Text(
                        text = "Enter your account credentials to immediately freeze logins and sign out all active devices.",
                        color = textSecondary,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp
                    )

                    // Elevated White Form Card
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .shadow(elevation = 3.dp, shape = RoundedCornerShape(20.dp)),
                        shape = RoundedCornerShape(20.dp),
                        color = cardWhite,
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            // 1. Sovereign Account ID Input
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(
                                    text = "SOVEREIGN ACCOUNT ID",
                                    color = textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                                OutlinedTextField(
                                    value = uiState.accountId,
                                    onValueChange = { viewModel.onAccountIdChange(it) },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = {
                                        Text(
                                            text = "AC-XXXX-XXXX-XXXX",
                                            color = textMuted,
                                            fontSize = 14.sp
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Key,
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    },
                                    trailingIcon = if (uiState.accountId.isNotEmpty()) {
                                        {
                                            IconButton(onClick = { viewModel.onAccountIdChange("") }) {
                                                Icon(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Clear Account ID",
                                                    tint = textMuted,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    } else null,
                                    singleLine = true,
                                    textStyle = LocalTextStyle.current.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = textPrimary
                                    ),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = fieldBg,
                                        unfocusedContainerColor = fieldBg,
                                        focusedBorderColor = primaryTeal,
                                        unfocusedBorderColor = borderLight,
                                        focusedTextColor = textPrimary,
                                        unfocusedTextColor = textPrimary,
                                        cursorColor = primaryTeal
                                    )
                                )
                            }

                            // 2. Registered Username Input
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(
                                    text = "REGISTERED USERNAME",
                                    color = textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                                OutlinedTextField(
                                    value = uiState.username,
                                    onValueChange = { viewModel.onUsernameChange(it) },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = {
                                        Text(
                                            text = "@username",
                                            color = textMuted,
                                            fontSize = 14.sp
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Person,
                                            contentDescription = null,
                                            tint = primaryTeal,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    },
                                    singleLine = true,
                                    textStyle = LocalTextStyle.current.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = textPrimary
                                    ),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Ascii,
                                        imeAction = ImeAction.Next
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = fieldBg,
                                        unfocusedContainerColor = fieldBg,
                                        focusedBorderColor = primaryTeal,
                                        unfocusedBorderColor = borderLight,
                                        focusedTextColor = textPrimary,
                                        unfocusedTextColor = textPrimary,
                                        cursorColor = primaryTeal
                                    )
                                )
                            }

                            // 3. 8-digit Sovereign PIN Input
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "8-DIGIT SOVEREIGN PIN",
                                        color = textSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.8.sp
                                    )
                                    Text(
                                        text = "${uiState.pin.length}/8",
                                        color = if (uiState.pin.length == 8) emeraldActive else textMuted,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                OutlinedTextField(
                                    value = uiState.pin,
                                    onValueChange = { viewModel.onPinChange(it) },
                                    modifier = Modifier.fillMaxWidth(),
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
                                            tint = primaryTeal,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    },
                                    singleLine = true,
                                    visualTransformation = if (uiState.isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.NumberPassword,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = { focusManager.clearFocus() }
                                    ),
                                    trailingIcon = {
                                        IconButton(onClick = { viewModel.togglePinVisibility() }) {
                                            Icon(
                                                imageVector = if (uiState.isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = if (uiState.isPinVisible) "Hide PIN" else "Show PIN",
                                                tint = textSecondary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    },
                                    textStyle = LocalTextStyle.current.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 15.5.sp,
                                        letterSpacing = if (uiState.pin.isNotEmpty() && !uiState.isPinVisible) 4.sp else 0.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedContainerColor = fieldBg,
                                        unfocusedContainerColor = fieldBg,
                                        focusedBorderColor = primaryTeal,
                                        unfocusedBorderColor = borderLight,
                                        focusedTextColor = textPrimary,
                                        unfocusedTextColor = textPrimary,
                                        cursorColor = primaryTeal
                                    )
                                )
                            }
                        }
                    }

                    // Compact Fixed-Height Wipe Toggle Card (Zero length/width jump when toggled)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { viewModel.toggleWipeAllDevices() },
                        shape = RoundedCornerShape(18.dp),
                        color = toggleCardBg,
                        border = BorderStroke(1.2.dp, toggleCardBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(toggleIconBg),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (uiState.wipeAllDevices) Icons.Default.DeleteForever else Icons.Default.DeleteOutline,
                                    contentDescription = null,
                                    tint = if (uiState.wipeAllDevices) crimsonRed else textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Wipe data on all devices",
                                    color = if (uiState.wipeAllDevices) crimsonRed else textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = if (uiState.wipeAllDevices) {
                                        "Erase local chats & keys on all devices when online."
                                    } else {
                                        "Freeze logins & sessions. Local data remains safe."
                                    },
                                    color = textSecondary,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    minLines = 2,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Switch(
                                checked = uiState.wipeAllDevices,
                                onCheckedChange = { viewModel.toggleWipeAllDevices() },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color.White,
                                    checkedTrackColor = crimsonRed,
                                    uncheckedThumbColor = Color.White,
                                    uncheckedTrackColor = Color(0xFFCBD5E1),
                                    uncheckedBorderColor = Color.Transparent
                                )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Primary Red Submit Button
                    Button(
                        onClick = {
                            focusManager.clearFocus()
                            viewModel.validateAndShowConfirmation()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = metrics.buttonMinHeight),
                        colors = ButtonDefaults.buttonColors(containerColor = actionBtnColor),
                        shape = RoundedCornerShape(26.dp),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp)
                    ) {
                        Icon(
                            imageVector = if (uiState.wipeAllDevices) Icons.Default.DeleteForever else Icons.Default.Lock,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (uiState.wipeAllDevices) "Lock & Wipe All Devices" else "Lock Account",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }

                    // Tokenized Email Security Link Handler (GET /api/v1/auth/emergency-revoke & GET /api/v1/auth/panic-lock)
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = cardWhite,
                        border = BorderStroke(1.dp, borderLight)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "ONE-CLICK EMAIL SECURITY LINK / TOKEN",
                                color = textSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.7.sp
                            )
                            OutlinedTextField(
                                value = uiState.securityLinkInput,
                                onValueChange = { viewModel.onSecurityLinkChange(it) },
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = {
                                    Text(
                                        text = "Paste /emergency-revoke?token=... or /panic-lock?token=...",
                                        color = textMuted,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        focusManager.clearFocus()
                                        viewModel.executeEmergencyTokenLink(context, isPanicLock = false)
                                    },
                                    enabled = uiState.securityLinkInput.isNotBlank() && !uiState.isLoading,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, borderLight)
                                ) {
                                    Text("Revoke Session", color = primaryTeal, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = {
                                        focusManager.clearFocus()
                                        viewModel.executeEmergencyTokenLink(context, isPanicLock = true)
                                    },
                                    enabled = uiState.securityLinkInput.isNotBlank() && !uiState.isLoading,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, crimsonBorder)
                                ) {
                                    Text("Panic Lock", color = crimsonRed, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                    }
                }
            }

            // =========================================================================
            // 3. BOTTOM TO UP DIALOG BOX (SLIDES FROM BOTTOM UPWARDS FOR ALL DIALOGS)
            // =========================================================================
            val dialog = uiState.activeBottomDialog
            if (dialog != null) {
                // Dimmed Backdrop Scrim
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.62f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!uiState.isLoading) viewModel.dismissBottomDialog()
                        }
                )

                // Slide Up Container from Bottom
                AnimatedVisibility(
                    visible = true,
                    enter = LithoqMotion.bottomSheetEnter(),
                    exit = LithoqMotion.bottomSheetExit(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.responsiveMaxWidth(metrics.maxSheetWidth)
                    ) {
                        // Floating Outside Circular Close 'X' Button on top of sheet
                        if (dialog !is BottomDialogType.Success && !uiState.isLoading) {
                            Box(
                                modifier = Modifier
                                    .padding(bottom = 12.dp)
                                    .size(44.dp)
                                    .shadow(8.dp, CircleShape)
                                    .clip(CircleShape)
                                    .background(cardWhite)
                                    .clickable { viewModel.dismissBottomDialog() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close",
                                    tint = textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Bottom Sheet Card
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
                            color = cardWhite,
                            shadowElevation = 16.dp
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .imePadding()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = metrics.modalPaddingH, vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                // Top Drag Handle
                                Box(
                                    modifier = Modifier
                                        .width(44.dp)
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(Color(0xFFCBD5E1))
                                )

                                Spacer(modifier = Modifier.height(18.dp))

                                // Icon Wrap
                                when (dialog) {
                                    is BottomDialogType.Error -> {
                                        Box(
                                            modifier = Modifier
                                                .size(60.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(crimsonBg)
                                                .border(1.dp, crimsonBorder, RoundedCornerShape(20.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ErrorOutline,
                                                contentDescription = null,
                                                tint = crimsonRed,
                                                modifier = Modifier.size(30.dp)
                                            )
                                        }
                                    }
                                    is BottomDialogType.Warning -> {
                                        Box(
                                            modifier = Modifier
                                                .size(60.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(amberBg)
                                                .border(1.dp, amberBorder, RoundedCornerShape(20.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.WarningAmber,
                                                contentDescription = null,
                                                tint = amberWarning,
                                                modifier = Modifier.size(30.dp)
                                            )
                                        }
                                    }
                                    is BottomDialogType.Success -> {
                                        Box(
                                            modifier = Modifier
                                                .size(60.dp)
                                                .clip(RoundedCornerShape(20.dp))
                                                .background(emeraldBg)
                                                .border(1.dp, emeraldBorder, RoundedCornerShape(20.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = emeraldActive,
                                                modifier = Modifier.size(30.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(14.dp))

                                // Title
                                val title = when (dialog) {
                                    is BottomDialogType.Error -> dialog.title
                                    is BottomDialogType.Warning -> dialog.title
                                    is BottomDialogType.Success -> dialog.title
                                }
                                Text(
                                    text = title,
                                    color = textPrimary,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(8.dp))

                                // Description Message
                                val message = when (dialog) {
                                    is BottomDialogType.Error -> dialog.message
                                    is BottomDialogType.Warning -> dialog.message
                                    is BottomDialogType.Success -> dialog.message
                                }
                                Text(
                                    text = message,
                                    color = textSecondary,
                                    fontSize = 13.5.sp,
                                    lineHeight = 18.sp,
                                    textAlign = TextAlign.Center
                                )

                                Spacer(modifier = Modifier.height(24.dp))

                                // Action Buttons
                                if (dialog is BottomDialogType.Warning) {
                                    // Progressive Confirm Row
                                    Button(
                                        onClick = { viewModel.confirmLockout(context) },
                                        enabled = !uiState.isLoading,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = metrics.buttonMinHeight),
                                        colors = ButtonDefaults.buttonColors(containerColor = crimsonRed),
                                        shape = RoundedCornerShape(25.dp)
                                    ) {
                                        if (uiState.isLoading) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                CircularProgressIndicator(
                                                    color = Color.White,
                                                    modifier = Modifier.size(16.dp),
                                                    strokeWidth = 2.dp
                                                )
                                                Text(
                                                    text = if (uiState.wipeAllDevices) "Removing..." else "Locking account...",
                                                    color = Color.White,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = if (uiState.wipeAllDevices) "Confirm Lock & Wipe All Devices" else "Confirm Emergency Lockout",
                                                color = Color.White,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(10.dp))

                                    OutlinedButton(
                                        onClick = { viewModel.dismissBottomDialog() },
                                        enabled = !uiState.isLoading,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = metrics.smallButtonMinHeight),
                                        shape = RoundedCornerShape(24.dp),
                                        border = BorderStroke(1.dp, borderLight)
                                    ) {
                                        Text(
                                            text = "Cancel",
                                            color = textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }

                                } else {
                                    // Single Dismiss or Done Button
                                    Button(
                                        onClick = {
                                            if (dialog is BottomDialogType.Success) {
                                                viewModel.resetState()
                                                onBackClick()
                                            } else {
                                                viewModel.dismissBottomDialog()
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = metrics.buttonMinHeight),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (dialog is BottomDialogType.Success) primaryTeal else crimsonRed
                                        ),
                                        shape = RoundedCornerShape(25.dp)
                                    ) {
                                        Text(
                                            text = if (dialog is BottomDialogType.Success) "Done (Return to Welcome)" else "Dismiss",
                                            color = Color.White,
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
