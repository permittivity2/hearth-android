package hearth.android.app.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import hearth.android.core.api.Space
import hearth.android.core.api.SpaceUse
import hearth.android.core.ui.describeAge
import hearth.android.core.ui.parseStamp
import java.util.Locale

/** The words of "Your space" (0.9.0): sizes in binary units as the suite's pages say them ("100 GB" is 102,400 MB). */
object SpaceText {
    private const val MIB = 1024L * 1024

    fun size(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB", "PB")
        var v = bytes.toDouble(); var i = -1
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        val n = if (v >= 100 || v == Math.floor(v)) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.1f", v)
        return "$n ${units[i]}"
    }

    /** "4.2 GB of 100 GB", "4.2 GB · No limit", "Not counted yet". */
    fun line(u: SpaceUse): String {
        val used = u.usedBytes ?: return "Not counted yet"
        val limit = u.limitMb ?: 0
        return if (u.unlimited || limit <= 0) "${size(used)} · No limit" else "${size(used)} of ${size(limit * MIB)}"
    }

    /** "53 messages · your own limit · counted 5 minutes ago" (the parts known). */
    fun detail(u: SpaceUse, now: Long = System.currentTimeMillis()): String = listOfNotNull(
        u.messages?.let { if (it == 1L) "1 message" else "$it messages" },
        u.files?.let { if (it == 1L) "1 file" else "$it files" },
        if (u.unlimited) null else if (u.ownLimit) "your own limit" else "the suite's default limit",
        if (u.over) "over the limit" else null,
        parseStamp(u.countedAt)?.let { "counted " + describeAge(it.toEpochMilli(), now) },
    ).joinToString(" · ")

    /** How full, 0..1 (null with no limit or no count yet). */
    fun fraction(u: SpaceUse): Float? {
        val used = u.usedBytes ?: return null
        val limit = u.limitMb ?: 0
        if (u.unlimited || limit <= 0) return null
        return (used.toDouble() / (limit * MIB)).toFloat().coerceIn(0f, 1f)
    }
}

/** Mail and drive use against their limits: a bar each, in plain words. */
@Composable
fun SpaceSection(space: Space) {
    listOfNotNull(space.mail?.let { "Mail" to it }, space.drive?.let { "Drive" to it }).forEach { (label, u) ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("space-${label.lowercase()}")) {
            Row { Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f)); Text(SpaceText.line(u), style = MaterialTheme.typography.bodyMedium) }
            val f = SpaceText.fraction(u)
            LinearProgressIndicator(progress = { f ?: 0f }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).height(6.dp),
                color = if (u.over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Text(SpaceText.detail(u), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
