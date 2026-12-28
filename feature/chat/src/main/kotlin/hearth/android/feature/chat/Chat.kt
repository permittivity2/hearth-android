package hearth.android.feature.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import hearth.android.core.api.AbilityIndex
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * The place kept for chat (`2026-12-19_feature_comms-hub`): since 0.5.0 the Chat tab is always there and says when
 * chat comes; the client behind it is written when the server has a design. Nothing here talks to the API yet.
 */
interface ChatRepository {
    /** The chat abilities the suite lists, for the day the client is written against them. */
    fun abilities(): List<String>

    companion object {
        /** A repository over the index: knows what the suite offers, does nothing with it yet. */
        fun stub(index: () -> AbilityIndex): ChatRepository = object : ChatRepository {
            override fun abilities(): List<String> = index().family("chat").map { it.id }
        }
    }
}

/** What the Chat page says until chat is built (Gardner, 2026-12-28). */
const val CHAT_COMING = "Coming end of Q1 2027 or before"

/** The Chat page: the bar (title + the invite box, as on every top-level screen) and one line, nothing else. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(modifier: Modifier = Modifier, invites: hearth.android.core.ui.InviteBoxModel? = null) {
    Scaffold(modifier = modifier, topBar = { TopAppBar(title = { Text("Chat") }, actions = { invites?.let { hearth.android.core.ui.InviteAction(it) } }) }) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(CHAT_COMING, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.testTag("chat-coming"))
        }
    }
}
