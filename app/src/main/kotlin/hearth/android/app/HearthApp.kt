package hearth.android.app

import android.app.Application
import android.content.Context
import android.util.Log
import hearth.android.app.io.MediaStoreDownloader
import hearth.android.app.lock.AppLock
import hearth.android.app.lock.LockPolicy
import hearth.android.app.work.BackgroundJobs
import hearth.android.app.work.MailNotifier
import hearth.android.core.cache.HearthCache
import hearth.android.feature.drive.RoomDriveCache
import hearth.android.feature.mail.RoomMailCache
import hearth.android.feature.mail.MailLive
import hearth.android.feature.notes.RoomNotesCache
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.Account
import hearth.android.core.api.HearthClient
import hearth.android.core.api.HearthJson
import hearth.android.core.api.Suite
import hearth.android.core.auth.AuthState
import hearth.android.core.auth.ClientRegistration
import hearth.android.core.auth.EncryptedTokenStore
import hearth.android.core.auth.PreferencesTokenStore
import hearth.android.core.auth.SessionManager
import hearth.android.core.auth.StoredSession
import hearth.android.core.auth.SuiteDiscovery
import hearth.android.core.auth.TokenEndpoint
import hearth.android.core.auth.TokenStore
import hearth.android.core.auth.redirectUriFor
import hearth.android.feature.chat.ChatRepository
import hearth.android.feature.drive.DriveRepository
import hearth.android.feature.mail.MailRepository
import hearth.android.feature.notes.NotesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

class HearthApp : Application() {
    lateinit var graph: HearthGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = HearthGraph(this)
    }

    companion object {
        fun graph(context: Context): HearthGraph = (context.applicationContext as HearthApp).graph
    }
}

/**
 * The app's object graph, hand-written (no DI framework: eight classes do not need one). Everything the screens
 * reach for comes from here: the session, the API client of the signed-in suite, the repositories, the downloader.
 */
class HearthGraph(private val app: Application) {
    val applicationId: String = app.packageName
    val redirectUri: String = redirectUriFor(applicationId)
    val appName: String = BuildConfig.HEARTH_APP_NAME
    val defaultBaseDomain: String = BuildConfig.HEARTH_DEFAULT_BASE_DOMAIN
    val userAgent: String = "Hearth-Android/${BuildConfig.VERSION_NAME} (${applicationId})"

    /** OkHttp for the doors that take no token: discovery, registration, the token endpoint. */
    val plainHttp: OkHttpClient = HearthClient.defaultOkHttp()

    /** Keystore-backed when the device allows it; a device whose Keystore refuses gets plain preferences and a word in Settings. */
    var tokensEncrypted: Boolean = true
        private set
    val tokenStore: TokenStore = runCatching { EncryptedTokenStore(app) as TokenStore }.getOrElse { e ->
        Log.w("Hearth", "EncryptedSharedPreferences unavailable, tokens kept in plain preferences: ${e.message}")
        tokensEncrypted = false
        PreferencesTokenStore(app.getSharedPreferences("hearth-tokens-plain", Context.MODE_PRIVATE))
    }

    val tokenEndpoint = TokenEndpoint(plainHttp)
    val discovery = SuiteDiscovery(plainHttp)
    val registration = ClientRegistration(plainHttp)
    val sessions = SessionManager(tokenStore, tokenEndpoint)
    val downloader = MediaStoreDownloader(app)

    /** The phone's copy of the suite's lists (Room), the outbox and the poll's bookmarks. */
    val cache: HearthCache = HearthCache.open(app)
    private val mailCache = RoomMailCache(cache)
    private val driveCache = RoomDriveCache(cache)
    private val notesCache = RoomNotesCache(cache)

    val settings = AppSettings(app.getSharedPreferences("hearth-settings", Context.MODE_PRIVATE))
    val lock = AppLock(LockPolicy(settings.current.lockAfterSeconds * 1000L), enabled = { settings.current.lockEnabled && sessions.isSignedIn })
    val notifier = MailNotifier(app)
    val jobs = BackgroundJobs(app)

