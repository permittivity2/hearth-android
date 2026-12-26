package hearth.android.app.lock

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * When the app asks for the unlock: at a cold start, and when it comes back to the foreground after more than
 * [lockAfterMillis] in the background. Pure, so the rule is tested without a device.
 */
class LockPolicy(private val lockAfterMillis: Long) {
    /** When the app last went to the background; null = it has not yet, or it was unlocked since. */
    var backgroundedAt: Long? = null
        private set
    /** Whether the person unlocked once in this process. */
    var unlockedOnce: Boolean = false
        private set

    fun onBackground(now: Long) { backgroundedAt = now }

    /** Coming to the foreground: should the lock show? */
    fun shouldLockOnForeground(now: Long, enabled: Boolean): Boolean {
        if (!enabled) return false
        if (!unlockedOnce) return true
        val away = backgroundedAt ?: return false
        return now - away >= lockAfterMillis
    }

    fun onUnlocked() { unlockedOnce = true; backgroundedAt = null }
}

/** The lock's state for the UI: locked or not, and whether the device can lock at all. */
class AppLock(private val policy: LockPolicy, private val enabled: () -> Boolean, private val clock: () -> Long = { System.currentTimeMillis() }) {
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** The process started or the app came forward. */
    fun onForeground() { if (policy.shouldLockOnForeground(clock(), enabled())) _locked.value = true }
    fun onBackground() { policy.onBackground(clock()) }
    fun unlocked() { policy.onUnlocked(); _locked.value = false }
    /** Turned off in Settings while locked would be odd; the lock lifts when the setting goes. */
    fun settingChanged() { if (!enabled()) _locked.value = false }
    /** A sign-out needs no lock. */
    fun reset() { _locked.value = false }
}
