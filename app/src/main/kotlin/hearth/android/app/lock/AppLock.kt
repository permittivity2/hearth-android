package hearth.android.app.lock

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * When the app asks for the Entry Code: at a cold start (a process that has not been opened yet: after a restart or a
 * kill), after more than the entry timeout away, and after the hidden lock. Pure, so the rule is tested without a device.
 * [lockAfterMillis] is read each time: the person may change the timeout while the app runs.
 */
class LockPolicy(private val lockAfterMillis: () -> Long) {
    constructor(fixed: Long) : this({ fixed })

    /** When the app last went to the background; null = it has not yet, or it was unlocked since. */
    var backgroundedAt: Long? = null
        private set
    /** Whether the person opened the app once in this process. */
    var unlockedOnce: Boolean = false
        private set

    fun onBackground(now: Long) { backgroundedAt = now }

    /** Coming to the foreground: should the lock show? */
    fun shouldLockOnForeground(now: Long, enabled: Boolean): Boolean {
        if (!enabled) return false
        if (!unlockedOnce) return true
        val away = backgroundedAt ?: return false
        return now - away >= lockAfterMillis()
    }

    /** Back in front without the lock: the time away is over. */
    fun onKept() { backgroundedAt = null }

    fun onUnlocked() { unlockedOnce = true; backgroundedAt = null }

    /** The hidden lock: the next opening asks, whatever the time. */
    fun onHiddenLock() { unlockedOnce = false }
}

/**
 * The lock's state for the UI. [clock] must not follow the wall clock: the app passes elapsed realtime, so a clock set
 * backwards cannot keep the app open; a process that died starts again locked anyway.
 */
class AppLock(private val policy: LockPolicy, private val enabled: () -> Boolean, private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    private val _locked = MutableStateFlow(false)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    /** The process started or the app came forward. */
    fun onForeground() { if (policy.shouldLockOnForeground(clock(), enabled())) _locked.value = true else policy.onKept() }
    fun onBackground() { policy.onBackground(clock()) }
    fun unlocked() { policy.onUnlocked(); _locked.value = false }
    /** The hidden lock (and a sign-out of the last account): locked now, and the next opening asks. */
    fun lockNow() { if (enabled()) { policy.onHiddenLock(); _locked.value = true } }
    /** Whether the app counts as locked right now: what a notification made this moment must keep to itself. */
    fun isLockedNow(): Boolean = enabled() && (_locked.value || policy.shouldLockOnForeground(clock(), true))
    /** The code was removed or the setting changed: the lock lifts when there is nothing to ask. */
    fun settingChanged() { if (!enabled()) _locked.value = false }
    /** A sign-out needs no lock. */
    fun reset() { _locked.value = false }
}
