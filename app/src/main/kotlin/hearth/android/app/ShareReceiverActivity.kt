package hearth.android.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import hearth.android.core.api.userMessage
import hearth.android.core.ui.HearthTheme
import hearth.android.core.ui.Skin
import hearth.android.core.ui.formatBytes
import hearth.android.feature.drive.DriveFolderPicker
import hearth.android.feature.drive.DriveRepository
import hearth.android.feature.drive.DriveViewModel
import kotlinx.coroutines.launch

/** "Send to Hearth drive" in the system share sheet: pick a folder, the files go up, done. */
class ShareReceiverActivity : ComponentActivity() {
    private var progress by mutableStateOf<Pair<Long, Long>?>(null)
    private var problem by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = HearthApp.graph(this)
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            else -> emptyList()
        }
        // text with no file (a link, a passage from a page): it can become a note
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { uris.isEmpty() && it.isNotBlank() }
        val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        setContent {
            val look by HearthApp.graph(this).settings.state.collectAsState()
            HearthTheme(accent = Skin.parseAccent(BuildConfig.HEARTH_ACCENT), darkTheme = look.theme.isDark(androidx.compose.foundation.isSystemInDarkTheme())) {
                when {
                    !graph.sessions.isSignedIn -> Message("Sign in to ${graph.appName} first, then share again.")
                    sharedText != null -> SaveAsNote(sharedText, sharedSubject)
                    uris.isEmpty() -> Message("Nothing to upload: the share carried no file.")
                    progress != null -> Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                        val (done, total) = progress!!
                        Text("Uploading ${uris.size} file(s)", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(progress = { if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(8.dp))
                        Text("${formatBytes(done)} of ${formatBytes(total)}", style = MaterialTheme.typography.labelSmall)
                        problem?.let { Spacer(Modifier.height(16.dp)); Text(it, color = MaterialTheme.colorScheme.error); Button(onClick = { finish() }, modifier = Modifier.padding(top = 12.dp)) { Text("Close") } }
                    }
                    else -> DriveFolderPicker(graph.drive, graph.downloader, title = "Send ${uris.size} file(s) to", onPick = { folderId, name -> upload(graph.drive, folderId, name, uris) }, onCancel = { finish() })
                }
            }
        }
    }

    private fun upload(repo: DriveRepository, folderId: Long?, folderName: String, uris: List<Uri>) {
        lifecycleScope.launch {
            val parts = uris.map { DriveViewModel.partOf(contentResolver, it) }
            val total = parts.sumOf { if (it.size > 0) it.size else 0L }
            progress = 0L to total
            var before = 0L
            var uploaded = 0
            try {
                val (big, small) = parts.partition { repo.needsChunks(it) }
                for (p in big) {
                    if (!repo.hasChunkedUploads) { problem = repo.tooBig(p); before += p.size; continue }
                    repo.uploadChunked(folderId, p) { done, _ -> progress = (before + done) to total }
                    before += p.size; uploaded += 1
                }
                for (batch in DriveRepository.batches(small)) {
                    val r = repo.upload(folderId, batch) { done, _ -> progress = (before + done) to total }
                    before += batch.sumOf { if (it.size > 0) it.size else 0L }
                    uploaded += r.uploaded
                }
                Toast.makeText(this@ShareReceiverActivity, "$uploaded file(s) uploaded to $folderName", Toast.LENGTH_LONG).show()
                finish()
            } catch (e: Throwable) {
                problem = e.userMessage()
            }
        }
    }

    private var saving by mutableStateOf(false)

    /** Text shared into the app: shown, then saved as a new note (`notes-create`). */
    @androidx.compose.runtime.Composable
    private fun SaveAsNote(text: String, subject: String?) {
        val (title, body) = hearth.android.feature.notes.NoteShare.fromShared(text, subject)
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            Text("Save as a note", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(4.dp))
            Text(body.take(600), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 12)
            problem?.let { Spacer(Modifier.height(12.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(20.dp))
            androidx.compose.foundation.layout.Row {
                Button(onClick = { saveNote(title, body) }, enabled = !saving) { Text(if (saving) "Saving" else "Save note") }
                Spacer(Modifier.width(12.dp))
                androidx.compose.material3.TextButton(onClick = { finish() }) { Text("Cancel") }
            }
        }
    }

    private fun saveNote(title: String, body: String) {
        val graph = HearthApp.graph(this)
        saving = true; problem = null
        lifecycleScope.launch {
            runCatching { graph.notes.create(title, body) }
                .onSuccess { Toast.makeText(this@ShareReceiverActivity, "Saved as a note: $title", Toast.LENGTH_LONG).show(); finish() }
                .onFailure { e -> saving = false; problem = e.userMessage() }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Message(text: String) {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(16.dp))
            Button(onClick = { finish() }) { Text("Close") }
        }
    }
}
