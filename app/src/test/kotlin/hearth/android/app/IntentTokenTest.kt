package hearth.android.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** (13) The notification actions of the exported MainActivity count only with this install's token. */
class IntentTokenTest {
    @Test fun onlyOurTokenMatches() {
        val ours = "0f1e2d3c4b5a69788796a5b4c3d2e1f00f1e2d3c4b5a6978"
        assertTrue(IntentToken.matches(ours, ours))
        assertFalse(IntentToken.matches(null, ours))
        assertFalse(IntentToken.matches("", ours))
        assertFalse(IntentToken.matches(ours.dropLast(1) + "9", ours))
        assertFalse("an empty token of ours never matches", IntentToken.matches("", ""))
    }
}
