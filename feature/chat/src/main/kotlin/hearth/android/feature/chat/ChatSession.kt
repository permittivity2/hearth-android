package hearth.android.feature.chat

import android.content.Context
import android.os.Build
import com.silverliningsllc.hearth.chat.core.ChatException
import com.silverliningsllc.hearth.chat.core.ChatStore
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import hearth.android.core.api.ApiError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/** Where the chat of one account stands on this phone. */
sealed class ChatPhase {
    data object Loading : ChatPhase()
    /** No chat store here yet: first use. [existing]: the account has a chat identity on another device already. */
    data class Setup(val existing: Boolean) : ChatPhase()
    data class Locked(val info: ChatInfo) : ChatPhase()
    data object Ready : ChatPhase()
    data object SignedOut : ChatPhase()
    data object Removed : ChatPhase()
    /** The account's address is not known yet (the app asks the suite first). */
    data object NoAddress : ChatPhase()
    data class Failed(val message: String) : ChatPhase()
}

/**
 * The chat of one attached account on this phone: the store (`noBackupFilesDir`, the Keystore's device key, the boot
 * id), the engine, the live connection, and the lock's lifecycle -- the app going to the background locks the store
 * (the keys in memory overwritten; a daily/weekly unlock resumes on return, an every-open one asks), the first open
 * after a restart always asks (the core's boot check), "Lock now" forgets the cached unlock.
 */
