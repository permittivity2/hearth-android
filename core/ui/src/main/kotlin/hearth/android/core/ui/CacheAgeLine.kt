package hearth.android.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * The line under a list's bar that says where the rows came from: "From this phone, as of 4 min ago" while the
 * cache shows and the suite is being asked, "Updated just now" once it answered, "Showing what was here 2 h ago:
 * <the API's sentence>" when the refresh failed. Nothing when there is no cache and no refresh.
 */
@Composable
fun CacheAgeLine(fetchedAt: Long?, refreshing: Boolean, failed: String?, modifier: Modifier = Modifier) {
    if (fetchedAt == null && !refreshing) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(fetchedAt) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val age = describeAge(fetchedAt, now)
    val text = when {
        failed != null && fetchedAt != null -> "Showing what was here $age: $failed"
        refreshing && fetchedAt != null -> "From this phone, as of $age. Refreshing"
        refreshing -> "Asking the suite"
        else -> "Updated $age"
    }
    val stale = failed != null
    Row(
        modifier.fillMaxWidth().background(if (stale) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp, vertical = 4.dp).testTag("cache-age"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (refreshing) { CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp); Spacer(Modifier.size(8.dp)) }
        Text(text, style = MaterialTheme.typography.labelSmall, color = if (stale) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
    }
}
