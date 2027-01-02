package hearth.android.feature.chat

import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

/** Steps of first use for the device tests. */
fun AndroidComposeTestRule<*, *>.waitForTag(tag: String, ms: Long = 30_000) = waitUntil(ms) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

/** First use: the one screen, its one button (and the box about another device, when the test realm still holds an identity). */
fun AndroidComposeTestRule<*, *>.runSetup() {
    waitForTag("chat-setup")
    if (onAllNodesWithTag("ack-existing").fetchSemanticsNodes().isNotEmpty()) onNodeWithTag("ack-existing").performScrollTo().performClick()
    onNodeWithTag("setup-go").performScrollTo().performClick()
}
