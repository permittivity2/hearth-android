package hearth.android.feature.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.rememberCoroutineScope

/** The reset screen (deck 9.5): one sentence, one button. The store and this phone's key are already erased when it shows. */
@Composable
fun ResetScreen(session: ChatSession) {
    val scope = rememberCoroutineScope()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-reset"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(ResetWords.BODY, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() }.testTag("reset-body"))
        Button(onClick = { scope.launch { session.acceptReset() } }, modifier = Modifier.fillMaxWidth().testTag("reset-go")) { Text(ResetWords.BUTTON) }
    }
}
