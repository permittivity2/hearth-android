package hearth.android.core.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import hearth.android.core.api.HearthJson
import kotlinx.serialization.Serializable

/** The tokens of one sign-in. [expiresAt] is epoch seconds. */
@Serializable
data class TokenSet(val accessToken: String, val refreshToken: String?, val expiresAt: Long, val scope: String? = null) {
    fun isExpired(now: Long = System.currentTimeMillis() / 1000, leewaySeconds: Long = 30): Boolean = now + leewaySeconds >= expiresAt
}

/** Everything the app keeps of a signed-in suite: where, who, the client it registered, the endpoints, the tokens. */
@Serializable
data class StoredSession(
    val baseDomain: String,
    val email: String?,
    val clientId: String,
    val oauth: OAuthMetadata,
    val tokens: TokenSet,
    val hearthd: String? = null,
)

/** Where sessions and client ids live. One session at a time in v1; client ids are kept per base domain forever. */
interface TokenStore {
    fun session(): StoredSession?
    fun saveSession(session: StoredSession)
    fun clearSession()
    fun clientId(baseDomain: String): String?
    fun saveClientId(baseDomain: String, clientId: String)
    fun forgetClientId(baseDomain: String)
}

/** For tests and previews. */
class InMemoryTokenStore : TokenStore {
    private var session: StoredSession? = null
    private val clients = mutableMapOf<String, String>()
    override fun session(): StoredSession? = session
    override fun saveSession(session: StoredSession) { this.session = session }
    override fun clearSession() { session = null }
    override fun clientId(baseDomain: String): String? = clients[baseDomain]
    override fun saveClientId(baseDomain: String, clientId: String) { clients[baseDomain] = clientId }
    override fun forgetClientId(baseDomain: String) { clients.remove(baseDomain) }
}

/** A store over any SharedPreferences; [EncryptedTokenStore] gives it the Keystore-backed one. */
open class PreferencesTokenStore(private val prefs: SharedPreferences) : TokenStore {
    override fun session(): StoredSession? = prefs.getString(KEY_SESSION, null)?.let { runCatching { HearthJson.decodeFromString(StoredSession.serializer(), it) }.getOrNull() }
    override fun saveSession(session: StoredSession) { prefs.edit().putString(KEY_SESSION, HearthJson.encodeToString(StoredSession.serializer(), session)).apply() }
    override fun clearSession() { prefs.edit().remove(KEY_SESSION).apply() }
    override fun clientId(baseDomain: String): String? = prefs.getString("$KEY_CLIENT.$baseDomain", null)
    override fun saveClientId(baseDomain: String, clientId: String) { prefs.edit().putString("$KEY_CLIENT.$baseDomain", clientId).apply() }
    override fun forgetClientId(baseDomain: String) { prefs.edit().remove("$KEY_CLIENT.$baseDomain").apply() }

    companion object {
        const val KEY_SESSION = "session"
        const val KEY_CLIENT = "client"
    }
}

/**
 * The tokens in EncryptedSharedPreferences under a Keystore master key (AES256-GCM): a copy of the app's data
 * yields no tokens. The class is deprecated upstream in favour of app-level encryption, still shipped and still
 * the Keystore-backed store Android offers without a library of one's own.
 */
@Suppress("DEPRECATION")
class EncryptedTokenStore(context: Context) : PreferencesTokenStore(open(context)) {
    companion object {
        private fun open(context: Context): SharedPreferences {
            val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            return EncryptedSharedPreferences.create(
                context, "hearth-tokens", key,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
    }
}