    private val _index = MutableStateFlow(AbilityIndex.EMPTY)
    /** The ability index of the signed-in suite, fetched at sign-in; the tabs follow it. */
    val index: StateFlow<AbilityIndex> = _index.asStateFlow()
    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account.asStateFlow()

    private var clientFor: Pair<String, HearthClient>? = null

    /** The API client of the current session (one per base domain, rebuilt when the suite changes). */
    fun client(): HearthClient {
        val s = sessions.session ?: throw IllegalStateException("not signed in")
        clientFor?.takeIf { it.first == s.baseDomain }?.let { return it.second }
        val c = HearthClient(Suite.of(s.baseDomain), sessions, plainHttp, userAgent)
        clientFor = s.baseDomain to c
        return c
    }

    /** The mail screens' shared bus and the scope that confirms their changes with the suite (MailLive). */
    val mailLive = MailLive()
    val mail: MailRepository get() = MailRepository(client(), { _index.value }, mailCache, mailLive)
    val drive: DriveRepository get() = DriveRepository(client(), { _index.value }, driveCache)
    val notes: NotesRepository get() = NotesRepository(client(), notesCache)
    val chat: ChatRepository get() = ChatRepository.stub { _index.value }

    /** The last index and account answer, kept so the app opens without a network (plain preferences: nothing secret in them). */
    private val indexPrefs = app.getSharedPreferences("hearth-index", Context.MODE_PRIVATE)

    /** The stored index of the signed-in suite, into [index]; false when there is none yet. */
    fun restoreIndex(): Boolean {
        val s = sessions.session ?: return false
        if (_index.value.abilities.isNotEmpty()) return true
        val idx = indexPrefs.getString("index.${s.baseDomain}", null)?.let { runCatching { AbilityIndex.parse(it) }.getOrNull() } ?: return false
        if (idx.abilities.isEmpty()) return false
        _index.value = idx
        indexPrefs.getString("account.${s.baseDomain}", null)?.let { runCatching { HearthJson.decodeFromString(Account.serializer(), it) }.getOrNull() }?.let { _account.value = it }
        return true
    }

    /** Right after a sign-in (and at every start): the index and the account from the suite, so the tabs know what it offers; both kept for the next cold start. */
    suspend fun loadIndex(): AbilityIndex {
        val c = client()
        val idx = c.api.index()
        _index.value = idx
        sessions.session?.let { s -> indexPrefs.edit().putString("index.${s.baseDomain}", HearthJson.encodeToString(AbilityIndex.serializer(), idx)).apply() }
        runCatching { c.api.account() }.onSuccess { a -> _account.value = a; sessions.session?.let { s -> indexPrefs.edit().putString("account.${s.baseDomain}", HearthJson.encodeToString(Account.serializer(), a)).apply() } }
        return idx
    }

    fun signIn(session: StoredSession) {
        _index.value = AbilityIndex.EMPTY
        _account.value = null
        sessions.signIn(session)
        // the lock is on by default from the first sign-in; the first poll sets the bookmark so only later mail notifies
        lock.unlocked()
        // the periodic check's first run sets the bookmark (it runs at once); one explicit run when the check is off
        jobs.schedulePoll(settings.current.pollMinutes)
        if (settings.current.pollMinutes <= 0) jobs.pollNow()
    }

    suspend fun signOut() {
        jobs.cancelAll()
        sessions.revokeAndSignOut()
        _index.value = AbilityIndex.EMPTY
        _account.value = null
        clientFor = null
        lock.reset()
        indexPrefs.edit().clear().apply()
        runCatching { cache.clear() }
    }

    /** Settings changed: the poll follows the interval, the lock its switch. */
    fun settingsChanged() {
        jobs.schedulePoll(if (sessions.isSignedIn) settings.current.pollMinutes else 0)
        lock.settingChanged()
    }

    val authState: StateFlow<AuthState> get() = sessions.state
}
