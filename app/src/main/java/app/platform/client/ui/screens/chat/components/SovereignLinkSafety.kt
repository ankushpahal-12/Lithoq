package app.platform.client.ui.screens.chat.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.platform.client.core.database.polls.PollWireCodec
import app.platform.client.core.text.LithoqRichTextCodec
import app.platform.client.core.text.LithoqStyleFlag
import app.platform.client.ui.screens.settings.components.SecureModalWindowEffect
import app.platform.client.ui.theme.LithoqMetrics
import app.platform.client.ui.theme.responsiveMaxWidth
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class LinkRiskLevel {
    SAFE_HTTPS,
    UNENCRYPTED_HTTP,
    SUSPICIOUS_LOOKALIKE
}

data class BubbleUrlSpan(
    val start: Int,
    val end: Int,
    val url: String
)

data class BubbleRichTextResult(
    val annotated: AnnotatedString,
    val linkSpans: List<BubbleUrlSpan>,
    val mentionSpans: List<BubbleMentionHitSpan> = emptyList()
)

data class InspectedUrlResult(
    val originalUrl: String,
    val unwrappedUrl: String,
    val cleanUrl: String,
    val removedTrackers: List<String>,
    val scheme: String,
    val host: String,
    val rootDomain: String,
    val prefixBeforeRoot: String,
    val suffixAfterRootRaw: String,
    val suffixAfterRootClean: String,
    val riskLevel: LinkRiskLevel,
    val riskReason: String?,
    val wasUnwrapped: Boolean
) {
    fun effectiveUrl(stripTrackers: Boolean): String = if (stripTrackers) cleanUrl else unwrappedUrl
}

/**
 * Purely local URL extractor, wrapper unwrapper, tracker stripper, and lookalike inspector.
 * Never opens network sockets or pre-fetches link metadata.
 */
object SovereignLinkInspector {

    private val SCHEME_OR_WWW_REGEX = Regex(
        """(?<![@\w])(?:https?://[^\s<>"]+|www\.[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+(?::\d+)?(?:/[^\s<>"]*)?|[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.(?:com|org|net|io|dev|app|ai|edu|gov|co|me|info|xyz|co\.uk|org\.uk|co\.in|com\.au|co\.jp)(?::\d+)?(?:/[^\s<>"]*)?)""",
        RegexOption.IGNORE_CASE
    )

    private val TRACKING_PARAM_NAMES = setOf(
        "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
        "utm_id", "utm_name", "utm_reader", "utm_viz_id", "utm_pubreferrer",
        "fbclid", "gclid", "dclid", "gbraid", "wbraid", "yclid", "msclkid",
        "mc_cid", "mc_eid", "si", "igshid", "igsh", "ref_src", "ref_url",
        "_hsenc", "_hsmi", "mkt_tok", "spm", "scm", "oly_anon_id", "oly_enc_id"
    )

    private val REDIRECT_WRAPPER_PARAMS = listOf(
        "url", "q", "u", "target", "dest", "destination", "redirect", "redirect_url", "next", "continue"
    )

    private val TWO_LEVEL_PUBLIC_SUFFIXES = setOf(
        "co.uk", "org.uk", "gov.uk", "ac.uk", "me.uk",
        "co.in", "org.in", "net.in", "gov.in", "ac.in",
        "com.au", "org.au", "net.au", "edu.au", "gov.au",
        "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
        "com.br", "com.mx", "co.nz", "co.za", "co.kr"
    )

    private val IPV4_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

    fun extractUrlsFromText(text: String): List<BubbleUrlSpan> {
        if (text.isBlank()) return emptyList()
        if (text.startsWith("[MEDIA:", ignoreCase = true) ||
            text.startsWith("[VIEW_ONCE_BURNED:", ignoreCase = true) ||
            text.startsWith("[MEDIA_VIEW_ONCE_BURNED:", ignoreCase = true) ||
            PollWireCodec.isPollMessage(text) ||
            PollWireCodec.isPollControlPacket(text)
        ) {
            return emptyList()
        }

        val results = mutableListOf<BubbleUrlSpan>()
        val trailingTrimChars = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '"', '\'')

