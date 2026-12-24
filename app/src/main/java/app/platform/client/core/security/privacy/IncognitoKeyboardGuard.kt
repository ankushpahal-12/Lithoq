package app.platform.client.core.security.privacy

import android.os.Build
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure JVM policy for Android Incognito Keyboard enforcement (`IME_FLAG_NO_PERSONALIZED_LEARNING`
 * and `IME_FLAG_NO_EXTRACT_UI`), verified against Android SDK constants.
 */
object IncognitoKeyboardPolicy {
    const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x01000000
    const val IME_FLAG_NO_EXTRACT_UI = 0x10000000

    const val TYPE_MASK_CLASS = 0x0000000F
    const val TYPE_MASK_VARIATION = 0x00000FF0
    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_CLASS_NUMBER = 0x00000002
    const val TYPE_TEXT_VARIATION_PASSWORD = 0x00000080
    const val TYPE_TEXT_VARIATION_VISIBLE_PASSWORD = 0x00000090
    const val TYPE_TEXT_VARIATION_WEB_PASSWORD = 0x000000E0
    const val TYPE_NUMBER_VARIATION_PASSWORD = 0x00000010
    const val TYPE_TEXT_FLAG_AUTO_COMPLETE = 0x00010000

    /**
     * Enables incognito keyboard flags (`IME_FLAG_NO_PERSONALIZED_LEARNING` and optionally
     * `IME_FLAG_NO_EXTRACT_UI`) while preserving all existing IME action/enter bits.
     */
    fun enforceIncognitoImeOptions(
        imeOptions: Int,
        blockLandscapeExtractUi: Boolean = true
    ): Int {
        var updated = imeOptions or IME_FLAG_NO_PERSONALIZED_LEARNING
        if (blockLandscapeExtractUi) {
            updated = updated or IME_FLAG_NO_EXTRACT_UI
        }
        return updated
    }

    fun isIncognitoLearningBlocked(imeOptions: Int): Boolean {
        return (imeOptions and IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
    }

    fun isLandscapeExtractUiBlocked(imeOptions: Int): Boolean {
        return (imeOptions and IME_FLAG_NO_EXTRACT_UI) != 0
    }

    fun isPasswordOrSecretInputType(inputType: Int): Boolean {
        val inputClass = inputType and TYPE_MASK_CLASS
        val variation = inputType and TYPE_MASK_VARIATION
        return when (inputClass) {
            TYPE_CLASS_TEXT -> variation == TYPE_TEXT_VARIATION_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == TYPE_TEXT_VARIATION_WEB_PASSWORD

            TYPE_CLASS_NUMBER -> variation == TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /**
     * Strips `TYPE_TEXT_FLAG_AUTO_COMPLETE` from password/PIN fields while leaving normal
     * conversation composers' spelling/composition flags intact.
     */
    fun hardenInputType(inputType: Int): Int {
        return if (isPasswordOrSecretInputType(inputType)) {
            inputType and TYPE_TEXT_FLAG_AUTO_COMPLETE.inv()
        } else {
            inputType
        }
    }

    fun applyToEditorInfo(
        outAttributes: EditorInfo,
        blockLandscapeExtractUi: Boolean = true
    ) {
        outAttributes.imeOptions = enforceIncognitoImeOptions(
            imeOptions = outAttributes.imeOptions,
            blockLandscapeExtractUi = blockLandscapeExtractUi
        )
        outAttributes.inputType = hardenInputType(outAttributes.inputType)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            isPasswordOrSecretInputType(outAttributes.inputType)
        ) {
            runCatching { outAttributes.isStylusHandwritingEnabled = false }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            runCatching { outAttributes.isWritingToolsEnabled = false }
        }
    }
}

/**
 * Process-wide Compose [PlatformTextInputInterceptor] enforcing incognito IME attributes on
 * every Compose text input session without restarting active keyboard connections on recomposition.
 */
@OptIn(ExperimentalComposeUiApi::class)
object LithoqIncognitoPlatformTextInputInterceptor : PlatformTextInputInterceptor {

    private val hardenedInputSessionCount = AtomicInteger(0)

    fun getHardenedInputSessionCount(): Int = hardenedInputSessionCount.get()

    override suspend fun interceptStartInputMethod(
        request: PlatformTextInputMethodRequest,
        nextHandler: PlatformTextInputSession
    ): Nothing {
        val incognitoRequest = object : PlatformTextInputMethodRequest {
            override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                val connection = request.createInputConnection(outAttributes)
                IncognitoKeyboardPolicy.applyToEditorInfo(outAttributes)
                hardenedInputSessionCount.incrementAndGet()
                return connection
            }
        }
        nextHandler.startInputMethod(incognitoRequest)
    }
}

/**
 * Wraps UI trees inside an incognito-keyboard scope so OEM/third-party keyboards receive
 * `IME_FLAG_NO_PERSONALIZED_LEARNING` and `IME_FLAG_NO_EXTRACT_UI` for every text field.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun IncognitoKeyboardScope(
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    if (enabled) {
        InterceptPlatformTextInput(
            interceptor = LithoqIncognitoPlatformTextInputInterceptor,
            content = content
        )
    } else {
        content()
    }
}
