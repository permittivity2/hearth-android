package hearth.android.app

import hearth.android.app.lock.LockPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockPolicyTest {
    private val fiveMinutes = 5 * 60_000L

    @Test fun `a cold start asks, a short trip to the background does not, five minutes away does`() {
        val p = LockPolicy(fiveMinutes)
        assertTrue(p.shouldLockOnForeground(now = 1_000, enabled = true))
        p.onUnlocked()
        assertFalse(p.shouldLockOnForeground(now = 2_000, enabled = true))
        p.onBackground(now = 10_000)
        assertFalse(p.shouldLockOnForeground(now = 10_000 + fiveMinutes - 1, enabled = true))
        assertTrue(p.shouldLockOnForeground(now = 10_000 + fiveMinutes, enabled = true))
        p.onUnlocked()
        assertFalse(p.shouldLockOnForeground(now = 10_000 + fiveMinutes + 1, enabled = true))
    }

    @Test fun `the lock turned off never asks`() {
        val p = LockPolicy(fiveMinutes)
        assertFalse(p.shouldLockOnForeground(now = 1_000, enabled = false))
        p.onBackground(0); assertFalse(p.shouldLockOnForeground(now = 10 * fiveMinutes, enabled = false))
    }

    @Test fun `the settings' poll labels`() {
        org.junit.Assert.assertEquals("Off", Settings.pollLabel(0))
        org.junit.Assert.assertEquals("Every 15 minutes", Settings.pollLabel(15))
        org.junit.Assert.assertEquals("Every hour", Settings.pollLabel(60))
    }
}