class ChatSession(
    context: Context,
    val realm: String,
    private val addressOf: () -> String?,
    private val http: () -> OkHttpClient,
    val marks: ChatMarks,
    private val sockets: (OkHttpClient) -> LiveSocketFactory = { OkHttpLiveSockets(it) },
    private val apiBase: String = "https://api.$realm/api/v1/chat",
    private val liveUrl: String = "wss://chat.$realm/api/live",
    private val storeFactory: ((String, KeystoreSecret) -> ChatStore)? = null,
) {
    private val app = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _phase = MutableStateFlow<ChatPhase>(ChatPhase.Loading)
    val phase: StateFlow<ChatPhase> = _phase.asStateFlow()
    private val _live = MutableStateFlow("offline")
    val live: StateFlow<String> = _live.asStateFlow()
    /** Bumped whenever the conversations changed: the screens read them again. */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()
    /** A sentence for the screen once (a wipe, a removed device ...). */
    val flash = MutableStateFlow<String?>(null)

    private var engineRef: ChatEngine? = null
    private var secret: KeystoreSecret? = null
    private var liveConn: LiveConnection? = null
    private val gate = Mutex()
    @Volatile private var foreground = true

    val engine: ChatEngine? get() = engineRef
    /** Open and unlocked right now: the background check leaves it to the live connection. */
    val isOpen: Boolean get() = _phase.value == ChatPhase.Ready

    val defaultLabel: String = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" ").ifBlank { "Android phone" }.take(60)

    private fun build(): ChatEngine? {
        engineRef?.let { return it }
        val address = addressOf()?.takeIf { '@' in it } ?: return null
        val s = KeystoreSecret(ChatFiles.keyAlias(realm, address))
        val path = ChatFiles.store(app, realm, address).path
        val store = storeFactory?.invoke(path, s) ?: ChatStore.open(path, s, AndroidBootId(app))
        val transport = HttpChatTransport(http(), apiBase)
        val e = ChatEngine(store, transport, address, defaultLabel, realm, marks, emit = ::onSignal)
        secret = s
        engineRef = e
        return e
    }

    private fun onSignal(s: ChatSignal) {
        when (s) {
            ChatSignal.Changed -> _version.value++
            is ChatSignal.Arrived -> _version.value++
            ChatSignal.Wiped -> {
                flash.value = "Too many wrong passcodes: chat on this phone was erased, as you had asked."
                scope.launch { rebuild() }
            }
        }
    }

    private suspend fun rebuild() = gate.withLock {
        liveConn?.stop(); liveConn = null
        engineRef?.close(); engineRef = null
        secret?.delete(); secret = null
        arriveInner()
    }

    /** The chat tab is shown, or the app came back: where to go. */
    fun start() { scope.launch { gate.withLock { arriveInner() } } }

    private suspend fun arriveInner() {
        val e = build() ?: run { _phase.value = ChatPhase.NoAddress; return }
        try {
            val info = e.info()
            if (!info.exists) {
                // asked before the screen shows, so the warning about another device is there from the start
                val existing = runCatching { e.existingIdentity() }.getOrDefault(false)
                _phase.value = ChatPhase.Setup(existing)
                return
            }
            if (!info.unlocked) {
                val st = info.status
                if (st != null && st.resumable && !info.manualLock) {
                    try { e.resume(); ready(); return } catch (x: ChatException) { /* the passcode then */ }
                }
                _phase.value = ChatPhase.Locked(e.info())
                return
            }
            ready()
        } catch (x: Throwable) {
            _phase.value = ChatPhase.Failed(x.chatWords())
        }
    }

    private fun ready() {
        _phase.value = ChatPhase.Ready
        _version.value++
        if (foreground) startLive()
    }

    private fun startLive() {
        val e = engineRef ?: return
        val l = liveConn ?: LiveConnection(liveUrl, host(e), sockets(http()), SystemLiveClock, scope,
            onState = { _live.value = it }, onTrouble = ::trouble).also { liveConn = it }
        l.start()
    }

    private fun trouble(what: String) {
        scope.launch {
            when (what) {
                "signed-out" -> _phase.value = ChatPhase.SignedOut
                "device-removed" -> _phase.value = ChatPhase.Removed
            }
        }
    }

    private fun host(e: ChatEngine): LiveHost {
        val frames = Channel<ChangesPage>(Channel.UNLIMITED)
        scope.launch { for (p in frames) runCatching { e.ingest(p) }.onFailure { t -> if (t is ApiError && (t.status == 401 || t.status == 403)) trouble(if (t.status == 401) "signed-out" else "device-removed") } }
        return object : LiveHost {
            override fun cursor() = e.cursor
            override fun device() = e.api.device
            override fun syncOnce(onError: (Throwable) -> Unit) { scope.launch { runCatching { e.sync() }.onFailure(onError) } }
            override fun ingestFrame(page: ChangesPage, onError: (Throwable) -> Unit) { frames.trySend(page) }
            override suspend fun waitOnce() = e.waitOnce()
            override fun setAckHook(hook: ((String) -> Unit)?) { e.ackHook = hook }
        }
    }

    // ---- the screens' calls --------------------------------------------------------------------------------------------
    suspend fun create(passcode: Passcode, window: UnlockWindow, wipeAfter: UInt, label: String) {
        val e = gate.withLock { build() } ?: throw ChatProblem("This phone does not know the account's address yet.")
        e.label = label.trim().ifBlank { defaultLabel }.take(60)
        e.create(passcode, window, wipeAfter)
        gate.withLock { ready() }
    }

    suspend fun unlock(passcode: Passcode) {
        val e = engineRef ?: throw ChatProblem("Chat is not open.")
        try {
            e.unlock(passcode)
        } catch (x: ChatException) {
            if (x is ChatException.Wiped) { rebuild(); throw x }
            _phase.value = ChatPhase.Locked(e.info())
            throw x
        }
        gate.withLock { ready() }
    }

    /** "Lock now": the cached unlock goes too. */
    suspend fun lockNow() {
        val e = engineRef ?: return
        liveConn?.stop()
        e.lockHard()
        _phase.value = ChatPhase.Locked(e.info())
    }

    /** "Forget chat on this phone" (or "Forgot your passcode?"): the device leaves the account, the store and its key go. */
    suspend fun forget() {
        gate.withLock {
            liveConn?.stop(); liveConn = null
            engineRef?.let { runCatching { it.forget() }; it.close() }
            engineRef = null
            (secret ?: addressOf()?.let { KeystoreSecret(ChatFiles.keyAlias(realm, it)) })?.delete()
            secret = null
            runCatching { addressOf()?.let { ChatFiles.store(app, realm, it).delete() } }
            arriveInner()
        }
    }

    // ---- the app's lifecycle ---------------------------------------------------------------------------------------------
    /** The app went to the background: the live connection closes and the store locks (its keys leave memory). */
    fun onBackground() {
        foreground = false
        scope.launch {
            gate.withLock {
                liveConn?.stop()
                val e = engineRef ?: return@withLock
                if (_phase.value == ChatPhase.Ready) {
                    e.lockSoft()
                    _phase.value = ChatPhase.Locked(e.info())
                }
            }
        }
    }

    /** The app came back: a daily/weekly unlock resumes on this boot, an every-open one shows the lock. */
    fun onForeground() {
        foreground = true
        scope.launch {
            gate.withLock {
                if (engineRef == null) return@withLock
                when (_phase.value) {
                    is ChatPhase.Locked -> arriveInner()
                    ChatPhase.Ready -> { startLive(); liveConn?.wake() }
                    else -> {}
                }
            }
        }
    }

    /** The network came back (ConnectivityManager): catch up and reopen the live connection at once. */
    fun onNetwork() { if (_phase.value == ChatPhase.Ready) liveConn?.wake() }

    /** The account was detached or signed out: everything stops (the store stays on the phone for a sign-in again). */
    fun close() {
        liveConn?.stop(); liveConn = null
        engineRef?.close(); engineRef = null
    }
}
