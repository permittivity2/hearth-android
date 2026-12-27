package hearth.android.core.auth

import android.content.SharedPreferences
import hearth.android.core.api.HearthJson
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** SharedPreferences in a map: the store's logic without a device. */
class MapPrefs : SharedPreferences {
    val map = mutableMapOf<String, Any?>()
    override fun getAll(): MutableMap<String, *> = map.toMutableMap()
    override fun getString(key: String, defValue: String?): String? = map[key] as String? ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String, defValue: Int): Int = map[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as Boolean? ?: defValue
    override fun contains(key: String): Boolean = key in map
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val puts = mutableMapOf<String, Any?>(); val removes = mutableSetOf<String>()
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { puts[key] = values }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value }
        override fun putLong(key: String, value: Long) = apply { puts[key] = value }
        override fun putFloat(key: String, value: Float) = apply { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun clear() = apply { removes += map.keys }
        override fun commit(): Boolean { removes.forEach { map.remove(it) }; map.putAll(puts); return true }
        override fun apply() { commit() }
    }
}

class AccountStoreTest {
    private lateinit var server: MockWebServer
    private val now = 1_000_000L
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun account(bd: String, at: String = "at-$bd") = StoredSession(bd, "you@$bd", "app_$bd", server.metadata(), TokenSet(at, "rt-$bd", now + 3600))

    @Test fun `a 0_3 install's one session becomes the active account with the cache file it had`() {
        val prefs = MapPrefs()
        val legacy = account("example.net").copy(email = null)
        prefs.map[PreferencesTokenStore.KEY_SESSION] = HearthJson.encodeToString(StoredSession.serializer(), legacy)
        prefs.map["${PreferencesTokenStore.KEY_CLIENT}.example.net"] = "app_example.net"
        val store = PreferencesTokenStore(prefs)
        assertEquals(listOf("example.net"), store.sessions().map { it.baseDomain })
        assertEquals("example.net", store.activeBaseDomain())
        assertEquals(Accounts.LEGACY_CACHE_NAME, store.session()!!.cacheName)
        assertEquals("at-example.net", store.session()!!.tokens.accessToken)   // no sign-in again
        assertEquals("rt-example.net", store.session()!!.tokens.refreshToken)
        assertEquals("app_example.net", store.clientId("example.net"))
        assertFalse(prefs.contains(PreferencesTokenStore.KEY_SESSION))           // the old key is gone
    }

    @Test fun `the migration runs once and leaves a list alone`() {
        val prefs = MapPrefs()
        prefs.map[PreferencesTokenStore.KEY_SESSION] = HearthJson.encodeToString(StoredSession.serializer(), account("example.net"))
        PreferencesTokenStore(prefs).saveSession(account("example.org"))
        val again = PreferencesTokenStore(prefs)                                     // a second start: nothing to move
        assertFalse(PreferencesTokenStore.migrate(prefs))
        assertEquals(listOf("example.net", "example.org"), again.sessions().map { it.baseDomain })
        // a stray old key next to a list (an interrupted upgrade): the list wins, the key goes
        prefs.map[PreferencesTokenStore.KEY_SESSION] = HearthJson.encodeToString(StoredSession.serializer(), account("example.com"))
        assertEquals(listOf("example.net", "example.org"), PreferencesTokenStore(prefs).sessions().map { it.baseDomain })
        assertFalse(prefs.contains(PreferencesTokenStore.KEY_SESSION))
    }

    @Test fun `an unreadable old session moves nothing and breaks nothing`() {
        val prefs = MapPrefs()
        prefs.map[PreferencesTokenStore.KEY_SESSION] = "{not json"
        val store = PreferencesTokenStore(prefs)
        assertTrue(store.sessions().isEmpty())
        assertNull(store.session())
    }

    @Test fun `accounts are kept one per base domain, the active one remembered`() {
        val prefs = MapPrefs()
        val store = PreferencesTokenStore(prefs)
        store.saveSession(account("example.net")); store.saveSession(account("example.org")); store.setActive("example.org")
        store.saveSession(account("example.net", at = "newer"))                     // the same suite again replaces, keeps its place
        val reopened = PreferencesTokenStore(prefs)
        assertEquals(listOf("example.net", "example.org"), reopened.sessions().map { it.baseDomain })
        assertEquals("newer", reopened.session("example.net")!!.tokens.accessToken)
        assertEquals("example.org", reopened.session()!!.baseDomain)
        reopened.removeSession("example.org")                                         // the active one detached: the next takes its place
        assertEquals("example.net", reopened.activeBaseDomain())
        reopened.removeSession("example.net")
        assertNull(reopened.activeBaseDomain()); assertNull(reopened.session())
    }

    @Test fun `a new account's cache file is its own and stable`() {
        assertEquals("hearth-cache-example.net.db", Accounts.cacheNameFor("Example.NET"))
        assertTrue(Accounts.cacheNameFor("example.org") != Accounts.cacheNameFor("example.net"))
        assertTrue(Accounts.cacheNameFor("example.org") != Accounts.LEGACY_CACHE_NAME)
    }

    @Test fun `each account's session manager keeps to its own tokens`() = runTest {
        val store = InMemoryTokenStore()
        val net = SessionManager(store, TokenEndpoint(http), "example.net") { now }
        val org = SessionManager(store, TokenEndpoint(http), "example.org") { now }
        net.signIn(account("example.net")); org.signIn(account("example.org"))
        server.enqueue(json(200, """{"access_token": "net2", "token_type": "Bearer", "expires_in": 3600, "refresh_token": "rt2"}"""))
        assertEquals("net2", net.refresh(failed = "at-example.net"))
        assertEquals("net2", store.session("example.net")!!.tokens.accessToken)
        assertEquals("at-example.org", store.session("example.org")!!.tokens.accessToken)   // the other account is untouched
        assertEquals("at-example.org", org.currentAccessToken())
    }

    @Test fun `a suite that signs its account out says which one and leaves the other`() = runTest {
        val store = InMemoryTokenStore()
        val gone = mutableListOf<String>()
        val net = SessionManager(store, TokenEndpoint(http), "example.net", onSignedOut = { gone += it }) { now }
        val org = SessionManager(store, TokenEndpoint(http), "example.org", onSignedOut = { gone += it }) { now }
        net.signIn(account("example.net")); org.signIn(account("example.org"))
        server.enqueue(json(400, """{"error": "invalid_grant"}"""))
        assertNull(net.refresh(failed = "at-example.net"))
        assertEquals(listOf("example.net"), gone)
        assertEquals(listOf("example.org"), store.sessions().map { it.baseDomain })
        assertTrue(org.isSignedIn)
    }

    @Test fun `a refresh that lands after a detach keeps nothing`() = runTest {
        val store = InMemoryTokenStore()
        val net = SessionManager(store, TokenEndpoint(http), "example.net") { now }
        net.signIn(account("example.net"))
        store.removeSession("example.net")
        server.enqueue(json(200, """{"access_token": "late", "token_type": "Bearer", "expires_in": 3600}"""))
        assertNull(net.refresh(failed = "at-example.net"))
        assertTrue(store.sessions().isEmpty())
    }
}
