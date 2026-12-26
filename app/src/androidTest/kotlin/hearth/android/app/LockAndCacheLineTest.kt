package hearth.android.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.app.lock.LockScreen
import hearth.android.core.ui.CacheAgeLine
import hearth.android.core.ui.HearthTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The lock screen and the cache-age line, on the emulator. */
@RunWith(AndroidJUnit4::class)
class LockAndCacheLineTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theLockScreenAsksByItselfAndOnTheButton() {
        var asked = 0
        compose.setContent { HearthTheme { LockScreen("Hearth", "example.com", onUnlock = { asked++ }, problem = null) } }
        compose.onNodeWithTag("lock-screen").assertIsDisplayed()
        compose.onNodeWithText("example.com").assertIsDisplayed()
        compose.waitForIdle()
        assertEquals(1, asked)
        compose.onNodeWithTag("unlock").performClick()
        assertEquals(2, asked)
    }

    @Test fun theLockScreenShowsTheProblem() {
        compose.setContent { HearthTheme { LockScreen("Hearth", null, onUnlock = {}, problem = "Too many attempts. Try again later.") } }
        compose.onNodeWithText("Too many attempts. Try again later.").assertIsDisplayed()
    }

    @Test fun theCacheAgeLineSaysWhereTheRowsCameFrom() {
        val now = System.currentTimeMillis()
        compose.setContent { HearthTheme { CacheAgeLine(fetchedAt = now - 4 * 60_000, refreshing = true, failed = null) } }
        compose.onNodeWithText("From this phone, as of 4 min ago. Refreshing").assertIsDisplayed()
    }

    @Test fun theCacheAgeLineCarriesTheFailure() {
        val now = System.currentTimeMillis()
        compose.setContent { HearthTheme { CacheAgeLine(fetchedAt = now - 2 * 3_600_000, refreshing = false, failed = "no connection") } }
        compose.onNodeWithText("Showing what was here 2 h ago: no connection").assertIsDisplayed()
    }
}
