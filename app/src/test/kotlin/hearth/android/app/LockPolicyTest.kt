package hearth.android.app

import hearth.android.app.lock.AppLock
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

    @Test fun `the timeout may change while the app runs`() {
        var timeout = 15 * 60_000L
        val p = LockPolicy { timeout }
        p.onUnlocked(); p.onBackground(0)
        timeout = 2 * 60 * 60_000L
        assertFalse(p.shouldLockOnForeground(now = 60 * 60_000L, enabled = true))   // an hour away, the timeout now 2 hours
        timeout = 15 * 60_000L
        assertTrue(p.shouldLockOnForeground(now = 60 * 60_000L, enabled = true))
    }

    @Test fun `the hidden lock asks at once whatever the time, and notifications know the app is locked`() {
        var now = 1_000L; var code = true
        val lock = AppLock(LockPolicy(15 * 60_000L), enabled = { code }, clock = { now })
        assertTrue("a cold process counts as locked for notifications", lock.isLockedNow())
        lock.onForeground(); assertTrue(lock.locked.value)
        lock.unlocked(); assertFalse(lock.locked.value); assertFalse(lock.isLockedNow())
        lock.onBackground(); now += 14 * 60_000L; assertFalse("inside the timeout", lock.isLockedNow())
        now += 2 * 60_000L; assertTrue("past the timeout", lock.isLockedNow())
        lock.onForeground(); assertTrue(lock.locked.value)
        lock.unlocked(); now += 1_000; lock.lockNow()
        assertTrue(lock.locked.value); assertTrue(lock.isLockedNow())
        lock.unlocked(); assertFalse(lock.isLockedNow())
        code = false; assertFalse("no code, nothing is ever locked", lock.isLockedNow())
    }

    @Test fun `a long time in the foreground is not time away`() {
        var now = 0L
        val lock = AppLock(LockPolicy(15 * 60_000L), enabled = { true }, clock = { now })
        lock.onForeground(); lock.unlocked()
        lock.onBackground(); now += 60_000; lock.onForeground()          // back after a minute: kept open
        now += 3 * 60 * 60_000L                                          // three hours of use in front
        assertFalse(lock.isLockedNow())
    }
}
