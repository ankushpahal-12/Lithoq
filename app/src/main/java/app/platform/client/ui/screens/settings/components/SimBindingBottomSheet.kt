package app.platform.client.ui.screens.settings.components

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.ui.screens.settings.SettingsUiState
import app.platform.client.ui.screens.settings.SettingsViewModel
import app.platform.client.ui.theme.LithoqMetrics

@Composable
fun SimBindingBottomSheet(
    context: Context,
    uiState: SettingsUiState,
    viewModel: SettingsViewModel,
    onRequestPhonePermissions: () -> Unit
) {
    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)

    val status = uiState.simBindingStatus
    val live = uiState.liveSimSnapshot
    val isSwapDetected = status?.status == "SWAP_DETECTED"
    val isSimRemoved = status?.status == "SIM_REMOVED"
    val isBound = status?.isBound == true && !isSwapDetected && !isSimRemoved
    val isBusy = uiState.isLoadingSimBinding || uiState.isUpdatingSimBinding

    val statusColor = when {
        isSwapDetected -> crimsonRed
        isSimRemoved || !uiState.hasPhoneStatePermission -> amberWarning
        isBound -> emeraldActive
        else -> primaryTeal
    }
    val statusBg = when {
        isSwapDetected -> crimsonBg
        isSimRemoved || !uiState.hasPhoneStatePermission -> amberBg
        isBound -> emeraldBg
        else -> tealSoft
    }

    SettingsBottomSheet(
        isOpen = uiState.showSimBindingDialog,
        onDismiss = { if (!isBusy) viewModel.setSimBindingDialogVisible(context, false) },
        title = "SIM & Carrier Shield",
        subtitle = "Zero-knowledge SIM hardware binding & anti-SIM-swap protection",
        icon = Icons.Default.SimCard,
        iconTint = statusColor,
        iconBgColor = statusBg,
        isDismissBlocked = isBusy
    ) {
        if (uiState.isLoadingSimBinding && status == null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = primaryTeal,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text("Inspecting carrier & SIM attestation...", fontSize = 13.sp, color = textSecondary)
            }
        }

        // Status & Fingerprint Summary Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = statusBg,
            border = BorderStroke(1.dp, statusColor.copy(alpha = 0.25f))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when {
                            isSwapDetected -> "SIM Swap Detected"
                            isSimRemoved -> "Bound SIM Absent"
                            isBound -> "Hardware SIM Bound"
                            else -> "Not Yet Pinned"
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = statusColor
                    )
                    Text(
                        text = status?.status ?: (live?.simState ?: "CHECKING"),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        color = statusColor
                    )
                }

                val carrierText = listOfNotNull(
                    live?.carrierName ?: status?.carrierName,
                    live?.carrierMccMnc ?: status?.carrierMccMnc
                ).joinToString(" • ").ifBlank {
                    if (live?.simPresent == false) "No active SIM detected" else "Carrier metadata unavailable"
                }
                Text(
                    text = "Active Carrier: $carrierText",
                    fontSize = 12.sp,
                    color = textPrimary
                )

                val simKind = when {
                    live?.isEsim == true || status?.isEsim == true -> "eSIM / Embedded"
                    (live?.slotCount ?: status?.slotCount ?: 0) > 1 -> "Physical Dual-SIM (${live?.slotCount ?: status?.slotCount} slots)"
                    (live?.simPresent == true || status?.isBound == true) -> "Physical SIM"
                    else -> "Unavailable"
                }
                Text(
                    text = "SIM Profile: $simKind",
                    fontSize = 12.sp,
                    color = textSecondary
                )

                val boundPrefix = status?.boundHashPrefix ?: "Not pinned"
                val livePrefix = live?.fingerprintPrefix() ?: "None"
                Text(
                    text = "Pinned SHA-256: $boundPrefix  |  Live: $livePrefix",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = textSecondary
                )
            }
        }

        // Runtime Permission Prompt if denied
        if (!uiState.hasPhoneStatePermission) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = amberBg,
                border = BorderStroke(1.dp, amberWarning.copy(alpha = 0.35f))
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Phone State permission is not granted. Grant READ_PHONE_STATE to read active subscription slots & derive a hardware SIM hash (raw IMSI/ICCID is never transmitted).",
                        fontSize = 12.sp,
                        color = textPrimary,
                        lineHeight = 16.sp
                    )
                    OutlinedButton(
                        onClick = onRequestPhonePermissions,
                        modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.buttonMinHeight),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, amberWarning),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = amberWarning)
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Grant Phone State Permission", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }

        // Strict SIM-Swap Lock Switch
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFFF8FAFC),
            border = BorderStroke(1.dp, borderLight)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Strict SIM-Ejection & Swap Lock",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary
                    )
                    Text(
                        text = "Stop the app immediately if your bound SIM is ejected or swapped (GPay / Paytm mode)",
                        fontSize = 11.5.sp,
                        color = textSecondary,
                        lineHeight = 15.sp
                    )
                }
                Switch(
                    checked = status?.strictSwapLock ?: true,
                    enabled = !isBusy,
                    onCheckedChange = { checked ->
                        viewModel.toggleSimSwapStrictLock(context, checked)
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = primaryTeal)
                )
            }
        }

        uiState.simBindingError?.let { err ->
            Text(
                text = err,
                fontSize = 12.sp,
                color = crimsonRed,
                fontWeight = FontWeight.Medium
            )
        }

        // Verify / Bind Current SIM Action
        Button(
            onClick = { viewModel.verifyOrBindCurrentSim(context) },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
        ) {
            if (uiState.isUpdatingSimBinding && uiState.simRebindPinInput.isBlank()) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = Color.White,
                    strokeWidth = 2.dp
                )
            } else {
                Text(
                    text = if (status?.isBound == true) "Verify Current SIM Now" else "Bind Current SIM Now",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Authorize Replacement / New SIM using Sovereign PIN
        HorizontalDivider(color = borderLight)
        Text(
            text = "Authorize SIM Change (Re-Bind with 8-Digit Sovereign PIN)",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = textPrimary
        )
        OutlinedTextField(
            value = uiState.simRebindPinInput,
            onValueChange = { viewModel.onSimRebindPinChanged(it) },
            label = { Text("8-Digit Sovereign PIN") },
            singleLine = true,
            visualTransformation = if (uiState.isSimRebindPinVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            trailingIcon = {
                IconButton(onClick = { viewModel.toggleSimRebindPinVisibility() }) {
                    Icon(
                        imageVector = if (uiState.isSimRebindPinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                        contentDescription = "Toggle PIN visibility"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp)
        )
        OutlinedButton(
            onClick = { viewModel.rebindSimWithPin(context) },
            enabled = !isBusy && uiState.simRebindPinInput.length >= 6,
            modifier = Modifier.fillMaxWidth().heightIn(min = LithoqMetrics.buttonMinHeight),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, if (isSwapDetected) crimsonRed else primaryTeal),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = if (isSwapDetected) crimsonRed else primaryTeal
            )
        ) {
            Text("Authorize & Re-Bind New SIM", fontWeight = FontWeight.Bold)
        }

        // Recent Carrier / SIM Security Events
        val events = status?.recentEvents.orEmpty().take(5)
        if (events.isNotEmpty()) {
            HorizontalDivider(color = borderLight)
            Text(
                text = "Recent SIM Security Events",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = textPrimary
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                events.forEach { ev ->
                    val isAlertEvent = ev.eventType.contains("SWAP") || ev.eventType.contains("REMOVED")
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = if (isAlertEvent) crimsonBg.copy(alpha = 0.7f) else Color(0xFFF8FAFC),
                        border = BorderStroke(1.dp, if (isAlertEvent) crimsonRed.copy(alpha = 0.25f) else borderLight)
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = ev.eventType,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isAlertEvent) crimsonRed else textPrimary
                                )
                                Text(
                                    text = ev.carrierMccMnc ?: ev.observedHashPrefix ?: "",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = textSecondary
                                )
                            }
                            ev.details?.takeIf { it.isNotBlank() }?.let { detail ->
                                Text(
                                    text = detail,
                                    fontSize = 11.sp,
                                    color = textSecondary,
                                    lineHeight = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