        for (match in SCHEME_OR_WWW_REGEX.findAll(text)) {
            var rawToken = match.value
            var end = match.range.last + 1
            while (rawToken.isNotEmpty() && rawToken.last() in trailingTrimChars) {
                if (rawToken.last() == ')' && rawToken.count { it == '(' } >= rawToken.count { it == ')' }) {
                    break
                }
                rawToken = rawToken.dropLast(1)
                end--
            }
            if (rawToken.length < 4) continue

            val normalized = if (
                rawToken.startsWith("http://", ignoreCase = true) ||
                rawToken.startsWith("https://", ignoreCase = true)
            ) {
                rawToken
            } else {
                "https://$rawToken"
            }

            results.add(BubbleUrlSpan(start = match.range.first, end = end, url = normalized))
        }
        return results
    }

    fun inspectUrl(rawUrl: String): InspectedUrlResult {
        val trimmed = rawUrl.trim()
        val withScheme = if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }

        val (unwrapped, wasUnwrapped) = unwrapRedirectParamsLocally(withScheme)
        val (cleaned, removedTrackers) = stripTrackingParameters(unwrapped)

        val parsedRaw = parseUriLenient(unwrapped)
        val scheme = (parsedRaw?.scheme ?: if (unwrapped.startsWith("http://", true)) "http" else "https")
            .lowercase(Locale.US)
        val rawAuthority = parsedRaw?.rawAuthority.orEmpty()
        val hasUserInfo = !parsedRaw?.rawUserInfo.isNullOrBlank() || rawAuthority.contains('@')
        val host = extractHostSafely(unwrapped, parsedRaw).lowercase(Locale.US)
        val rootDomain = computeRootDomain(host)

        val splitRaw = splitUrlAroundRoot(unwrapped, host, rootDomain)
        val splitClean = splitUrlAroundRoot(cleaned, host, rootDomain)

        val isPunycode = host.split('.').any { it.startsWith("xn--", ignoreCase = true) }
        val hasNonAsciiHost = host.any { it.code > 127 }
        val isIpLiteral = IPV4_REGEX.matches(host) || (host.startsWith("[") && host.endsWith("]")) || host.contains(':')
        val hasDeceptiveSubdomain = checkBrandSpoofInSubdomain(host, rootDomain)

        val riskLevel: LinkRiskLevel
        val riskReason: String?

        when {
            hasUserInfo -> {
                riskLevel = LinkRiskLevel.SUSPICIOUS_LOOKALIKE
                riskReason = "Embedded login credentials (@) in the link can hide the true destination website: $rootDomain."
            }
            isPunycode || hasNonAsciiHost -> {
                riskLevel = LinkRiskLevel.SUSPICIOUS_LOOKALIKE
                riskReason = "Internationalized (Punycode or lookalike) domain characters detected. The real destination website is $rootDomain."
            }
            isIpLiteral -> {
                riskLevel = LinkRiskLevel.SUSPICIOUS_LOOKALIKE
                riskReason = "Direct IP address destination detected instead of a standard website name ($rootDomain)."
            }
            hasDeceptiveSubdomain -> {
                riskLevel = LinkRiskLevel.SUSPICIOUS_LOOKALIKE
                riskReason = "Deceptive subdomain structure detected. The real destination website is $rootDomain."
            }
            scheme == "http" -> {
                riskLevel = LinkRiskLevel.UNENCRYPTED_HTTP
                riskReason = "Traffic to $rootDomain is unencrypted (HTTP) and may be visible on local Wi-Fi or cellular networks."
            }
            else -> {
                riskLevel = LinkRiskLevel.SAFE_HTTPS
                riskReason = if (wasUnwrapped) {
                    "Redirect wrapper stripped locally. Destination verified as $rootDomain."
                } else {
                    null
                }
            }
        }

        return InspectedUrlResult(
            originalUrl = withScheme,
            unwrappedUrl = unwrapped,
            cleanUrl = cleaned,
            removedTrackers = removedTrackers,
            scheme = scheme,
            host = host,
            rootDomain = rootDomain,
            prefixBeforeRoot = splitRaw.first,
            suffixAfterRootRaw = splitRaw.second,
            suffixAfterRootClean = splitClean.second,
            riskLevel = riskLevel,
            riskReason = riskReason,
            wasUnwrapped = wasUnwrapped
        )
    }

    private fun unwrapRedirectParamsLocally(inputUrl: String): Pair<String, Boolean> {
        var current = inputUrl
        var unwrappedAny = false
        repeat(2) {
            val uri = try {
                Uri.parse(current)
            } catch (_: Throwable) {
                null
            } ?: return@repeat

            val queryNames = try {
                uri.queryParameterNames
            } catch (_: Throwable) {
                emptySet()
            }

            var candidate: String? = null
            for (param in REDIRECT_WRAPPER_PARAMS) {
                if (param in queryNames) {
                    val value = uri.getQueryParameter(param)?.trim().orEmpty()
                    if (value.startsWith("http://", ignoreCase = true) ||
                        value.startsWith("https://", ignoreCase = true)
                    ) {
                        candidate = value
                        break
                    }
                    val decoded = try {
                        URLDecoder.decode(value, StandardCharsets.UTF_8.name())
                    } catch (_: Throwable) {
                        value
                    }
                    if (decoded.startsWith("http://", ignoreCase = true) ||
                        decoded.startsWith("https://", ignoreCase = true)
                    ) {
                        candidate = decoded
                        break
                    }
                }
            }

            if (!candidate.isNullOrBlank() && candidate != current) {
                current = candidate
                unwrappedAny = true
            } else {
                return@repeat
            }
        }
        return current to unwrappedAny
    }

    private fun stripTrackingParameters(url: String): Pair<String, List<String>> {
        val hashIndex = url.indexOf('#')
        val fragment = if (hashIndex >= 0) url.substring(hashIndex) else ""
        val withoutFragment = if (hashIndex >= 0) url.substring(0, hashIndex) else url
        val qIndex = withoutFragment.indexOf('?')
        if (qIndex < 0) return url to emptyList()

        val base = withoutFragment.substring(0, qIndex)
        val rawQuery = withoutFragment.substring(qIndex + 1)
        if (rawQuery.isBlank()) return url to emptyList()

        val keptPairs = mutableListOf<String>()
        val removed = mutableListOf<String>()

        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val keyRaw = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val decodedKey = try {
                URLDecoder.decode(keyRaw, StandardCharsets.UTF_8.name()).lowercase(Locale.US)
            } catch (_: Throwable) {
                keyRaw.lowercase(Locale.US)
            }
            val isTracker = decodedKey.startsWith("utm_") || decodedKey in TRACKING_PARAM_NAMES
            if (isTracker) {
                if (decodedKey !in removed) removed.add(decodedKey)
            } else {
                keptPairs.add(pair)
            }
        }

        if (removed.isEmpty()) return url to emptyList()
        val rebuiltQuery = if (keptPairs.isEmpty()) "" else "?" + keptPairs.joinToString("&")
        return (base + rebuiltQuery + fragment) to removed
    }

    private fun parseUriLenient(url: String): URI? = try {
        URI(url)
    } catch (_: Throwable) {
        null
    }

    private fun extractHostSafely(url: String, parsed: URI?): String {
        val direct = parsed?.host
        if (!direct.isNullOrBlank()) return direct
        val androidHost = try {
            Uri.parse(url).host
        } catch (_: Throwable) {
            null
        }
        if (!androidHost.isNullOrBlank()) return androidHost
        val afterScheme = url.substringAfter("://", url)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val hostPart = authority.substringAfterLast('@')
        return if (hostPart.startsWith("[")) {
            hostPart
        } else {
            hostPart.substringBefore(':')
        }
    }

    private fun computeRootDomain(host: String): String {
        val clean = host.trim().trimEnd('.').lowercase(Locale.US)
        if (clean.isBlank()) return "external site"
        if (IPV4_REGEX.matches(clean) || clean.startsWith("[")) return clean
        val labels = clean.split('.').filter { it.isNotBlank() }
        if (labels.size <= 2) return clean
        val lastTwo = "${labels[labels.size - 2]}.${labels[labels.size - 1]}"
        return if (lastTwo in TWO_LEVEL_PUBLIC_SUFFIXES && labels.size >= 3) {
            "${labels[labels.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    private fun splitUrlAroundRoot(url: String, host: String, rootDomain: String): Pair<String, String> {
        val schemeSep = url.indexOf("://")
        val authorityStart = if (schemeSep >= 0) schemeSep + 3 else 0
        val pathStart = url.indexOfAny(charArrayOf('/', '?', '#'), startIndex = authorityStart)
            .let { if (it < 0) url.length else it }
        val authority = url.substring(authorityStart, pathStart)
        val rootIdxInAuth = authority.lowercase(Locale.US).lastIndexOf(rootDomain.lowercase(Locale.US))
        if (rootIdxInAuth >= 0) {
            val absRootStart = authorityStart + rootIdxInAuth
            val absRootEnd = absRootStart + rootDomain.length
            return url.substring(0, absRootStart) to url.substring(absRootEnd)
        }
        val hostIdx = url.lowercase(Locale.US).indexOf(host.lowercase(Locale.US), startIndex = authorityStart)
        if (hostIdx >= 0) {
            return url.substring(0, hostIdx) to url.substring((hostIdx + host.length).coerceAtMost(url.length))
        }
        return url.substring(0, authorityStart) to url.substring(pathStart)
    }

    private fun checkBrandSpoofInSubdomain(host: String, rootDomain: String): Boolean {
        if (host == rootDomain || host.length <= rootDomain.length) return false
        val subdomainPrefix = host.removeSuffix(rootDomain).trimEnd('.').lowercase(Locale.US)
        if (subdomainPrefix.isBlank()) return false
        val suspiciousHints = listOf(
            "lithoq", "security", "verify", "login", "signin", "wallet", "account", "support", "auth", "recover"
        )
        val labels = subdomainPrefix.split('.', '-')
        val hintHits = labels.count { it in suspiciousHints }
        return labels.contains("lithoq") || hintHits >= 2
    }

    fun copyCleanLinkToClipboard(context: Context, cleanUrl: String) {
        val copied = app.platform.client.core.security.privacy.SovereignClipboardManager
            .copySensitiveText(
                context = context,
                label = "Clean Link",
                text = cleanUrl,
                toastMessage = "Copied clean link"
            )
        if (!copied) {
            Toast.makeText(context, "Could not copy link", Toast.LENGTH_SHORT).show()
        }
    }

    fun openUrlInExternalBrowser(context: Context, targetUrl: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Throwable) {
            Toast.makeText(context, "No browser app found to open link", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * Builds rich AnnotatedString for chat bubbles combining clickable URL styling, `@mention` chips,
 * Bold/Italic formatting spans, and optional search match highlights.
 */
fun buildBubbleRichText(
    fullText: String,
    searchQuery: String = "",
    isActiveMatch: Boolean = false,
    linkColor: Color = Color(0xFF1E758C),
    viewerAccountId: String? = null,
    viewerUsername: String? = null,
    viewerGroupRole: String? = null,
    isGroup: Boolean = false
): BubbleRichTextResult {
    val decoded = LithoqRichTextCodec.decode(fullText)
    val plainBody = decoded.body
    val richSpans = decoded.spans
    val richMentions = decoded.mentions

    val links = SovereignLinkInspector.extractUrlsFromText(plainBody)
    if (links.isEmpty() && searchQuery.isBlank() && richSpans.isEmpty() && richMentions.isEmpty()) {
        return BubbleRichTextResult(AnnotatedString(plainBody), emptyList(), emptyList())
    }

    val searchRanges = mutableListOf<IntRange>()
    if (searchQuery.isNotBlank()) {
        val lowerText = plainBody.lowercase(Locale.US)
        val lowerQuery = searchQuery.lowercase(Locale.US)
        var startIdx = 0
        while (startIdx < plainBody.length) {
            val hit = lowerText.indexOf(lowerQuery, startIdx)
            if (hit < 0) break
            searchRanges.add(hit until (hit + searchQuery.length))
            startIdx = hit + searchQuery.length
        }
    }

    val hitMentions = mutableListOf<BubbleMentionHitSpan>()
    val annotated = buildAnnotatedString {
        append(plainBody)
        applyLithoqRichSpans(richSpans, plainBody.length)
        hitMentions.addAll(
            applyLithoqMentionSpans(
                mentions = richMentions,
                textLength = plainBody.length,
                isGroup = isGroup,
                viewerAccountId = viewerAccountId,
                viewerUsername = viewerUsername,
                viewerGroupRole = viewerGroupRole,
                highlightViewerMatches = isGroup
            )
        )
        for (span in links) {
            val hasBoldOnLink = richSpans.any {
                it.start < span.end && it.end > span.start && (it.flags and LithoqStyleFlag.BOLD) != 0
            }
            addStyle(
                style = SpanStyle(
                    color = linkColor,
                    fontWeight = if (hasBoldOnLink) null else FontWeight.Medium,
                    textDecoration = TextDecoration.Underline
                ),
                start = span.start,
                end = span.end
            )
        }
        val bg = if (isActiveMatch) Color(0xFFFACC15) else Color(0xFFFEF08A)
        for (range in searchRanges) {
            addStyle(
                style = SpanStyle(
                    background = bg,
                    color = Color(0xFF713F12),
                    fontWeight = FontWeight.Bold
                ),
                start = range.first,
                end = (range.last + 1).coerceAtMost(plainBody.length)
            )
        }
    }
    return BubbleRichTextResult(annotated = annotated, linkSpans = links, mentionSpans = hitMentions)
}

/**
 * Shared Icon-Free External Link Leaving-App Warning & Confirmation Sheet.
 * Reused identically from both MediaLinkScreen and inline chat message URL taps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExternalLinkWarningSheet(
    pendingUrl: String?,
    chatName: String? = null,
    onDismiss: () -> Unit,
    onJumpToMessage: (() -> Unit)? = null
) {
    if (pendingUrl.isNullOrBlank()) return

    val context = LocalContext.current
    val inspected = remember(pendingUrl) { SovereignLinkInspector.inspectUrl(pendingUrl) }
    var stripTrackers by remember(pendingUrl) { mutableStateOf(inspected.removedTrackers.isNotEmpty()) }

    val primaryTeal = Color(0xFF1E758C)
    val tealSoft = Color(0xFFE6F4F8)
    val tealDark = Color(0xFF134B59)
    val textPrimary = Color(0xFF0F172A)
    val textSecondary = Color(0xFF64748B)
    val surfaceMuted = Color(0xFFF4F7F9)
    val dangerRed = Color(0xFFDC2626)
    val warnAmber = Color(0xFFB45309)

    val titleText = when (inspected.riskLevel) {
        LinkRiskLevel.SUSPICIOUS_LOOKALIKE -> "Suspicious link"
        LinkRiskLevel.UNENCRYPTED_HTTP -> "Unencrypted link"
        LinkRiskLevel.SAFE_HTTPS -> "Open ${inspected.rootDomain}?"
    }
    val titleColor = when (inspected.riskLevel) {
        LinkRiskLevel.SUSPICIOUS_LOOKALIKE -> dangerRed
        LinkRiskLevel.UNENCRYPTED_HTTP -> warnAmber
        LinkRiskLevel.SAFE_HTTPS -> textPrimary
    }
    val subtitleText = when (inspected.riskLevel) {
        LinkRiskLevel.SUSPICIOUS_LOOKALIKE ->
            "Check the web address carefully before opening this link."
        LinkRiskLevel.UNENCRYPTED_HTTP ->
            "This website uses an unencrypted HTTP connection."
        LinkRiskLevel.SAFE_HTTPS ->
            "Make sure you trust this site before opening it in your browser."
    }

    val openButtonText = when (inspected.riskLevel) {
        LinkRiskLevel.SUSPICIOUS_LOOKALIKE -> "Open anyway"
        LinkRiskLevel.UNENCRYPTED_HTTP -> "Continue"
        LinkRiskLevel.SAFE_HTTPS -> "Open link"
    }
    val openButtonColor = if (inspected.riskLevel == LinkRiskLevel.SUSPICIOUS_LOOKALIKE) dangerRed else primaryTeal
    val effectiveUrl = inspected.effectiveUrl(stripTrackers)
    val shownSuffix = if (stripTrackers) inspected.suffixAfterRootClean else inspected.suffixAfterRootRaw

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFFCBD5E1))
            )
        }
    ) {
        SecureModalWindowEffect()
        val metrics = LithoqMetrics
        Column(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .responsiveMaxWidth(metrics.maxSheetWidth)
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 4.dp, bottom = 22.dp)
        ) {
            Text(
                text = titleText,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                color = titleColor
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = subtitleText,
                fontSize = 13.sp,
                color = textSecondary,
                lineHeight = 18.sp
            )

            Spacer(modifier = Modifier.height(14.dp))

            // Full URL Preview with bold root-domain emphasis (Zero icons)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = surfaceMuted,
                modifier = Modifier.fillMaxWidth()
            ) {
                val annotatedUrl = remember(inspected, shownSuffix) {
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = textSecondary)) {
                            append(inspected.prefixBeforeRoot)
                        }
                        withStyle(
                            SpanStyle(
                                color = textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                background = primaryTeal.copy(alpha = 0.14f)
                            )
                        ) {
                            append(inspected.rootDomain)
                        }
                        withStyle(SpanStyle(color = textSecondary)) {
                            append(shownSuffix)
                        }
                    }
                }
                Text(
                    text = annotatedUrl,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                )
            }

            inspected.riskReason?.let { reason ->
                Spacer(modifier = Modifier.height(10.dp))
                val (boxBg, boxText) = when (inspected.riskLevel) {
                    LinkRiskLevel.SUSPICIOUS_LOOKALIKE ->
                        Color(0xFFFEF2F2) to Color(0xFF991B1B)
                    LinkRiskLevel.UNENCRYPTED_HTTP ->
                        Color(0xFFFFFBEB) to Color(0xFF92400E)
                    LinkRiskLevel.SAFE_HTTPS ->
                        tealSoft to tealDark
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = boxBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = reason,
                        fontSize = 12.sp,
                        color = boxText,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                }
            }

            if (inspected.removedTrackers.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tealSoft,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { stripTrackers = !stripTrackers }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "Strip tracking tags (${inspected.removedTrackers.size} found)",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = tealDark
                            )
                            val paramList = inspected.removedTrackers.joinToString(", ")
                            Text(
                                text = if (stripTrackers) "Removing $paramList" else "Keeping $paramList",
                                fontSize = 11.sp,
                                color = primaryTeal
                            )
                        }
                        Switch(
                            checked = stripTrackers,
                            onCheckedChange = { stripTrackers = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = primaryTeal,
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = Color(0xFFCBD5E1),
                                uncheckedBorderColor = Color.Transparent
                            )
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = surfaceMuted,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "External sites can see your IP address and browser details once you leave the app.",
                    fontSize = 12.sp,
                    color = Color(0xFF475569),
                    lineHeight = 17.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        SovereignLinkInspector.copyCleanLinkToClipboard(context, inspected.cleanUrl)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = surfaceMuted,
                        contentColor = textPrimary
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 46.dp)
                ) {
                    Text(
                        text = "Copy link",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textPrimary,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = {
                        onDismiss()
                        SovereignLinkInspector.openUrlInExternalBrowser(context, effectiveUrl)
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = openButtonColor),
                    modifier = Modifier
                        .weight(1.25f)
                        .heightIn(min = 46.dp)
                ) {
                    Text(
                        text = openButtonText,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
            }

            if (onJumpToMessage != null) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = {
                        onDismiss()
                        onJumpToMessage()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (!chatName.isNullOrBlank()) {
                            "View in $chatName"
                        } else {
                            "View in chat"
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryTeal
                    )
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Stay in Lithoq",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = textSecondary
                )
            }
        }
    }
}
