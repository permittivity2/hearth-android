package hearth.android.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import hearth.android.app.onboarding.OnboardingScreen
import hearth.android.core.ui.HearthTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The onboarding's three ways in: scan, open a link, type the suite. Runs on the emulator (connectedDebugAndroidTest). */
@RunWith(AndroidJUnit4::class)
class OnboardingTest {
    @get:Rule val compose = createComposeRule()

    @Test fun threeWaysInAreOffered() {
        compose.setContent { HearthTheme { OnboardingScreen(defaultBaseDomain = "") { } } }
        compose.onNodeWithText("Scan the QR code").assertIsDisplayed()
        compose.onNodeWithText("Open your connect link").assertIsDisplayed()
        compose.onNodeWithText("Type your suite").assertIsDisplayed()
        compose.onNodeWithTag("scan").assertIsEnabled()
        compose.onNodeWithTag("open-link").assertIsNotEnabled()
        compose.onNodeWithTag("continue").assertIsNotEnabled()
    }

    @Test fun typingTheSuiteConnects() {
        var target: ConnectTarget? = null
        compose.setContent { HearthTheme { OnboardingScreen(defaultBaseDomain = "") { target = it } } }
        compose.onNodeWithTag("domain").performTextInput("https://Example.COM/")
        compose.onNodeWithTag("email").performTextInput("you@example.com")
        compose.onNodeWithTag("continue").assertIsEnabled().performClick()
        assertEquals(ConnectTarget("example.com", "you@example.com"), target)
    }

    @Test fun aPastedLinkConnectsAndNoiseIsRefused() {
        var target: ConnectTarget? = null
        compose.setContent { HearthTheme { OnboardingScreen(defaultBaseDomain = "") { target = it } } }
        compose.onNodeWithTag("link").performTextInput("not a link")
        compose.onNodeWithTag("open-link").performClick()
        compose.onNodeWithTag("problem").assertIsDisplayed()
        assertEquals(null, target)
        compose.onNodeWithTag("link").performTextInput("")
    }

    @Test fun aConnectLinkParses() {
        assertEquals(ConnectTarget("example.com", "you@example.com"), ConnectLink.parse("https://account.example.com/app/connect?u=you%40example.com"))
        assertEquals(ConnectTarget("example.com", null), ConnectLink.parse("https://account.example.com/app/connect"))
        assertEquals(ConnectTarget("example.com", "you@example.com"), ConnectLink.parse("hearth://connect?bd=example.com&u=you@example.com"))
        assertEquals(null, ConnectLink.parse("https://example.com/other"))
        assertEquals(null, ConnectLink.parse("https://www.example.com/app/connect"))
        assertEquals(null, ConnectLink.parse("hearth://other?bd=example.com"))
    }

    @Test fun aDefaultSuiteIsPrefilled() {
        compose.setContent { HearthTheme { OnboardingScreen(defaultBaseDomain = "example.org") { } } }
        compose.onNodeWithTag("continue").assertIsEnabled()
    }
}
