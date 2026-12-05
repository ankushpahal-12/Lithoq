package app.platform.client.ui.screens.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.security.suicide.DuressSecurityManager
import app.platform.client.repository.ChatBackupRepository
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Full-screen App Unlock gate enforcing local PIN & silent Duress PIN evaluation.
 */
@Composable
fun PinUnlockOverlay(
    onUnlocked: (duressTriggered: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pinInput by remember { mutableStateOf("") }
    var isPinVisible by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isUnlocking by remember { mutableStateOf(false) }

    val primaryTeal = Color(0xFF1E758C)
    val bgCream = Color(0xFFF8FAFC)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)

    val metrics = LithoqMetrics

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = bgCream
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            val minContentHeight = maxHeight
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = metrics.formPaddingH, vertical = metrics.sectionSpacing),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier
                        .responsiveMaxWidth(metrics.maxFormWidth)
                        .heightIn(min = (minContentHeight - (metrics.sectionSpacing * 2)).coerceAtLeast(0.dp)),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val iconContainerSize = if (metrics.isCompactHeight || metrics.isNarrow) 60.dp else 72.dp
                    Box(
                        modifier = Modifier
                            .size(iconContainerSize)
                            .clip(CircleShape)
                            .background(Color(0xFFE6F4F8)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Locked",
                            tint = primaryTeal,
                            modifier = Modifier.size(iconContainerSize * 0.48f)
                        )
                    }

                    Spacer(modifier = Modifier.height(metrics.sectionSpacing))

                    Text(
                        text = "Lithoq Locked",
                        fontSize = metrics.clampedSp(22f),
                        fontWeight = FontWeight.ExtraBold,
                        color = textPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Enter your Sovereign App Lock PIN to unlock hardware enclave custody.",
                        fontSize = 13.5.sp,
                        color = textSecondary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(metrics.verticalSpacerLg))

            OutlinedTextField(
                value = pinInput,
                onValueChange = { raw ->
                    pinInput = raw.filter { it.isDigit() }.take(8)
                    errorText = null
                },
                label = { Text("Enter 6–8 Digit PIN") },
                singleLine = true,
                enabled = !isUnlocking,
                isError = errorText != null,
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                    letterSpacing = 6.sp,
                    textAlign = TextAlign.Center
                ),
                visualTransformation = if (isPinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                trailingIcon = {
                    IconButton(onClick = { isPinVisible = !isPinVisible }) {
                        Icon(
                            imageVector = if (isPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle PIN"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )

            if (errorText != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFFEF2F2),
                    border = BorderStroke(1.dp, Color(0xFFFECACA))
                ) {
                    Text(
                        text = errorText!!,
                        color = Color(0xFFDC2626),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Button(
                onClick = {
                    if (pinInput.length < 6) {
                        errorText = "Enter at least 6 digits."
                        return@Button
                    }
                    isUnlocking = true
                    scope.launch {
                        when (DuressSecurityManager.evaluateUnlockPin(context, pinInput)) {
                            DuressSecurityManager.UnlockOutcome.UNLOCK_REAL -> {
                                isUnlocking = false
                                pinInput = ""
                                onUnlocked(false)
                            }
                            DuressSecurityManager.UnlockOutcome.UNLOCK_DURESS_DECOY -> {
                                DuressSecurityManager.executeSilentDuressAction(context)
                                scope.launch(Dispatchers.IO) {
                                    ChatBackupRepository().notifyServerDuressTriggered(context)
                                }
                                isUnlocking = false
                                pinInput = ""
                                onUnlocked(true)
                            }
                            DuressSecurityManager.UnlockOutcome.INVALID_PIN -> {
                                isUnlocking = false
                                errorText = "Incorrect App Lock PIN."
                            }
                        }
                    }
                },
                enabled = !isUnlocking && pinInput.length >= 6,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = metrics.buttonMinHeight),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                Text(
                    text = if (isUnlocking) "Unlocking..." else "Unlock",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
                }
            }
        }
    }
}
