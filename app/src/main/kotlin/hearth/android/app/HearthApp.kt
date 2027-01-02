package hearth.android.app

import hearth.android.core.api.hasMailIdentities
import hearth.android.core.api.hasMailRecipients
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
import hearth.android.core.auth.Accounts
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
import hearth.android.feature.chat.ChatSession
import hearth.android.feature.chat.PrefsChatMarks
import hearth.android.feature.drive.DriveRepository
import hearth.android.feature.mail.MailRepository
import hearth.android.feature.notes.NotesRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.cancel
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
 * One attached account (one suite, one person): its session and tokens, the API client, its own copy of the lists on
 * the phone (a Room database file of its own), the mail screens' bus, its ability index. The tabs show the active one;
 * the background check and the outbox run for every one.
 */
class AccountGraph internal constructor(
    private val app: Application,
    val baseDomain: String,
    store: TokenStore,
    tokenEndpoint: TokenEndpoint,
    private val plainHttp: OkHttpClient,
    private val userAgent: String,
    private val indexPrefs: android.content.SharedPreferences,
    onSignedOut: (String) -> Unit,
    /** False while the Entry Code is being asked: chat opens nothing until the app opens. */
    private val gateOpen: () -> Boolean = { true },
) {
    val sessions = SessionManager(store, tokenEndpoint, baseDomain, onSignedOut)
    val session: StoredSession? get() = sessions.session

    /** The file of this account's copy; a 0.3.x install's one account keeps the file it had. */
    val cacheName: String = sessions.session?.cacheName ?: Accounts.cacheNameFor(baseDomain)
    val cache: HearthCache by lazy { HearthCache.open(app, cacheName) }
    private val mailCache by lazy { RoomMailCache(cache) }
    private val driveCache by lazy { RoomDriveCache(cache) }
    private val notesCache by lazy { RoomNotesCache(cache) }

    private val _index = MutableStateFlow(AbilityIndex.EMPTY)
    /** The ability index of this suite, fetched at sign-in; the tabs follow it. */
    val index: StateFlow<AbilityIndex> = _index.asStateFlow()
    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account.asStateFlow()
    private val _address = MutableStateFlow(sessions.session?.email?.takeIf { it.isNotBlank() } ?: baseDomain)
    /** `name@domain` as the switcher shows it: the suite's answer, else what was typed at sign-in, else the base domain. */
    val address: StateFlow<String> = _address.asStateFlow()

    private var clientFor: HearthClient? = null

    /** The API client of this account. */
    fun client(): HearthClient {
        if (sessions.session == null) throw IllegalStateException("$baseDomain is not signed in")
        clientFor?.let { return it }
        return HearthClient(Suite.of(baseDomain), sessions, plainHttp, userAgent).also { clientFor = it }
    }

    /** This account's mail bus: a change made here is confirmed with this suite, never another's. */
    val mailLive = MailLive()
    /** This account's From menu (`mail-identities`), asked once and kept while the app runs. */
    val identityBook = hearth.android.feature.mail.IdentityBook {
        if (_index.value.hasMailIdentities) hearth.android.core.api.apiCall { client().api.mailIdentities() } else null
    }
    /** What the mail screens remember for this account on the phone (0.9.0). */
    val mailPrefs: MailPrefsStore by lazy { MailPrefsStore(app.getSharedPreferences("hearth-mail-prefs", android.content.Context.MODE_PRIVATE), baseDomain) }
    val mail: MailRepository get() = MailRepository(client(), { _index.value }, mailCache, mailLive, account = { _address.value.takeIf { '@' in it } }, book = identityBook, prefs = mailPrefs,
        contactLookup = ::isContact, recipients = recipients)
    /**
     * The compose screen's suggestions for this account, kept while the app runs (the suite's answers cached for the
     * session). 0.16.0 (Gardner): from the server only -- mail-recipients, else contacts-list plus the app's copy of Sent;
     * without a connection, the app's copy of the Hearth address book and of Sent.
     */
    val recipients: hearth.android.feature.mail.RecipientSuggester by lazy {
        hearth.android.feature.mail.RecipientSuggester(
            server = hearth.android.feature.mail.ApiRecipientSource(client(), { _index.value }),
            local = listOf(hearth.android.feature.mail.SentCopyRecipients(mailCache)),
            localWhen = { !_index.value.hasMailRecipients },
            offline = listOf(CachedBookRecipients { Pim.contacts(app, this).store.contacts() }),
            isOwn = { MailRepository.ownAddressFilter(hearth.android.feature.mail.FromRules.of(identityBook.get(false), _address.value.takeIf { '@' in it })) },
        )
    }
    private var contactsApi: hearth.android.feature.contacts.ContactsApi? = null
    /** Remote content "from my contacts" (0.13.0): the sender's address searched in the suite's contacts (contacts-list q=). */
    private suspend fun isContact(address: String): Boolean {
        if (!_index.value.has(hearth.android.core.api.Abilities.Ids.CONTACTS_LIST)) return false
        val api = contactsApi ?: hearth.android.feature.contacts.ContactsApi.of(client()).also { contactsApi = it }
        return api.list(q = address, limit = 50).items.any { c -> hearth.android.feature.mail.RemoteContent.matches(address, c.emails.map { it.value } + listOfNotNull(c.email)) }
    }
    /** Save to Drive's bridge (0.9.0). */
    val driveSaver: AppDriveSaver by lazy { AppDriveSaver({ drive }, app.cacheDir) }
    val drive: DriveRepository get() = DriveRepository(client(), { _index.value }, driveCache)
    val notes: NotesRepository get() = NotesRepository(client(), notesCache)
    /**
     * This account's Hearth Chat on this phone (0.17.0): its encrypted store, its device, its live connection. Made the
     * first time the Chat tab or the background check asks; [chatIfStarted] does not make it.
     */
    private var chatRef: ChatSession? = null
    /** Chat runs only with the tokens kept encrypted (a plain-preferences token could replace the chat identity). */
    val tokensSafe: Boolean = store is EncryptedTokenStore
    val chat: ChatSession get() = synchronized(this) {
        chatRef ?: ChatSession(app, baseDomain, addressOf = { _address.value.takeIf { '@' in it } }, http = { client().http },
            marks = PrefsChatMarks(app.getSharedPreferences(PrefsChatMarks.FILE, android.content.Context.MODE_PRIVATE)),
            gateOpen = gateOpen, realmName = { _account.value?.realmName }, tokensEncrypted = { tokensSafe }).also { chatRef = it }
    }
    val chatIfStarted: ChatSession? get() = chatRef

    /** Detach: chat on this phone goes too -- the device leaves the account while the token still works, the store and its key are erased. */
    suspend fun forgetChat() {
        val marks = PrefsChatMarks(app.getSharedPreferences(PrefsChatMarks.FILE, android.content.Context.MODE_PRIVATE))
        if (marks.device(baseDomain) == null && chatRef == null) return
        runCatching { kotlinx.coroutines.withTimeout(8_000) { chat.forget() } }
        chatRef?.close()
        val a = _address.value.takeIf { '@' in it }
        if (a != null) hearth.android.feature.chat.ChatFiles.erase(app, baseDomain, a)
        marks.setDevice(baseDomain, null); marks.setCursor(baseDomain, "")
    }

    /** This account's invite box (hearthd 0.113.0): the count, the reason it is frozen, the send; null on an older suite. */
    private val inviteScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    val invites: hearth.android.core.ui.InviteBoxModel by lazy {
        hearth.android.core.ui.InviteBoxModel(object : hearth.android.core.ui.InviteSource {
            override suspend fun state() = hearth.android.core.api.apiCall { client().api.invites() }
            override suspend fun send(address: String) = hearth.android.core.api.apiCall { client().api.inviteSend(hearth.android.core.api.InviteSendRequest(address)) }
        }, inviteScope)
    }

    /** INBOX's unread count on the phone, as it changes (the list, the poll and every read or move move it). */
    val unread: Flow<Long?> by lazy { runCatching { mailCache.unseenWatch("INBOX") }.getOrElse { flowOf(null) } }

    /** Whether [index] came from the suite in this process (a stored one may predate the suite's last upgrade). */
    @Volatile var indexFresh: Boolean = false
        private set

    /** The stored index of this suite, into [index]; false when there is none yet. */
    fun restoreIndex(): Boolean {
        if (_index.value.abilities.isNotEmpty()) return true
        val idx = indexPrefs.getString("index.$baseDomain", null)?.let { runCatching { AbilityIndex.parse(it) }.getOrNull() } ?: return false
        if (idx.abilities.isEmpty()) return false
        _index.value = idx
        indexPrefs.getString("account.$baseDomain", null)?.let { runCatching { HearthJson.decodeFromString(Account.serializer(), it) }.getOrNull() }?.let { learnt(it) }
        return true
    }

    /** The index and the account from the suite, so the tabs know what it offers; both kept for the next cold start. */
    suspend fun loadIndex(): AbilityIndex {
        val c = client()
        val idx = c.api.index()
        _index.value = idx
        indexFresh = true
        indexPrefs.edit().putString("index.$baseDomain", HearthJson.encodeToString(AbilityIndex.serializer(), idx)).apply()
        runCatching { c.api.account() }.onSuccess { a -> learnt(a); indexPrefs.edit().putString("account.$baseDomain", HearthJson.encodeToString(Account.serializer(), a)).apply() }
        return idx
    }

    /** The account answer again (Settings' space bars want a fresh count); kept for the next cold start. */
    suspend fun refreshAccount(): Account? {
        val a = runCatching { hearth.android.core.api.apiCall { client().api.account() } }.getOrNull() ?: return null
        learnt(a); indexPrefs.edit().putString("account.$baseDomain", HearthJson.encodeToString(Account.serializer(), a)).apply()
        return a
    }

    private fun learnt(a: Account) {
        _account.value = a
        if (a.email.isNotBlank()) {
            _address.value = a.email
            // a sign-in with only the suite typed: the address is kept from the suite's answer
            if (sessions.session?.email != a.email) sessions.update { it.copy(email = a.email) }
        }
    }

    /** Detached: what this account kept on the phone goes (its copy, its index); the suite's data is never touched. */
    fun purge() {
        runCatching { mailLive.scope.cancel() }
        runCatching { inviteScope.cancel() }
        runCatching { cache.delete() }
        runCatching { Pim.purge(app, baseDomain) }
        runCatching { mailPrefs.forget() }
        indexPrefs.edit().remove("index.$baseDomain").remove("account.$baseDomain").apply()
    }

    /** Signed out by the suite: the bus stops, the copy stays for a sign-in again (its outbox is that person's unsent mail). */
    fun close() {
        runCatching { chatRef?.close() }
        runCatching { mailLive.scope.cancel() }
        runCatching { inviteScope.cancel() }
        runCatching { cache.db.close() }
        runCatching { Pim.close(baseDomain) }
    }
}

