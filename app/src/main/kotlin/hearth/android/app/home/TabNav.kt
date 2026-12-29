package hearth.android.app.home

import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination

/**
 * The bottom bar's taps (0.10.0, Gardner's "bad user experience" of 0.9.0): a tab always opens at its root screen --
 * never at the message, note or page that was open when the person left it -- and keeps that root's own state (the
 * list's scroll, the drive's folder) while it is away. A tap on the tab on the screen goes back to its root.
 *
 * The routes are the tabs' root routes ("mail", "drive", ...); [current] is the tab lit now (null: none).
 */
internal object TabNav {
    fun inStack(nav: NavController, route: String): Boolean = runCatching { nav.getBackStackEntry(route) }.isSuccess

    /** Answers true when [target] was the tab on the screen (a re-tap): the caller scrolls its root to the top. */
    fun go(nav: NavController, target: String, current: String?): Boolean {
        val start = nav.graph.findStartDestination()
        if (target == current) {
            if (inStack(nav, target)) nav.popBackStack(target, inclusive = false)
            else nav.navigate(target) { popUpTo(start.id); launchSingleTop = true }
            return true
        }
        // the tab being left goes back to its root first, so what is kept of it is its root alone
        var keep = false
        if (current != null && current != start.route && inStack(nav, current)) {
            nav.popBackStack(current, inclusive = false)
            keep = nav.previousBackStackEntry?.destination?.id == start.id
        }
        nav.navigate(target) {
            popUpTo(start.id) { saveState = keep }
            launchSingleTop = true
            // the start tab (Mail) is never popped, so it has nothing to restore -- and restoring "into" it brought
            // back the screens that had been over it (0.9.0's bug)
            restoreState = target != start.route
        }
        return false
    }
}
