package app.platform.client.ui.screens.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.network.NetworkEnvironmentConfig
import app.platform.client.core.network.NetworkModule
import app.platform.client.ui.screens.settings.components.SettingsBottomSheet
import app.platform.client.ui.screens.settings.components.SettingsCalloutBanner
import app.platform.client.ui.theme.LithoqMetrics
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ValidatedServerEndpoints(
    val identityUrl: String,
    val messagingUrl: String,
    val fileUrl: String
)

internal sealed class EndpointValidationResult {
    data class Valid(val endpoints: ValidatedServerEndpoints) : EndpointValidationResult()
    data class Invalid(val message: String) : EndpointValidationResult()
}

internal data class DerivedSiblingUrls(
    val identityUrl: String,
    val messagingUrl: String,
    val fileUrl: String
)

/**
 * Pure URL normalization, validation, and sibling-port derivation helpers for the Dev Server Endpoint dialog.
 */
internal object DevServerEndpointHelper {

    private val LOOPBACK_CLEARTEXT_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2", "::1")

    fun normalizeAndValidateSingle(
        rawUrl: String,
        isDebugBuild: Boolean = NetworkEnvironmentConfig.isDebugBuild
    ): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val normalized = runCatching {
            NetworkModule.normalizeBaseUrl(trimmed, isDebugBuild = isDebugBuild)
        }.getOrNull() ?: return null
        val parsed = normalized.toHttpUrlOrNull() ?: return null
        if (parsed.host.isBlank()) return null
        return parsed.toString()
    }

    fun validateEndpoints(
        rawIdentityUrl: String,
        rawMessagingUrl: String,
        rawFileUrl: String,
        isDebugBuild: Boolean = NetworkEnvironmentConfig.isDebugBuild
    ): EndpointValidationResult {
        val normId = normalizeAndValidateSingle(rawIdentityUrl, isDebugBuild)
        val normMsg = normalizeAndValidateSingle(rawMessagingUrl, isDebugBuild)
        val normFile = normalizeAndValidateSingle(rawFileUrl, isDebugBuild)

        val invalidFields = buildList {
            if (normId == null) add("Identity (:8081)")
            if (normMsg == null) add("Messaging (:8082)")
            if (normFile == null) add("File Vault (:8083)")
        }
        if (invalidFields.isNotEmpty()) {
            val schemeHint = if (isDebugBuild) "http:// or https://" else "https://"
            return EndpointValidationResult.Invalid(
                "Enter valid $schemeHint URLs for: ${invalidFields.joinToString(", ")}."
            )
        }
        return EndpointValidationResult.Valid(
            ValidatedServerEndpoints(
                identityUrl = normId!!,
                messagingUrl = normMsg!!,
                fileUrl = normFile!!
            )
        )
    }

    /**
     * Derives Messaging (:8082) and File Vault (:8083) URLs from a base Identity URL.
     * When the Identity URL uses explicit port 8081, swaps ports cleanly to 8082 and 8083;
     * otherwise (e.g. shared reverse proxy or tunnel URL) copies the same origin to all three.
     */
    fun deriveSiblingUrls(
        rawIdentityUrl: String,
        isDebugBuild: Boolean = NetworkEnvironmentConfig.isDebugBuild
    ): DerivedSiblingUrls? {
        val normId = normalizeAndValidateSingle(rawIdentityUrl, isDebugBuild) ?: return null
        val parsed = normId.toHttpUrlOrNull() ?: return null
        return if (parsed.port == 8081) {
            DerivedSiblingUrls(
                identityUrl = normId,
                messagingUrl = parsed.newBuilder().port(8082).build().toString(),
                fileUrl = parsed.newBuilder().port(8083).build().toString()
            )
        } else {
            DerivedSiblingUrls(
                identityUrl = normId,
                messagingUrl = normId,
                fileUrl = normId
            )
        }
    }

    fun detectNonLoopbackCleartextHosts(vararg rawUrls: String): List<String> {
        val nonLoopback = linkedSetOf<String>()
        for (raw in rawUrls) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val normalized = runCatching {
                NetworkModule.normalizeBaseUrl(trimmed, isDebugBuild = true)
            }.getOrNull() ?: continue
            val parsed = normalized.toHttpUrlOrNull() ?: continue
            if (parsed.scheme.equals("http", ignoreCase = true)) {
                val host = parsed.host.trim('[', ']').lowercase()
                if (host.isNotEmpty() && host !in LOOPBACK_CLEARTEXT_HOSTS) {
                    nonLoopback.add(parsed.host)
                }
            }
        }
        return nonLoopback.toList()
    }

    fun formatCompactEndpointSummary(
        identityUrl: String,
        messagingUrl: String,
        fileUrl: String
    ): String {
        val idLabel = identityUrl
            .removePrefix("http://")
            .removePrefix("https://")
            .removeSuffix("/")
        val idHost = identityUrl.toHttpUrlOrNull()?.host?.lowercase()
        val msgHost = messagingUrl.toHttpUrlOrNull()?.host?.lowercase()
        val fileHost = fileUrl.toHttpUrlOrNull()?.host?.lowercase()
        return if (idHost != null && (msgHost != idHost || fileHost != idHost)) {
            "$idLabel (+custom)"
        } else {
            idLabel
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebugServerEndpointDialog(
    isOpen: Boolean,
    initialIdentityUrl: String,
    initialMessagingUrl: String,
    initialFileUrl: String,
    primaryTeal: Color = Color(0xFF1E758C),
    textSecondary: Color = Color(0xFF64748B),
    onDismiss: () -> Unit,
    onSave: (identityUrl: String, messagingUrl: String, fileUrl: String) -> Unit,
    onReset: () -> Unit
) {
    if (!isOpen || !NetworkEnvironmentConfig.isDebugBuild) return

    var identityInput by remember(isOpen, initialIdentityUrl) { mutableStateOf(initialIdentityUrl) }
    var messagingInput by remember(isOpen, initialMessagingUrl) { mutableStateOf(initialMessagingUrl) }
    var fileInput by remember(isOpen, initialFileUrl) { mutableStateOf(initialFileUrl) }
    var validationError by remember(isOpen) { mutableStateOf<String?>(null) }

    val nonLoopbackHttpHosts = remember(identityInput, messagingInput, fileInput) {
        DevServerEndpointHelper.detectNonLoopbackCleartextHosts(identityInput, messagingInput, fileInput)
    }

    SettingsBottomSheet(
        isOpen = true,
        onDismiss = onDismiss,
        title = "Backend Server URLs",
        subtitle = "Identity (:8081), Messaging (:8082) & File Vault (:8083)",
        icon = Icons.Default.Dns,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onReset,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Reset", color = textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Cancel", color = textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = {
                        when (
                            val res = DevServerEndpointHelper.validateEndpoints(
                                rawIdentityUrl = identityInput,
                                rawMessagingUrl = messagingInput,
                                rawFileUrl = fileInput,
                                isDebugBuild = NetworkEnvironmentConfig.isDebugBuild
                            )
                        ) {
                            is EndpointValidationResult.Invalid -> {
                                validationError = res.message
                            }
                            is EndpointValidationResult.Valid -> {
                                onSave(
                                    res.endpoints.identityUrl,
                                    res.endpoints.messagingUrl,
                                    res.endpoints.fileUrl
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1.2f)
                        .heightIn(min = LithoqMetrics.smallButtonMinHeight),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = primaryTeal)
                ) {
                    Text("Save", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    ) {
        Text(
            text = "Use localhost with `adb reverse` (ports 8081, 8082, 8083), 10.0.2.2 on emulators, or HTTPS reverse-proxy/tunnel URLs.",
            fontSize = 12.sp,
            color = textSecondary,
            lineHeight = 16.sp
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(
                onClick = {
                    identityInput = "http://localhost:8081/"
                    messagingInput = "http://localhost:8082/"
                    fileInput = "http://localhost:8083/"
                    validationError = null
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("USB localhost", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = {
                    identityInput = "http://10.0.2.2:8081/"
                    messagingInput = "http://10.0.2.2:8082/"
                    fileInput = "http://10.0.2.2:8083/"
                    validationError = null
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("Emulator", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = {
                    val derived = DevServerEndpointHelper.deriveSiblingUrls(
                        rawIdentityUrl = identityInput,
                        isDebugBuild = NetworkEnvironmentConfig.isDebugBuild
                    )
                    if (derived == null) {
                        validationError = "Enter a valid Identity URL first (e.g. http://localhost:8081/ or https://example.com/)."
                    } else {
                        identityInput = derived.identityUrl
                        messagingInput = derived.messagingUrl
                        fileInput = derived.fileUrl
                        validationError = null
                    }
                },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("Match :8081 Host", fontSize = 11.sp)
            }
        }

        OutlinedTextField(
            value = identityInput,
            onValueChange = {
                identityInput = it
                validationError = null
            },
            label = { Text("Identity Service (:8081)") },
            placeholder = { Text("http://localhost:8081/") },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = messagingInput,
            onValueChange = {
                messagingInput = it
                validationError = null
            },
            label = { Text("Messaging Service (:8082)") },
            placeholder = { Text("http://localhost:8082/") },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = fileInput,
            onValueChange = {
                fileInput = it
                validationError = null
            },
            label = { Text("File Vault Service (:8083)") },
            placeholder = { Text("http://localhost:8083/") },
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        )

        if (nonLoopbackHttpHosts.isNotEmpty()) {
            SettingsCalloutBanner(
                message = "Cleartext http:// for ${nonLoopbackHttpHosts.joinToString(", ")} is blocked by network_security_config.xml. Use `USB localhost` with `adb reverse tcp:8081 tcp:8081` (and 8082/8083) or an https:// URL.",
                containerColor = Color(0xFFFFFBEB),
                borderColor = Color(0xFFFDE68A),
                textColor = Color(0xFF92400E)
            )
        }

        validationError?.let { err ->
            SettingsCalloutBanner(
                message = err,
                containerColor = Color(0xFFFEF2F2),
                borderColor = Color(0xFFFECACA),
                textColor = Color(0xFFDC2626)
            )
        }
    }
}
