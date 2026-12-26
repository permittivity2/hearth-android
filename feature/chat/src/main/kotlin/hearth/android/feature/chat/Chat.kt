package hearth.android.feature.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import hearth.android.core.api.AbilityIndex
import hearth.android.core.ui.EmptyState

/**
 * The place kept for chat (`2026-12-19_feature_comms-hub`): the tab appears when the suite's ability index lists
 * a `chat` family; the client behind it is written when the server has a design. Nothing here talks to the API yet.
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(repo: ChatRepository, modifier: Modifier = Modifier) {
    val abilities = repo.abilities()
    Scaffold(modifier = modifier, topBar = { TopAppBar(title = { Text("Chat") }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            EmptyState(
                title = "Chat is on its way",
                detail = if (abilities.isEmpty()) "This suite does not offer chat yet." else "This suite lists ${abilities.size} chat abilities (${abilities.joinToString()}); this app's client for them comes with a later release.",
                icon = Icons.AutoMirrored.Filled.Chat,
            )
        }
    }
}
