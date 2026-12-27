package hearth.android.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import hearth.android.app.lock.LockScreen
import hearth.android.app.lock.canLock
import hearth.android.app.lock.promptUnlock
import androidx.compose.foundation.layout.Box
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import hearth.android.app.home.HomeScreen
import hearth.android.app.onboarding.ConnectScreen
import hearth.android.app.onboarding.OnboardingScreen
import hearth.android.core.auth.AuthState
import hearth.android.core.ui.HearthTheme
import hearth.android.core.ui.Skin

/** A message a notification asked to open. */
data class OpenMessage(val mailbox: String, val uid: Long)

/** A FragmentActivity for BiometricPrompt's sake; Compose does not mind. */
class MainActivity : FragmentActivity() {
    /** A connect link that opened the app, waiting for the onboarding to take it. */
    private val pendingLink = mutableStateOf<ConnectTarget?>(null)
    /** A message to open (a notification was tapped), waiting for the home screen. */
    private val pendingOpen = mutableStateOf<OpenMessage?>(null)
    private val lockProblem = mutableStateOf<String?>(null)

    private val foregroundWatch = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) { HearthApp.graph(this@MainActivity).lock.onForeground() }
        override fun onStop(owner: LifecycleOwner) { HearthApp.graph(this@MainActivity).lock.onBackground() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        takeLink(intent)
        takeOpen(intent)
        val graph = HearthApp.graph(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(foregroundWatch)
        graph.lock.onForeground()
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
                val auth by graph.authState.collectAsStateWithLifecycle()
                val locked by graph.lock.locked.collectAsStateWithLifecycle()
                val link by pendingLink
                val open by pendingOpen
                val problem by lockProblem
                Box {
                    AppRoot(graph, auth, link, open, onLinkTaken = { pendingLink.value = null }, onOpenTaken = { pendingOpen.value = null }, openUri = { uri, mime -> openUri(uri, mime) })
                    if (locked && auth is AuthState.SignedIn) LockScreen(graph.appName, (auth as AuthState.SignedIn).session.baseDomain, onUnlock = { unlock() }, problem = problem)
                }
            }
        }
    }

    override fun onDestroy() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(foregroundWatch)
        super.onDestroy()
    }

    private fun unlock() {
        val graph = HearthApp.graph(this)
        if (!canLock(this)) { graph.lock.unlocked(); return }   // nothing enrolled any more: the lock cannot hold
        promptUnlock(this, graph.appName) { ok, problem -> if (ok) graph.lock.unlocked() else lockProblem.value = problem }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
        takeOpen(intent)
    }

    private fun takeOpen(intent: Intent?) {
        if (intent?.action != ACTION_OPEN_MESSAGE) return
        val mailbox = intent.getStringExtra(EXTRA_OPEN_MAILBOX) ?: return
        val uid = intent.getLongExtra(EXTRA_OPEN_UID, 0L).takeIf { it > 0 } ?: return
        HearthApp.graph(this).notifier.dismiss(mailbox, uid)
        pendingOpen.value = OpenMessage(mailbox, uid)
    }

    private fun takeLink(intent: Intent?) {
        val target = ConnectLink.parse(intent?.dataString) ?: return
        if (HearthApp.graph(this).sessions.isSignedIn) {
            Toast.makeText(this, "Already signed in to ${HearthApp.graph(this).sessions.session?.baseDomain}. Sign out first to connect ${target.baseDomain}.", Toast.LENGTH_LONG).show()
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
        const val EXTRA_OPEN_MAILBOX = "hearth.open_mailbox"
        const val EXTRA_OPEN_UID = "hearth.open_uid"
    }
}

@Composable
private fun AppRoot(graph: HearthGraph, auth: AuthState, link: ConnectTarget?, open: OpenMessage?, onLinkTaken: () -> Unit, onOpenTaken: () -> Unit, openUri: (String, String?) -> Unit) {
    when (auth) {
        is AuthState.SignedIn -> HomeScreen(graph, auth.session, openUri = openUri, open = open, onOpenTaken = onOpenTaken)
        AuthState.SignedOut -> {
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
