package hearth.android.feature.chat

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.core.ui.HearthTheme
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The setup's second step on an account with a second factor (hearthd 0.144.0): the code box, a wrong code, the right one. */
@RunWith(AndroidJUnit4::class)
class CodeScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val run = "k" + System.nanoTime()
    private val cleanups = mutableListOf<() -> Unit>()
    @After fun cleanup() { cleanups.forEach { runCatching(it) } }
    private fun waitTag(tag: String, ms: Long = 30_000) = compose.waitUntil(ms) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    @Test fun theCodeBoxAppearsWhenTheRelayAsks() {
        val base = RelayRig.need()
        val me = "ann-$run@example.com"
        val s = ChatSession(RelayRig.context, "example.com", addressOf = { me }, marks = MemMarksA(), apiBase = base, liveUrl = "ws://127.0.0.1:1/api/live",
            http = { RelayRig.httpAnswering(me) { r ->
                if (r.method == "PUT" && r.url.encodedPath.endsWith("/identity")) {
                    val b = RelayRig.bodyOf(r)
                    when {
                        b.contains("\"code\":\"123456\"") -> null
                        b.contains("\"code\"") -> 403 to """{"error":"that code is not right","reason":"wrong","needs":"code"}"""
                        else -> 403 to """{"error":"a second factor confirms a new chat identity","reason":"missing","needs":"code"}"""
                    }
                } else null
            } })
        cleanups.add { s.close(); ChatFiles.erase(RelayRig.context, "example.com", me) }
        compose.setContent { HearthTheme { ChatRoot(s) } }
        waitTag("chat-setup")
        compose.onNodeWithTag("kind-pin").performScrollTo().performClick()
        compose.onNodeWithTag("passcode-1").performScrollTo().performTextInput("402917")
        compose.onNodeWithTag("passcode-2").performScrollTo().performTextInput("402917")
        compose.onNodeWithTag("ack-forget").performScrollTo().performClick()
        compose.onNodeWithTag("setup-go").performScrollTo().performClick()
        waitTag("code-screen")
        compose.onNodeWithTag("code-input").performTextInput("000000")
        compose.onNodeWithTag("code-go").performClick()
        waitTag("code-error")
        compose.onNodeWithTag("code-input").performTextInput("123456")
        compose.onNodeWithTag("code-go").performClick()
        waitTag("chat-new")
    }
}
