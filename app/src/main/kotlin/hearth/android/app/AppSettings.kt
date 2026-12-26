package hearth.android.app

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the person set on the Settings screen; plain preferences (nothing secret here). */
data class Settings(
    /** Minutes between checks for new mail; 0 = off. */
    val pollMinutes: Int = 15,
    val notifyNewMail: Boolean = true,
    /** The biometric lock: on by default after the first sign-in; off where the device has nothing to lock with. */
    val lockEnabled: Boolean = true,
    /** Seconds in the background before the app asks for the unlock again. */
    val lockAfterSeconds: Int = 300,
) {
    companion object {
        val POLL_CHOICES = listOf(0, 15, 30, 60, 180)
        fun pollLabel(minutes: Int): String = when (minutes) { 0 -> "Off"; 60 -> "Every hour"; 180 -> "Every 3 hours"; else -> "Every $minutes minutes" }
    }
}

class AppSettings(private val prefs: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val current: Settings get() = _state.value

    private fun read() = Settings(
        pollMinutes = prefs.getInt(POLL, 15),
        notifyNewMail = prefs.getBoolean(NOTIFY, true),
        lockEnabled = prefs.getBoolean(LOCK, true),
        lockAfterSeconds = prefs.getInt(LOCK_AFTER, 300),
    )

    fun update(change: (Settings) -> Settings) {
        val s = change(_state.value)
        prefs.edit().putInt(POLL, s.pollMinutes).putBoolean(NOTIFY, s.notifyNewMail).putBoolean(LOCK, s.lockEnabled).putInt(LOCK_AFTER, s.lockAfterSeconds).apply()
        _state.value = s
    }

    companion object {
        const val POLL = "poll_minutes"
        const val NOTIFY = "notify_new_mail"
        const val LOCK = "lock_enabled"
        const val LOCK_AFTER = "lock_after_seconds"
    }
}
