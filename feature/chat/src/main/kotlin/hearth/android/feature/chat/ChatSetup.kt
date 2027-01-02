package hearth.android.feature.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The words of first use (Vault model: chat is private for everyone and asks for nothing). */
object SetupWords {
    const val TITLE = "Private chat"
    fun sentence(realmName: String) = "Only the people in a chat can read it. Not even $realmName."
    const val BUTTON = "Set up chat"
    const val OTHER_DEVICE = "Your account already has chat on another browser or app. Linking a new device to it comes in a later version: setting up here makes a new chat identity, and the people you chat with will see your safety number change. Your other chat devices are removed from your account: they stop getting messages, and what they hold cannot be read here."
    const val OTHER_DEVICE_ACK = "I understand: start a new chat identity here"
}

/** First use: one sentence and one button. Nothing is typed, chosen or written down. */
@Composable
fun SetupScreen(session: ChatSession, existing: Boolean) {
    val scope = rememberCoroutineScope()
    var ackExisting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-setup"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (existing) WarningCard {
            Text(SetupWords.OTHER_DEVICE)
            CheckRow(ackExisting, { ackExisting = it }, SetupWords.OTHER_DEVICE_ACK, "ack-existing")
        }
        Text(SetupWords.TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() }.testTag("setup-title"))
        Text(SetupWords.sentence(session.realmLabel()), modifier = Modifier.testTag("setup-sentence"))
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("setup-go"), onClick = {
            if (existing && !ackExisting) { error = "Tick the box about your other chat device first."; return@Button }
            busy = true; error = null
            scope.launch { try { session.create() } catch (e: Throwable) { error = e.chatWords(); busy = false } }
        }) { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(SetupWords.BUTTON) }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("setup-error").semantics { liveRegion = LiveRegionMode.Assertive }) }
    }
}