/**
 * The app's object graph, hand-written (no DI framework). The attached accounts ([accounts], one per base domain) and the
 * one on the screen ([active]); the global pieces -- the settings, the lock, the notifier, the background jobs.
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
    val downloader = MediaStoreDownloader(app)

    val settings = AppSettings(app.getSharedPreferences("hearth-settings", Context.MODE_PRIVATE))
    /** Each account's tab order (0.8.0), kept on this phone. */
    val tabOrders = hearth.android.app.home.TabOrderStore(app.getSharedPreferences("hearth-tabs", Context.MODE_PRIVATE))
    /** The token the app's own notification intents carry (IntentToken). */
    val intentToken: String = IntentToken.of(app.getSharedPreferences("hearth-settings", Context.MODE_PRIVATE))
    val notifier = MailNotifier(app, intentToken, locked = { lock.isLockedNow() })
    /** Chat's notification switch and its one content-free notification (0.17.0). */
    val chatNotifier = hearth.android.app.work.ChatNotifier(app, intentToken)
    val chatMarks = PrefsChatMarks(app.getSharedPreferences(PrefsChatMarks.FILE, Context.MODE_PRIVATE))
    val chatNotify = object : hearth.android.feature.chat.ChatNotifySetting {
        override val on: Boolean get() = chatMarks.notify
        override fun set(on: Boolean) { chatMarks.notify = on; jobs.scheduleChatPoll(on && _accounts.value.isNotEmpty()) }
    }
    val jobs = BackgroundJobs(app)

    /** The last index and account answer of each suite, kept so the app opens without a network (nothing secret in them). */
    private val indexPrefs = app.getSharedPreferences("hearth-index", Context.MODE_PRIVATE)

    private fun accountOf(baseDomain: String): AccountGraph = AccountGraph(app, baseDomain, tokenStore, tokenEndpoint, plainHttp, userAgent, indexPrefs, ::signedOutBySuite, gateOpen = { !lock.isLockedNow() })

    private val _accounts = MutableStateFlow(tokenStore.sessions().map { accountOf(it.baseDomain) })
    /** Every attached account, in the order attached. */
    val accounts: StateFlow<List<AccountGraph>> = _accounts.asStateFlow()
    private val _active = MutableStateFlow(_accounts.value.let { all -> all.firstOrNull { it.baseDomain == tokenStore.activeBaseDomain() } ?: all.firstOrNull() })
    /** The account the tabs show; null: none attached (the onboarding). */
    val active: StateFlow<AccountGraph?> = _active.asStateFlow()

    init {
        // chat: a network that comes back wakes every open live connection at once (the web client's rule)
        runCatching {
            app.getSystemService(android.net.ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { _accounts.value.forEach { it.chatIfStarted?.onNetwork() } }
            })
        }
        // 0.16.0: messages the server refused for a `Name <address>` recipient go back in the queue once (OutboxSender.repair
        // runs at the start of every outbox run); this asks for one run after the update
        val p = app.getSharedPreferences("hearth-settings", Context.MODE_PRIVATE)
        if (_accounts.value.isNotEmpty() && !p.getBoolean("outbox_repair_0160", false)) {
            runCatching { jobs.runOutbox() }
            p.edit().putBoolean("outbox_repair_0160", true).apply()
        }
    }

    /** True when this launch found an account already attached and the old lock not switched off: the offer then says the lock is gone. */
    val oldLockWasOn: Boolean = settings.oldLockWasOn(tokenStore.sessions().isNotEmpty())

    /** The Entry Code (0.19.0): its hash, its wait, its timeout -- Keystore-protected, apart from the chat store. */
    val entry = hearth.android.app.entry.EntryVault(hearth.android.app.entry.EntryVault.open(app), hearth.android.app.entry.SystemBootClock(app))
    /** The realm's Entry Code numbers (the active account's answer), else 15 minutes and 28 days. */
    fun entryRules(): hearth.android.core.api.EntryCodeRules = _active.value?.account?.value?.entryCodeRules ?: hearth.android.core.api.EntryCodeRules()
    /** The name the suite calls itself ("MailMasker"), when it says; else null and the app's own name shows. */
    fun realmName(): String? = _active.value?.account?.value?.realmName?.takeIf { it.isNotBlank() }
    /** The time away before the code is asked again, in milliseconds. */
    fun entryTimeoutMillis(): Long { val r = entryRules(); return entry.effectiveTimeoutMinutes(r.defaultTimeoutMinutes, r.maxTimeoutMinutes) * 60_000L }

    val lock = AppLock(LockPolicy { entryTimeoutMillis() }, enabled = { entry.hasCode() && _accounts.value.isNotEmpty() })

    /** The right code was given (or a new one chosen): the app opens; notifications made while locked go. */
    fun opened() { lock.unlocked(); notifier.clearPrivate(); _accounts.value.forEach { it.chatIfStarted?.onForeground() } }

    /** The Entry Code was set, changed or removed in Settings: the lock follows. */
    fun entryChanged() { if (entry.hasCode()) lock.unlocked() else lock.settingChanged() }

    /**
     * The hidden lock: locked at once. What the app holds in memory that opens a chat (the store's keys) is dropped and the
     * live connection closed; the next opening asks for the code whatever the time.
     */
    fun hiddenLock() {
        if (!entry.hasCode()) return
        _accounts.value.forEach { it.chatIfStarted?.onBackground() }
        lock.lockNow()
    }

    fun account(baseDomain: String?): AccountGraph? = _accounts.value.firstOrNull { it.baseDomain == baseDomain }

    /** The active account; throws when none is attached (the tabs exist only with one). */
    fun current(): AccountGraph = _active.value ?: throw IllegalStateException("not signed in")
    val isSignedIn: Boolean get() = _active.value != null

    // the active account's pieces, for the screens that only ever show the active one
    val mail: MailRepository get() = current().mail
    val drive: DriveRepository get() = current().drive
    val notes: NotesRepository get() = current().notes
    fun client(): HearthClient = current().client()

    /** Shows [baseDomain]'s account (remembered for the next start). */
    fun switchTo(baseDomain: String) {
        val a = account(baseDomain) ?: return
        tokenStore.setActive(baseDomain)
        _active.value = a
    }

    /**
     * A sign-in finished: the account is attached (or its session replaced, the same suite signed in again) and shown.
     * The first poll of a new account only sets its bookmark.
     */
    fun signIn(session: StoredSession) {
        val known = account(session.baseDomain)
        val s = if (session.cacheName != null) session else session.copy(cacheName = known?.cacheName ?: Accounts.cacheNameFor(session.baseDomain))
        if (known != null) known.sessions.signIn(s)
        else {
            tokenStore.saveSession(s)
            tokenStore.saveClientId(s.baseDomain, s.clientId)
            _accounts.value = _accounts.value + accountOf(s.baseDomain)
        }
        switchTo(s.baseDomain)
        jobs.schedulePoll(settings.current.pollMinutes)
        if (settings.current.pollMinutes <= 0) jobs.pollNow()
        jobs.scheduleChatPoll(chatMarks.notify)
    }

    /**
     * Detaches [baseDomain]: its tokens revoked at its login (best effort) and forgotten, its copy, outbox, index and
     * notifications removed from the phone. The suite's own data is never touched. The registration (client id) stays,
     * so attaching the suite again does not register another app with it.
     */
    suspend fun detach(baseDomain: String) {
        val a = account(baseDomain) ?: return
        runCatching { a.forgetChat() }
        drop(baseDomain)
        a.sessions.revokeAndSignOut()
        a.purge()
        notifier.cancelAccount(baseDomain)

    }

    /** The active account's detach (Settings' "Sign out"). */
    suspend fun signOut() { _active.value?.let { detach(it.baseDomain) } }

    /** The suite refused a refresh: that account is signed out here, its copy kept for a sign-in again. */
    private fun signedOutBySuite(baseDomain: String) {
        val a = account(baseDomain) ?: return
        drop(baseDomain)
        a.close()
    }

    private fun drop(baseDomain: String) {
        _accounts.value = _accounts.value.filterNot { it.baseDomain == baseDomain }
        tokenStore.removeSession(baseDomain)
        if (_active.value?.baseDomain == baseDomain) {
            val next = _accounts.value.firstOrNull()
            tokenStore.setActive(next?.baseDomain)
            _active.value = next
        }
        // the last account gone (a sign-out by the person or by the suite): the Entry Code has nothing left to guard; the next sign-in offers a new one
        if (_accounts.value.isEmpty()) { jobs.cancelAll(); lock.reset(); entry.reset() }
    }

    /** Settings changed: the poll follows the interval, the lock its switch. */
    fun settingsChanged() {
        jobs.schedulePoll(if (_accounts.value.isNotEmpty()) settings.current.pollMinutes else 0)
        lock.settingChanged()
    }
}
