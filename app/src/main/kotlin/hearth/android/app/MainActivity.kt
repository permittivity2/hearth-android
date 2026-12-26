package hearth.android.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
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

class MainActivity : ComponentActivity() {
    /** A connect link that opened the app, waiting for the onboarding to take it. */
    private val pendingLink = mutableStateOf<ConnectTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        takeLink(intent)
        val graph = HearthApp.graph(this)
        setContent {
            HearthTheme(accent = Skin.parseAccent(BuildConfig.HEARTH_ACCENT)) {
                val auth by graph.authState.collectAsStateWithLifecycle()
                val link by pendingLink
                AppRoot(graph, auth, link, onLinkTaken = { pendingLink.value = null }, openUri = { uri, mime -> openUri(uri, mime) })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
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
}

@Composable
private fun AppRoot(graph: HearthGraph, auth: AuthState, link: ConnectTarget?, onLinkTaken: () -> Unit, openUri: (String, String?) -> Unit) {
    when (auth) {
        is AuthState.SignedIn -> HomeScreen(graph, auth.session, openUri = openUri)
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
