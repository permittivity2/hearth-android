package hearth.android.app.entry

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The clocks the wait and the timeout read; tests replace them. */
interface EntryClock {
    fun wall(): Long
    fun elapsed(): Long
    /** Changes at every restart of the phone (elapsed realtime starts over with it). */
    fun boot(): Int

    object System : EntryClock {
        override fun wall() = java.lang.System.currentTimeMillis()
        override fun elapsed() = SystemClock.elapsedRealtime()
        override fun boot() = 0   // replaced by [SystemBootClock] where a Context is at hand
    }
}

class SystemBootClock(private val context: Context) : EntryClock {
    override fun wall() = System.currentTimeMillis()
    override fun elapsed() = SystemClock.elapsedRealtime()
    override fun boot(): Int = runCatching { android.provider.Settings.Global.getInt(context.contentResolver, "boot_count") }.getOrDefault(0)
}

/** The answer to a try at the code. */
sealed interface EntryResult {
    data object Opened : EntryResult
    /** Wrong; [triesLeft] free tries remain before the next wait (0 = the wait has begun, see [Waiting]). */
    data class Wrong(val triesLeft: Int, val waitMillis: Long) : EntryResult
    data class Waiting(val remainingMillis: Long) : EntryResult
    data object NoCode : EntryResult
}

/**
 * The Entry Code and what goes with it, in Keystore-protected preferences ([prefs] is EncryptedSharedPreferences in the
 * app): the kind, a salted hash (never the code), the count of wrong tries, when the wait began (wall clock AND elapsed
 * realtime), the entry timeout, and whether the person was asked to set one. Nothing here is the chat store's business.
 */
class EntryVault(private val prefs: SharedPreferences, private val clock: EntryClock = EntryClock.System, private val random: java.util.Random = java.security.SecureRandom()) {
    private fun b64(b: ByteArray) = java.util.Base64.getEncoder().encodeToString(b)
    private fun unb64(s: String) = java.util.Base64.getDecoder().decode(s)

    private val _enabled = MutableStateFlow(hasCode())
    /** Whether an Entry Code is set (the app is gated). */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun hasCode(): Boolean = prefs.getString(HASH, null) != null
    fun kind(): EntryKind? = EntryKind.of(prefs.getString(KIND, null))

    /** The minutes the app may be away before the code is asked again. */
    fun timeoutMinutes(): Long = prefs.getLong(TIMEOUT, -1).takeIf { it >= 1 } ?: -1
    fun setTimeoutMinutes(minutes: Long) { prefs.edit().putLong(TIMEOUT, minutes).apply() }

    /** The timeout in force: the person's choice (kept within the realm's maximum), else the realm's default. */
    fun effectiveTimeoutMinutes(defaultMinutes: Long, maxMinutes: Long): Long {
        val own = timeoutMinutes()
        return (if (own >= 1) own else defaultMinutes).coerceIn(1, maxOf(1, maxMinutes))
    }

    /** Whether the person has answered the first-launch offer (set one or "Not now"). */
    fun offerAnswered(): Boolean = prefs.getBoolean(OFFER_ANSWERED, false)
    fun answerOffer() { prefs.edit().putBoolean(OFFER_ANSWERED, true).apply() }

    /** Sets (or changes) the code. The caller has checked the rules and the confirmation. Clears the wrong-try count. */
    fun set(kind: EntryKind, text: String, picks: List<String>) {
        val h = EntryHashing.create(EntryRules.secret(kind, text, picks))
        prefs.edit().putString(KIND, kind.key).putString(SALT, b64(h.salt)).putInt(ITER, h.iterations).putString(HASH, b64(h.hash))
            .putBoolean(OFFER_ANSWERED, true).apply()
        resetFailures()
        _enabled.value = true
    }

    /** Removes the code (after a right code was typed, or on a sign-out of the last account). */
    fun clear() {
        prefs.edit().remove(KIND).remove(SALT).remove(ITER).remove(HASH).apply()
        resetFailures()
        _enabled.value = false
    }

    /** Everything gone: the code, the wait and the answer to the offer (the last account signed out). */
    fun reset() { clear(); prefs.edit().remove(OFFER_ANSWERED).remove(TIMEOUT).apply() }

    private fun resetFailures() { prefs.edit().remove(FAILS).remove(WAIT_MS).remove(WAIT_WALL).remove(WAIT_ELAPSED).remove(WAIT_BOOT).apply() }

    fun failures(): Int = prefs.getInt(FAILS, 0)

    /** How long the current wait still has to run (0: a try is allowed now). */
    fun remainingMillis(): Long = WrongCodeWait.remaining(
        prefs.getLong(WAIT_MS, 0), prefs.getLong(WAIT_WALL, 0), prefs.getLong(WAIT_ELAPSED, 0),
        sameBoot = prefs.getInt(WAIT_BOOT, Int.MIN_VALUE) == clock.boot(), nowWall = clock.wall(), nowElapsed = clock.elapsed(),
    )

    /** A try at the code. The wait is checked first and a wrong try while waiting does not count again. */
    fun check(kind: EntryKind, text: String, picks: List<String>): EntryResult {
        val stored = prefs.getString(HASH, null) ?: return EntryResult.NoCode
        val left = remainingMillis()
        if (left > 0) return EntryResult.Waiting(left)
        val h = EntryHash(unb64(prefs.getString(SALT, "")!!), prefs.getInt(ITER, EntryHashing.ITERATIONS), unb64(stored))
        // a try of another kind than the stored one is simply wrong
        val ok = kind == kind() && h.matches(EntryRules.secret(kind, text, picks))
        if (ok) { resetFailures(); return EntryResult.Opened }
        val n = failures() + 1
        val wait = WrongCodeWait.after(n)
        val e = prefs.edit().putInt(FAILS, n)
        if (wait > 0) e.putLong(WAIT_MS, wait).putLong(WAIT_WALL, clock.wall()).putLong(WAIT_ELAPSED, clock.elapsed()).putInt(WAIT_BOOT, clock.boot())
        else e.remove(WAIT_MS)
        e.commit()
        return EntryResult.Wrong(triesLeft = (WrongCodeWait.FREE_TRIES - n).coerceAtLeast(0), waitMillis = wait)
    }

    companion object {
        const val FILE = "hearth-entry"
        private const val KIND = "kind"; private const val SALT = "salt"; private const val ITER = "iter"; private const val HASH = "hash"
        private const val FAILS = "fails"; private const val WAIT_MS = "wait_ms"; private const val WAIT_WALL = "wait_wall"
        private const val WAIT_ELAPSED = "wait_elapsed"; private const val WAIT_BOOT = "wait_boot"
        private const val TIMEOUT = "timeout_minutes"; private const val OFFER_ANSWERED = "offer_answered"

        /** The Keystore-backed file; a phone whose Keystore refuses gets plain preferences (the hash is salted either way). */
        @Suppress("DEPRECATION")
        fun open(context: Context): SharedPreferences = runCatching {
            val key = androidx.security.crypto.MasterKey.Builder(context).setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM).build()
            androidx.security.crypto.EncryptedSharedPreferences.create(context, FILE, key,
                androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        }.getOrElse { context.getSharedPreferences("$FILE-plain", Context.MODE_PRIVATE) }
    }
}
