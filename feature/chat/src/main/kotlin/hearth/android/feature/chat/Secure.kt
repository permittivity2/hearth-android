package hearth.android.feature.chat

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

/**
 * While a chat screen is shown: FLAG_SECURE on the window (no screenshot, no screen recording, a blank thumbnail in
 * Recents) and autofill kept away from every field (the composer, the passcode, the addresses). Both are put back as
 * they were when chat leaves the screen. One per chat root (the flag is the window's, not the screen's).
 */
@Composable
fun SecureChatWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        val activity = view.context.findActivity()
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = view.rootView
        val before = root.importantForAutofill
        root.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            root.importantForAutofill = before
        }
    }
}

/**
 * Every text field inside asks the keyboard not to learn from what is typed (IME_FLAG_NO_PERSONALIZED_LEARNING: no
 * suggestions dictionary, no typing history kept by the keyboard app) -- the composer above all.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun NoPersonalizedLearning(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, nextHandler ->
            val modified = object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                    val ic = request.createInputConnection(outAttributes)
                    outAttributes.imeOptions = outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                    return ic
                }
            }
            nextHandler.startInputMethod(modified)
        },
    ) { content() }
}
