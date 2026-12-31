package hearth.android.app

import android.content.SharedPreferences
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * MainActivity is exported (the launcher, the connect links), so any app may send it an intent. The actions that switch
 * the account or open a screen from a notification (OPEN_CHAT, OPEN_ACCOUNT, OPEN_MESSAGE) carry this install's random
 * token, which only the app's own notifications (immutable PendingIntents) hold; an intent without it is ignored.
 */
object IntentToken {
    const val EXTRA = "hearth.intent_token"
    private const val KEY = "intent_token"

    fun of(prefs: SharedPreferences): String = prefs.getString(KEY, null) ?: run {
        val t = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY, t).commit()
        t
    }

    /** Constant time; a missing or empty token never matches. */
    fun matches(given: String?, ours: String): Boolean =
        !given.isNullOrEmpty() && ours.isNotEmpty() && MessageDigest.isEqual(given.toByteArray(), ours.toByteArray())
}
