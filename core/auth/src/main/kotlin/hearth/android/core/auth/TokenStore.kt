package hearth.android.core.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import hearth.android.core.api.HearthJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** The tokens of one sign-in. [expiresAt] is epoch seconds. */
@Serializable
data class TokenSet(val accessToken: String, val refreshToken: String?, val expiresAt: Long, val scope: String? = null) {
    fun isExpired(now: Long = System.currentTimeMillis() / 1000, leewaySeconds: Long = 30): Boolean = now + leewaySeconds >= expiresAt
}

/**
 * Everything the app keeps of one attached suite (an account): where, who, the client it registered, the endpoints, the
 * tokens, and [cacheName] -- the file of the phone's copy of that account's lists (null: the one a 0.3.x install had).
 */
@Serializable
data class StoredSession(
    val baseDomain: String,
    val email: String?,
    val clientId: String,
    val oauth: OAuthMetadata,
    val tokens: TokenSet,
    val hearthd: String? = null,
    val cacheName: String? = null,
)

/**
 * Where the attached accounts live: one session per base domain, the active one remembered, client ids kept per base
 * domain forever (a detached domain attached again reuses its registration).
 */
interface TokenStore {
    /** Every attached account, in the order they were attached. */
    fun sessions(): List<StoredSession>
    /** The account of [baseDomain], or null. */
    fun session(baseDomain: String): StoredSession? = sessions().firstOrNull { it.baseDomain == baseDomain }
    /** Adds the account or replaces the one of the same base domain (a refresh, a second sign-in). */
    fun saveSession(session: StoredSession)
    fun removeSession(baseDomain: String)
    /** The base domain the app shows; null when none was chosen (the first attached then). */
    fun activeBaseDomain(): String?
    fun setActive(baseDomain: String?)
    fun clientId(baseDomain: String): String?
    fun saveClientId(baseDomain: String, clientId: String)
    fun forgetClientId(baseDomain: String)

    /** The active account (or the first, when the active one went away). */
    fun session(): StoredSession? = sessions().let { all -> all.firstOrNull { it.baseDomain == activeBaseDomain() } ?: all.firstOrNull() }
}

/** For tests and previews. */
class InMemoryTokenStore : TokenStore {
    private val list = mutableListOf<StoredSession>()
    private var active: String? = null
    private val clients = mutableMapOf<String, String>()
    override fun sessions(): List<StoredSession> = list.toList()
    override fun saveSession(session: StoredSession) = Accounts.upsert(list, session)
    override fun removeSession(baseDomain: String) { list.removeAll { it.baseDomain == baseDomain } }
    override fun activeBaseDomain(): String? = active
    override fun setActive(baseDomain: String?) { active = baseDomain }
    override fun clientId(baseDomain: String): String? = clients[baseDomain]
    override fun saveClientId(baseDomain: String, clientId: String) { clients[baseDomain] = clientId }
    override fun forgetClientId(baseDomain: String) { clients.remove(baseDomain) }
}

/** The list arithmetic both stores share. */
object Accounts {
    fun upsert(list: MutableList<StoredSession>, session: StoredSession) {
        val i = list.indexOfFirst { it.baseDomain == session.baseDomain }
        if (i >= 0) list[i] = session else list += session
    }

    /** The cache file of a newly attached account: one per base domain, so attaching the same suite again finds its copy. */
    fun cacheNameFor(baseDomain: String): String = "hearth-cache-" + baseDomain.lowercase().replace(Regex("[^a-z0-9.-]"), "_") + ".db"

    /** The cache file of a 0.3.x install (its one account keeps it). */
    const val LEGACY_CACHE_NAME = "hearth-cache.db"
}

/**
 * A store over any SharedPreferences; [EncryptedTokenStore] gives it the Keystore-backed one.
 *
 * Keys: `sessions` (a JSON list of [StoredSession]), `active` (a base domain), `client.<base domain>`. A 0.3.x install
 * kept one session under `session`; [migrate] moves it into the list once, as the active account with the cache file it
 * already has, and removes the old key -- nothing is asked of the person and nothing of their copy is lost.
 */
open class PreferencesTokenStore(private val prefs: SharedPreferences) : TokenStore {
    init { migrate(prefs) }

    private val listSerializer = ListSerializer(StoredSession.serializer())

    override fun sessions(): List<StoredSession> =
        prefs.getString(KEY_SESSIONS, null)?.let { runCatching { HearthJson.decodeFromString(listSerializer, it) }.getOrNull() } ?: emptyList()

    private fun write(list: List<StoredSession>) { prefs.edit().putString(KEY_SESSIONS, HearthJson.encodeToString(listSerializer, list)).commit() }

    @Synchronized override fun saveSession(session: StoredSession) { write(sessions().toMutableList().also { Accounts.upsert(it, session) }) }
    @Synchronized override fun removeSession(baseDomain: String) {
        write(sessions().filterNot { it.baseDomain == baseDomain })
        if (activeBaseDomain() == baseDomain) setActive(sessions().firstOrNull()?.baseDomain)
    }
    override fun activeBaseDomain(): String? = prefs.getString(KEY_ACTIVE, null)
    override fun setActive(baseDomain: String?) { prefs.edit().apply { if (baseDomain == null) remove(KEY_ACTIVE) else putString(KEY_ACTIVE, baseDomain) }.commit() }
    override fun clientId(baseDomain: String): String? = prefs.getString("$KEY_CLIENT.$baseDomain", null)
    override fun saveClientId(baseDomain: String, clientId: String) { prefs.edit().putString("$KEY_CLIENT.$baseDomain", clientId).apply() }
    override fun forgetClientId(baseDomain: String) { prefs.edit().remove("$KEY_CLIENT.$baseDomain").apply() }

    companion object {
        /** 0.3.x and earlier: the one session. Read only by [migrate]. */
        const val KEY_SESSION = "session"
        const val KEY_SESSIONS = "sessions"
        const val KEY_ACTIVE = "active"
        const val KEY_CLIENT = "client"

        /**
         * The one session of a 0.3.x install becomes the first (and active) account of the list; its cache file is the
         * one it had. A list already there wins (the old key is only removed). Returns whether anything moved.
         */
        fun migrate(prefs: SharedPreferences): Boolean {
            val legacy = prefs.getString(KEY_SESSION, null) ?: return false
            val edit = prefs.edit().remove(KEY_SESSION)
            if (prefs.getString(KEY_SESSIONS, null) == null) {
                val old = runCatching { HearthJson.decodeFromString(StoredSession.serializer(), legacy) }.getOrNull()
                if (old != null) {
                    val s = old.copy(cacheName = old.cacheName ?: Accounts.LEGACY_CACHE_NAME)
                    edit.putString(KEY_SESSIONS, HearthJson.encodeToString(ListSerializer(StoredSession.serializer()), listOf(s)))
                    edit.putString(KEY_ACTIVE, s.baseDomain)
                    edit.putString("$KEY_CLIENT.${s.baseDomain}", prefs.getString("$KEY_CLIENT.${s.baseDomain}", null) ?: s.clientId)
                }
            }
            return edit.commit()
        }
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
