package hearth.android.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import hearth.android.app.entry.EntryGate
import hearth.android.app.entry.EntryOffer
import hearth.android.app.entry.EntrySetup
import hearth.android.app.entry.hiddenLock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import hearth.android.app.home.HomeScreen
import hearth.android.app.onboarding.ConnectScreen
import hearth.android.app.onboarding.OnboardingScreen
import hearth.android.core.ui.HearthTheme
import hearth.android.core.ui.Skin

/** A message a notification asked to open, of the account [baseDomain]. */
data class OpenMessage(val baseDomain: String, val mailbox: String, val uid: Long)

/** A FragmentActivity (the OAuth redirect and the system's fragments want one); Compose does not mind. */
class MainActivity : FragmentActivity() {
    /** A connect link that opened the app, waiting for the onboarding to take it. */
    private val pendingLink = mutableStateOf<ConnectTarget?>(null)
    /** A message to open (a notification was tapped), waiting for the home screen. */
    private val pendingOpen = mutableStateOf<OpenMessage?>(null)
    /** Whether the activity is in front and active (false from onPause): the recents picture is blank whenever it is not. */
    private var resumed = false
    /** The chat notification was tapped: the home screen opens the Chat tab. */
    private val pendingChat = mutableStateOf(false)

    private val foregroundWatch = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            val graph = HearthApp.graph(this@MainActivity)
            graph.lock.onForeground()
            // chat: the store opens again by itself (the phone's device key) and the live connection wakes -- but only
            // when the app is not locked; with the Entry Code asked, graph.opened() does it after the right code
            if (!graph.lock.locked.value) graph.accounts.value.forEach { it.chatIfStarted?.onForeground() }
        }
        override fun onStop(owner: LifecycleOwner) {
            val graph = HearthApp.graph(this@MainActivity)
            graph.lock.onBackground()
            // chat: the store closes in memory (its keys overwritten) and the live connection closes whenever the app is not in front
            graph.accounts.value.forEach { it.chatIfStarted?.onBackground() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        takeLink(intent)
        takeOpen(intent)
        val graph = HearthApp.graph(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(foregroundWatch)
        graph.lock.onForeground()
        // the recents picture and the window's secure flag follow the lock (and the code being set at all)
        lifecycleScope.launch { kotlinx.coroutines.flow.combine(graph.lock.locked, graph.entry.enabled) { a, b -> a to b }.collect { applySecure() } }
        setContent {
            val look by HearthApp.graph(this).settings.state.collectAsState()
            val dark = look.theme.isDark(androidx.compose.foundation.isSystemInDarkTheme())
            // the status and navigation bars' icons follow the chosen look, not only the phone's
            androidx.compose.runtime.LaunchedEffect(dark) {
                val t = android.graphics.Color.TRANSPARENT
                val style = if (dark) androidx.activity.SystemBarStyle.dark(t) else androidx.activity.SystemBarStyle.light(t, t)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            HearthTheme(accent = Skin.parseAccent(BuildConfig.HEARTH_ACCENT), darkTheme = dark) {
                val active by graph.active.collectAsStateWithLifecycle()
                val locked by graph.lock.locked.collectAsStateWithLifecycle()
                val link by pendingLink
                val open by pendingOpen
                val chatOpen by pendingChat
                val codeOn by graph.entry.enabled.collectAsStateWithLifecycle()
                var offer by androidx.compose.runtime.remember { mutableStateOf(!graph.entry.offerAnswered()) }
                var offerSetup by androidx.compose.runtime.remember { mutableStateOf(false) }
                val density = androidx.compose.ui.platform.LocalDensity.current
                val top = WindowInsets.statusBars.getTop(density)
                var width by androidx.compose.runtime.remember { mutableStateOf(0) }
                Box(Modifier.fillMaxSize().onSizeChanged { width = it.width }.hiddenLock(
                    zone = { if (codeOn && !locked && width > 0) with(density) { androidx.compose.ui.geometry.Rect(48.dp.toPx(), 0f, width * 0.7f, top + 64.dp.toPx()) } else null },
                    onLock = { graph.hiddenLock() },
                )) {
                    AppRoot(graph, active, link, open, chatOpen, onLinkTaken = { pendingLink.value = null }, onOpenTaken = { pendingOpen.value = null }, onChatTaken = { pendingChat.value = false }, openUri = { uri, mime -> openUri(uri, mime) })
                    val realm = active?.account?.collectAsStateWithLifecycle()?.value?.realmName?.takeIf { it.isNotBlank() }
                    if (locked && active != null) EntryGate(graph.entry, graph.appName, realm, active!!.baseDomain, onOpened = { graph.opened() },
                        signIn = { onDone, onCancel -> hearth.android.app.onboarding.ConnectScreen(graph, ConnectTarget(active!!.baseDomain, active!!.session?.email), onBack = onCancel, onDone = onDone, forceLogin = true) })
                    // the first launch after signing in (and once after an update that took the old lock away): an Entry Code, or not now
                    else if (active != null && offer && !codeOn) {
                        if (offerSetup) EntrySetup("Entry Code", "Choose the code that will open this app. Nothing else will.",
                            onSave = { k, t, p -> graph.entry.set(k, t, p); graph.entryChanged(); offer = false }, onCancel = { offerSetup = false })
                        else EntryOffer(oldLockWasOn = graph.oldLockWasOn, onSet = { offerSetup = true }, onNotNow = { graph.entry.answerOffer(); offer = false })
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(foregroundWatch)
        super.onDestroy()
    }

    override fun onPause() { resumed = false; applySecure(); super.onPause() }
    override fun onResume() { super.onResume(); resumed = true; applySecure() }

    /**
     * With an Entry Code set, the recents picture is blank: FLAG_SECURE whenever the app is locked or not in front (set in
     * onPause, before the system takes its snapshot), and on Android 13+ the system's own switch for the snapshot.
     */
    private fun applySecure() {
        val graph = HearthApp.graph(this)
        val on = graph.entry.hasCode()
        val secure = hearth.android.app.entry.EntryGuard.secureWindow(on, graph.lock.locked.value, resumed)
        if (secure) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!on)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
        takeOpen(intent)
    }

    /** A notification was tapped: its account comes to the screen (a 0.3.x notification names none: the active one), then the message. */
    private fun takeOpen(intent: Intent?) {
        val graph = HearthApp.graph(this)
        // MainActivity is exported: a notification's actions count only with this install's token (IntentToken)
        if (intent?.action in setOf(ACTION_OPEN_CHAT, ACTION_OPEN_ACCOUNT, ACTION_OPEN_MESSAGE) &&
            !IntentToken.matches(intent?.getStringExtra(IntentToken.EXTRA), graph.intentToken)) return
        if (intent?.action == ACTION_OPEN_CHAT) {
            intent.getStringExtra(EXTRA_OPEN_ACCOUNT)?.takeIf { graph.account(it) != null }?.let { graph.switchTo(it); graph.chatNotifier.cancel(it) }
            pendingChat.value = true
            return
        }
        if (intent?.action == ACTION_OPEN_ACCOUNT) { intent.getStringExtra(EXTRA_OPEN_ACCOUNT)?.let { graph.switchTo(it) }; return }
        // a tapped event reminder: its account comes to the screen, the home screen follows CalendarLinks to the event
        hearth.android.feature.calendar.CalendarLinks.of(intent)?.let { e ->
            if (graph.account(e.baseDomain) != null) { graph.switchTo(e.baseDomain); hearth.android.feature.calendar.CalendarLinks.pending.value = e }
            return
        }
        if (intent?.action != ACTION_OPEN_MESSAGE) return
        val account = intent.getStringExtra(EXTRA_OPEN_ACCOUNT)?.takeIf { graph.account(it) != null } ?: graph.active.value?.baseDomain ?: return
        val mailbox = intent.getStringExtra(EXTRA_OPEN_MAILBOX) ?: return
        val uid = intent.getLongExtra(EXTRA_OPEN_UID, 0L).takeIf { it > 0 } ?: return
        graph.notifier.dismiss(account, mailbox, uid)
        graph.switchTo(account)
        pendingOpen.value = OpenMessage(account, mailbox, uid)
    }

    /** A connect link: the onboarding takes it; with accounts attached it attaches another (or shows the one already attached). */
    private fun takeLink(intent: Intent?) {
        val target = ConnectLink.parse(intent?.dataString) ?: return
        val graph = HearthApp.graph(this)
        if (graph.account(target.baseDomain) != null) {
            graph.switchTo(target.baseDomain)
            Toast.makeText(this, "${target.baseDomain} is attached already.", Toast.LENGTH_LONG).show()
            return
        }
        pendingLink.value = target
    }

    private fun openUri(uri: String, mime: String?) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), mime ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(Intent.createChooser(view, "Open with")) }.onFailure { Toast.makeText(this, "No app opens this file", Toast.LENGTH_SHORT).show() }
    }

    companion object {
        const val ACTION_OPEN_MESSAGE = "hearth.android.app.OPEN_MESSAGE"
        const val ACTION_OPEN_ACCOUNT = "hearth.android.app.OPEN_ACCOUNT"
        const val ACTION_OPEN_CHAT = "hearth.android.app.OPEN_CHAT"
        const val EXTRA_OPEN_ACCOUNT = "hearth.open_account"
        const val EXTRA_OPEN_MAILBOX = "hearth.open_mailbox"
        const val EXTRA_OPEN_UID = "hearth.open_uid"
    }
}

@Composable
private fun AppRoot(graph: HearthGraph, active: AccountGraph?, link: ConnectTarget?, open: OpenMessage?, chatOpen: Boolean, onLinkTaken: () -> Unit, onOpenTaken: () -> Unit, onChatTaken: () -> Unit, openUri: (String, String?) -> Unit) {
    when (active) {
        // a switch of account starts the tabs afresh: every screen and view model is the new account's
        is AccountGraph -> androidx.compose.runtime.key(active.baseDomain) {
            HomeScreen(graph, active, openUri = openUri, open = open?.takeIf { it.baseDomain == active.baseDomain }, onOpenTaken = onOpenTaken, link = link, onLinkTaken = onLinkTaken,
                chatOpen = chatOpen, onChatTaken = onChatTaken)
        }
        null -> {
            val nav = rememberNavController()
            NavHost(nav, startDestination = if (link != null) "connect/${link.baseDomain}?u=${Uri.encode(link.email ?: "")}" else "onboarding") {
                composable("onboarding") {
                    OnboardingScreen(defaultBaseDomain = graph.defaultBaseDomain, onConnect = { target -> nav.navigate("connect/${target.baseDomain}?u=${Uri.encode(target.email ?: "")}") })
                }
                composable("connect/{bd}?u={u}") { entry ->
                    val bd = entry.arguments?.getString("bd") ?: ""
                    val u = entry.arguments?.getString("u")?.takeIf { it.isNotBlank() }
                    ConnectScreen(graph, ConnectTarget(bd, u), onBack = { onLinkTaken(); nav.popBackStack("onboarding", inclusive = false).also { if (!it) nav.navigate("onboarding") } })
                }
            }
        }
    }
}
