package hearth.android.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * A tap on the bottom tab that is on the screen already (0.10.0): the home bar counts it per tab, and the tab's root
 * screen answers by scrolling to the top (the drive also goes back to its top folder).
 */
class TabReselect {
    private val counts = mutableStateMapOf<String, Int>()
    fun count(key: String): Int = counts[key] ?: 0
    fun bump(key: String) { counts[key] = count(key) + 1 }
}

val LocalTabReselect = staticCompositionLocalOf<TabReselect?> { null }

/** Runs [action] each time the tab [key] is tapped again while it is on the screen; never on the first composition. */
@Composable
fun OnTabReselect(key: String, action: suspend () -> Unit) {
    val r = LocalTabReselect.current ?: return
    val c = r.count(key)
    var last by remember { mutableIntStateOf(c) }
    LaunchedEffect(c) { if (c != last) { last = c; action() } }
}
