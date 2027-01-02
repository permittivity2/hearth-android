package hearth.android.feature.chat

import android.content.Context
import android.os.Build
import com.silverliningsllc.hearth.chat.core.ChatStore
import com.silverliningsllc.hearth.chat.core.wipeLocalChatStore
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
    data object Ready : ChatPhase()
    data object SignedOut : ChatPhase()
    data object Removed : ChatPhase()
    /** The account's address is not known yet (the app asks the suite first). */
    data object NoAddress : ChatPhase()
    data class Failed(val message: String) : ChatPhase()
    /** The relay asks a second-factor code before it takes this phone's new chat identity (hearthd 0.144.0). */
    data class NeedsCode(val message: String) : ChatPhase()
    /** The relay dumped every chat setup (hearthd 0.147.0), or this store is from an older format or cannot be opened (its key is gone or changed): erased here; the person sets chat up again. */
    data object Reset : ChatPhase()
    /** Chat cannot run on this phone at all (the sign-in tokens could not be kept encrypted). */
    data class Blocked(val message: String) : ChatPhase()
}

/**
 * The chat of one attached account on this phone: the store (`noBackupFilesDir`), its device key (wrapped by the Android
 * Keystore, nothing typed), the engine and the live connection. The store opens by itself; the app going to the
 * background (or the Entry Code's hidden lock) closes it in memory -- the keys overwritten, the live connection shut --
 * and coming back opens it again. The Entry Code is the app's own gate in front of all of it.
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
    private val storeFactory: ((String) -> ChatStore)? = null,
    /** The wrapped device key of an account (tests hand in a plain one). */
    private val keysFactory: ((String) -> DeviceKeys)? = null,
    /** False while the app's own gate (the Entry Code) is closed: the store is not opened until it is. */
    private val gateOpen: () -> Boolean = { true },
    /** The realm's own name ("MailMasker") for the first-use sentence; null = the realm's domain. */
    private val realmName: () -> String? = { null },
    /** False when the app keeps the sign-in tokens in plain preferences (its Keystore refused): chat then refuses to run. */
    private val tokensEncrypted: () -> Boolean = { true },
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

    /** What the first-use sentence calls the realm. */
    fun realmLabel(): String = realmName()?.takeIf { it.isNotBlank() } ?: realm
    /** The account's address as this phone knows it (the recovery sheet says "for <address>"). */
    fun address(): String = addressOf().orEmpty()

    private var engineRef: ChatEngine? = null
    private var liveConn: LiveConnection? = null
    private val gate = Mutex()
    @Volatile private var foreground = true

    val engine: ChatEngine? get() = engineRef
    /** Open right now: the background check leaves it to the live connection. */
    val isOpen: Boolean get() = _phase.value == ChatPhase.Ready

    /** The name the relay and every peer see for this device: neutral unless the person types another (the model is a hint only). */
    val defaultLabel: String = DEFAULT_LABEL
    val modelHint: String = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" ").take(60)

    private fun keysFor(address: String): DeviceKeys = keysFactory?.invoke(address) ?: ChatFiles.deviceKeys(app, realm, address)

    private fun build(): ChatEngine? {
        engineRef?.let { return it }
        val address = addressOf()?.takeIf { '@' in it } ?: return null
        val path = ChatFiles.store(app, realm, address).path
        val store = storeFactory?.invoke(path) ?: ChatStore.open(path)
        val transport = HttpChatTransport(http(), apiBase, ResetWatch({ marks.epoch(realm) }, ::onResetSignal))
        val e = ChatEngine(store, keysFor(address), transport, address, defaultLabel, realm, marks, emit = ::onSignal)
        engineRef = e
        return e
    }

    private fun onSignal(s: ChatSignal) {
        when (s) {
            ChatSignal.Changed -> _version.value++
            is ChatSignal.Arrived -> _version.value++
        }
    }

    /** The transport saw a newer reset epoch or a `chat_reset_required`: erase and show the reset screen (after whatever is running). */
    private fun onResetSignal() { scope.launch { gate.withLock { resetInner() } } }

    /**
     * Erases this phone's chat completely: the core's wipe of the store file (any format), then the phone's own pieces
     * the core cannot reach -- the wrapped device key and the Android Keystore key that wrapped it -- and the plain marks (device, cursor, epoch, owed removals: the relay dumped the device anyway). Safe to run twice.
     */
    private fun eraseForReset() {
        liveConn?.stop(); liveConn = null
        engineRef?.close(); engineRef = null
        addressOf()?.takeIf { '@' in it }?.let { a ->
            runCatching { wipeLocalChatStore(ChatFiles.store(app, realm, a).path) }
            ChatFiles.erase(app, realm, a)
        }
        marks.setDevice(realm, null); marks.setCursor(realm, ""); marks.setEpoch(realm, null); marks.setPendingRemovals(realm, emptySet())
    }

    private fun resetInner() {
        if (_phase.value == ChatPhase.Reset) return
        eraseForReset()
        marks.setResetPending(realm, true)
        flash.value = null
        _phase.value = ChatPhase.Reset
    }

    /** "Set up chat" on the reset screen: straight to the one-button setup. */
    suspend fun acceptReset() = gate.withLock {
        marks.setResetPending(realm, false)
        arriveInner()
    }

    /** The chat tab is shown, or the app came back: where to go. */
    fun start() { scope.launch { gate.withLock { arriveInner() } } }

    private suspend fun arriveInner() {
        // the Entry Code is asked: nothing opens (no keys in memory) until the app opens it and calls onForeground
        if (!gateOpen()) { if (_phase.value !is ChatPhase.Reset) _phase.value = ChatPhase.Loading; return }
        if (!tokensEncrypted()) { _phase.value = ChatPhase.Blocked(TOKENS_PLAIN); return }
        // a reset found earlier (maybe by the background check, which cannot erase): erase now, say it, wait for the tap
        if (marks.resetPending(realm)) { if (_phase.value != ChatPhase.Reset) { eraseForReset(); _phase.value = ChatPhase.Reset }; return }
        // a store from before the strict release records no epoch: the alpha's old format, reset like the rest
        addressOf()?.takeIf { '@' in it }?.let { a ->
            if (ResetRule.oldFormat(ChatFiles.store(app, realm, a).exists(), marks.epoch(realm))) { resetInner(); return }
        }
        val e = build() ?: run { _phase.value = ChatPhase.NoAddress; return }
        retryRemovals(e)
        try {
            val info = e.info()
            if (!info.exists) {
                // a key with no store (a first use that stopped half way) goes: the setup makes a new one
                addressOf()?.takeIf { '@' in it }?.let { a -> keysFor(a).takeIf { it.present() }?.delete() }
                // asked before the screen shows, so the warning about another device is there from the start; only a
                // 404 means "none": any other failure blocks the setup (a new identity would replace the account's)
                _phase.value = when (IdentityCheck.of { e.existingIdentity() }) {
                    IdentityCheck.EXISTS -> ChatPhase.Setup(true)
                    IdentityCheck.NONE -> ChatPhase.Setup(false)
                    IdentityCheck.UNKNOWN -> ChatPhase.Failed(IdentityCheck.WORDS)
                }
                return
            }
            if (!info.open) {
                try { e.open() } catch (x: DeviceKeyLost) { resetInner(); return }
            }
            registeredOrStop(e) ?: return
            if (!stillKnown(e)) return
            ready()
        } catch (x: Throwable) {
            _phase.value = ChatPhase.Failed(x.chatWords())
        }
    }

    /** Unlocked and registered: the relay must still hold this account's chat identity (a 404 = it was reset). */
    private suspend fun stillKnown(e: ChatEngine): Boolean {
        if (!e.serverForgotMe()) return true
        resetInner()
        return false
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
    /** "Set up chat": the one button. The device key is made and kept, the store made under it, the device put on the realm. */
    suspend fun create() {
        val e = gate.withLock { build() } ?: throw ChatProblem("This phone does not know the account's address yet.")
        e.label = defaultLabel
        try {
            e.create()
        } catch (x: Throwable) {
            // the store is made; only the relay's half is missing (a code, the once-an-hour rule, no connection)
            if (e.info().exists) { registrationTrouble(e, x); return }
            throw x
        }
        gate.withLock { ready() }
    }

    /** The second-factor code the relay asked for: the identity is sent again with it. */
    suspend fun submitCode(code: String) {
        val e = engineRef ?: throw ChatProblem("Chat is not open.")
        try { e.finishRegistration(code) } catch (x: IdentityCodeNeeded) { _phase.value = ChatPhase.NeedsCode(x.message ?: ""); throw x }
        catch (x: Throwable) { registrationTrouble(e, x); return }
        gate.withLock { ready() }
    }

    /** Unlocked: is this device on the relay yet? null (and the phase set) when not and it could not be finished now. */
    private suspend fun registeredOrStop(e: ChatEngine): Unit? {
        if (e.isRegistered()) return Unit
        return try { e.finishRegistration(); Unit } catch (x: Throwable) { registrationTrouble(e, x); null }
    }

    private fun registrationTrouble(e: ChatEngine, x: Throwable) {
        _phase.value = if (x is IdentityCodeNeeded) ChatPhase.NeedsCode(x.message ?: "") else ChatPhase.Failed(
            "Chat is set up on this phone, but the realm has not taken it yet: " + x.chatWords())
    }

    /** "Forget chat on this phone": the device leaves the account, the store and its key go. */
    suspend fun forget(): Boolean {
        var removed = false
        gate.withLock {
            liveConn?.stop(); liveConn = null
            engineRef?.let { e -> removed = runCatching { e.forget() }.getOrDefault(false); e.close() }
            engineRef = null
            runCatching { addressOf()?.let { ChatFiles.erase(app, realm, it) } }
            flash.value = if (removed) "Chat on this phone was erased, and the phone was removed from your chat devices on $realm."
                else "Chat on this phone was erased. $realm could not be reached to remove this phone from your chat devices: the app tries again each time it starts or the network comes back."
            arriveInner()
        }
        return removed
    }

    /** "Start again": as "Forget chat on this phone", and then at once a new setup (a new device, a new safety number). */
    suspend fun startAgain() {
        forget()
        runCatching { create() }.onFailure { flash.value = it.chatWords() }
    }

    /** Device removals still owed to the relay (a forget or a wipe while it could not be reached): sent now. */
    private suspend fun retryRemovals(e: ChatEngine?) {
        if (marks.pendingRemovals(realm).isEmpty()) return
        val api = e?.api ?: HttpChatTransport(http(), apiBase)
        val left = runCatching { PendingRemovals.retry(marks, realm, api) }.getOrNull()
        // the "could not be reached" sentence is replaced once the relay confirmed
        if (left != null && left.isEmpty() && flash.value?.contains("could not be reached") == true) flash.value = "This phone is now removed from your chat devices on $realm."
    }

    // ---- the app's lifecycle ---------------------------------------------------------------------------------------------
    /** The app went to the background (or the hidden lock): the live connection closes and the store closes in memory (its keys overwritten). */
    fun onBackground() {
        foreground = false
        scope.launch {
            gate.withLock {
                liveConn?.stop()
                val e = engineRef ?: return@withLock
                if (_phase.value == ChatPhase.Ready) {
                    e.closeInMemory()
                    _phase.value = ChatPhase.Loading
                }
            }
        }
    }

    /** The app came back: the store opens again with the device key (nothing is asked), the live connection resumes. */
    fun onForeground() {
        foreground = true
        scope.launch {
            gate.withLock {
                when (_phase.value) {
                    ChatPhase.Loading -> arriveInner()
                    ChatPhase.Ready -> { startLive(); liveConn?.wake() }
                    else -> {}
                }
            }
        }
    }

    /** The network came back (ConnectivityManager): catch up and reopen the live connection at once. */
    fun onNetwork() {
        if (_phase.value == ChatPhase.Ready) liveConn?.wake()
        if (marks.pendingRemovals(realm).isNotEmpty()) scope.launch { retryRemovals(engineRef) }
    }

    /** The account was detached or signed out: everything stops (the store stays on the phone for a sign-in again). */
    fun close() {
        liveConn?.stop(); liveConn = null
        engineRef?.close(); engineRef = null
    }

    companion object {
        const val DEFAULT_LABEL = "Android phone"
        const val TOKENS_PLAIN = "Chat is off on this phone: its secure storage (the Android Keystore) refused to keep the sign-in tokens encrypted, so they are kept in plain storage. With such tokens anyone who copies the app's data could replace your chat identity. Chat needs a phone whose Keystore works."
    }
}

/** Is there a chat identity on the account already? Only a 404 says no; anything else is not known. */
enum class IdentityCheck {
    EXISTS, NONE, UNKNOWN;
    companion object {
        const val WORDS = "Could not check whether chat is already set up on this account: try again. (Setting chat up without knowing could replace the chat of your other devices.)"
        suspend fun of(ask: suspend () -> Boolean): IdentityCheck = try { if (ask()) EXISTS else NONE } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { UNKNOWN }
    }
}
