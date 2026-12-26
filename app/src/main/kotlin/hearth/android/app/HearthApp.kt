package hearth.android.app

import android.app.Application
import android.content.Context
import android.util.Log
import hearth.android.app.io.MediaStoreDownloader
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.Account
import hearth.android.core.api.HearthClient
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

    val mail: MailRepository get() = MailRepository(client()) { _index.value }
    val drive: DriveRepository get() = DriveRepository(client())
    val notes: NotesRepository get() = NotesRepository(client())
    val chat: ChatRepository get() = ChatRepository.stub { _index.value }

    /** Right after a sign-in (and at every start): the index and the account, so the tabs know what the suite offers. */
    suspend fun loadIndex(): AbilityIndex {
        val c = client()
        val idx = c.api.index()
        _index.value = idx
        runCatching { c.api.account() }.onSuccess { _account.value = it }
        return idx
    }

    fun signIn(session: StoredSession) {
        _index.value = AbilityIndex.EMPTY
        _account.value = null
        sessions.signIn(session)
    }

    suspend fun signOut() {
        sessions.revokeAndSignOut()
        _index.value = AbilityIndex.EMPTY
        _account.value = null
        clientFor = null
    }

    val authState: StateFlow<AuthState> get() = sessions.state
}
