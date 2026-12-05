package app.platform.client.ui.screens.settings.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.diagnostics.CorrelatedFaultRecord
import app.platform.client.core.diagnostics.FaultSeverity
import app.platform.client.core.diagnostics.GlobalFaultHandler

/**
 * Global bottom-to-up fault notification sheet presented automatically when an unexpected
 * crash, unhandled coroutine exception, or correlated server/background fault is captured.
 */
@Composable
fun CorrelatedFaultBottomSheet(
    fault: CorrelatedFaultRecord?,
    onDismiss: () -> Unit
) {
    val active = fault ?: return
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val accentColor = when (active.severity) {
        FaultSeverity.CRITICAL, FaultSeverity.ERROR -> Color(0xFFDC2626)
        FaultSeverity.WARNING -> Color(0xFFD97706)
    }
    val accentBg = when (active.severity) {
        FaultSeverity.CRITICAL, FaultSeverity.ERROR -> Color(0xFFFEF2F2)
        FaultSeverity.WARNING -> Color(0xFFFFFBEB)
    }

    SettingsBottomSheet(
        isOpen = true,
        onDismiss = onDismiss,
        title = active.title,
        icon = if (active.severity == FaultSeverity.WARNING) Icons.Default.Warning else Icons.Default.ErrorOutline,
        iconTint = accentColor,
        iconBgColor = accentBg,
        headerBadgeText = "${active.severity.label.uppercase()} • ${active.source.label.uppercase()}",
        headerBadgeBg = accentBg,
        headerBadgeTextColor = accentColor
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = accentBg,
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.3f))
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "CORRELATION REFERENCE",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    letterSpacing = 0.6.sp
                )
                Text(
                    text = "${active.faultId} • corr=${active.correlationId}",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = textPrimary
                )
                val targetSummary = buildString {
                    append(GlobalFaultHandler.formatTimestamp(active.timestampMs))
                    active.endpointOrComponent?.let { append(" • $it") }
                    active.httpStatus?.let { append(" (HTTP $it)") }
                }
                Text(
                    text = targetSummary,
                    fontSize = 11.5.sp,
                    color = textSecondary
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = Color(0xFFF8FAFC),
            border = BorderStroke(1.dp, borderLight)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = active.message,
                    fontSize = 13.sp,
                    color = textPrimary,
                    lineHeight = 18.sp
                )
                active.stackPreview?.let { stack ->
                    HorizontalDivider(color = borderLight)
                    Text(
                        text = stack,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = textSecondary,
                        lineHeight = 15.sp
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = {
                    val report = GlobalFaultHandler.buildCopyableDiagnosticReport(active)
                    clipboardManager.setText(AnnotatedString(report))
                    Toast.makeText(context, "Copied fault report (${active.faultId})", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, primaryTeal)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = null,
                    tint = primaryTeal,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy ID", color = primaryTeal, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }

            Button(
                onClick = onDismiss,
                modifier = Modifier.weight(1f).height(46.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
            ) {
                Text("Dismiss", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}

/**
 * Settings bottom-to-up inspector listing all recent correlated faults captured by GlobalFaultHandler.
 */
@Composable
fun FaultDiagnosticsBottomSheet(
    isOpen: Boolean,
    faults: List<CorrelatedFaultRecord>,
    onDismiss: () -> Unit,
    onClearAll: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    val primaryTeal = Color(0xFF1E758C)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val borderLight = Color(0xFFE2E8F0)
    val emeraldActive = Color(0xFF059669)
    val emeraldBg = Color(0xFFECFDF5)
    val crimsonRed = Color(0xFFDC2626)
    val crimsonBg = Color(0xFFFEF2F2)
    val amberWarning = Color(0xFFD97706)
    val amberBg = Color(0xFFFFFBEB)

    SettingsBottomSheet(
        isOpen = isOpen,
        onDismiss = onDismiss,
        title = "Fault & Diagnostics Log",
        subtitle = "Sanitized exceptions & correlated server trace IDs",
        icon = if (faults.isEmpty()) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
        iconTint = if (faults.isEmpty()) emeraldActive else crimsonRed,
        iconBgColor = if (faults.isEmpty()) emeraldBg else crimsonBg,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (faults.isNotEmpty()) {
                    TextButton(onClick = onClearAll) {
                        Text("Clear Log", color = crimsonRed, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }
                TextButton(onClick = onDismiss) {
                    Text("Done", color = primaryTeal, fontWeight = FontWeight.Bold)
                }
            }
        }
    ) {
        if (faults.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = emeraldBg,
                border = BorderStroke(1.dp, emeraldActive.copy(alpha = 0.3f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "ALL SUBSYSTEMS HEALTHY",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = emeraldActive,
                        letterSpacing = 0.6.sp
                    )
                    Text(
                        text = "No uncaught exceptions, background prekey sync errors, or server HTTP 5xx faults have been recorded.",
                        fontSize = 12.5.sp,
                        color = textPrimary,
                        lineHeight = 17.sp
                    )
                }
            }
        } else {
            faults.forEach { item ->
                val badgeColor = when (item.severity) {
                    FaultSeverity.CRITICAL, FaultSeverity.ERROR -> crimsonRed
                    FaultSeverity.WARNING -> amberWarning
                }
                val badgeBg = when (item.severity) {
                    FaultSeverity.CRITICAL, FaultSeverity.ERROR -> crimsonBg
                    FaultSeverity.WARNING -> amberBg
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFFF8FAFC),
                    border = BorderStroke(1.dp, borderLight)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                modifier = Modifier.weight(1f, fill = false),
                                color = badgeBg,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "${item.severity.label} • ${item.source.label}",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = badgeColor,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = GlobalFaultHandler.formatTimestamp(item.timestampMs),
                                fontSize = 11.sp,
                                color = textSecondary,
                                maxLines = 1
                            )
                        }

                        Text(
                            text = item.title,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )

                        Text(
                            text = item.message,
                            fontSize = 12.sp,
                            color = textSecondary,
                            lineHeight = 16.sp
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${item.faultId} • ${item.correlationId.take(18)}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = primaryTeal,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    clipboardManager.setText(
                                        AnnotatedString(GlobalFaultHandler.buildCopyableDiagnosticReport(item))
                                    )
                                    Toast.makeText(context, "Copied ${item.faultId}", Toast.LENGTH_SHORT).show()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("Copy", color = primaryTeal, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
