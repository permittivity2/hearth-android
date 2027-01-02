package hearth.android.app.onboarding

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.app.ConnectTarget
import hearth.android.app.HearthGraph
import hearth.android.core.api.Suite
import hearth.android.core.api.userMessage
import hearth.android.core.auth.AuthFlow
import hearth.android.core.auth.ClientRegistrationRequest
import hearth.android.core.auth.DiscoveredSuite
import hearth.android.core.auth.RegistrationRefused
import hearth.android.core.auth.SessionManager
import hearth.android.core.auth.StoredSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ConnectState {
    data class Working(val step: String) : ConnectState
    /** The suite is known and the app registered: the sign-in page may open. */
    data class Ready(val discovered: DiscoveredSuite, val clientId: String) : ConnectState
    data class Failed(val message: String, val canRetry: Boolean = true) : ConnectState
    data object Done : ConnectState
}

/**
 * The sign-in, step by step (`docs/architecture.md`, "Sign-in"): discover the suite, register the app with it once
 * (the client id is kept per base domain), open the login in a Custom Tab, trade the code for tokens, keep them.
 */
class ConnectViewModel(private val graph: HearthGraph, private val target: ConnectTarget) : ViewModel() {
    private val _state = MutableStateFlow<ConnectState>(ConnectState.Working("Finding ${target.baseDomain}"))
    val state: StateFlow<ConnectState> = _state.asStateFlow()
    val suite: Suite = Suite.of(target.baseDomain)
    /** Whether the login page was opened by itself already (once per screen; the button repeats it). */
    var opened: Boolean = false

    init { start() }

    fun start() {
        viewModelScope.launch {
            try {
                _state.value = ConnectState.Working("Finding ${target.baseDomain}")
                val discovered = graph.discovery.discover(suite)
                var clientId = graph.tokenStore.clientId(suite.baseDomain)
                if (clientId == null) {
                    _state.value = ConnectState.Working("Introducing this app to ${target.baseDomain}")
                    val reg = graph.registration.register(discovered.oauth, ClientRegistrationRequest(
                        redirectUris = listOf(graph.redirectUri), clientName = "${graph.appName} for Android", softwareId = "hearth-android",
                        softwareVersion = hearth.android.app.BuildConfig.VERSION_NAME))
                    clientId = reg.clientId
                    graph.tokenStore.saveClientId(suite.baseDomain, clientId)
                }
                _state.value = ConnectState.Ready(discovered, clientId)
            } catch (e: RegistrationRefused) {
                _state.value = ConnectState.Failed(e.message ?: "the registration was refused", canRetry = false)
            } catch (e: Throwable) {
                _state.value = ConnectState.Failed(e.userMessage())
            }
        }
    }

    /** The redirect came back: trade the code for tokens and sign in. */
    fun finish(result: AuthFlow.Result) {
        val ready = _state.value as? ConnectState.Ready ?: return
        when (result) {
            AuthFlow.Result.Cancelled -> _state.value = ConnectState.Failed("The sign-in was cancelled.")
            is AuthFlow.Result.Denied -> _state.value = ConnectState.Failed(result.message)
            is AuthFlow.Result.Code -> viewModelScope.launch {
                _state.value = ConnectState.Working("Getting your token")
                try {
                    val answer = graph.tokenEndpoint.exchangeCode(ready.discovered.oauth, ready.clientId, result.code, result.codeVerifier, result.redirectUri)
                    graph.signIn(StoredSession(baseDomain = suite.baseDomain, email = target.email, clientId = ready.clientId, oauth = ready.discovered.oauth,
                        tokens = SessionManager.tokensOf(answer), hearthd = ready.discovered.hearthdHint))
                    _state.value = ConnectState.Done
                } catch (e: Throwable) {
                    _state.value = ConnectState.Failed(e.userMessage())
                }
            }
        }
    }

    /** A registration the login no longer knows (the app was removed on the admin page): forget the id and try again. */
    fun forgetRegistrationAndRetry() {
        graph.tokenStore.forgetClientId(suite.baseDomain)
        start()
    }
}

@Composable
fun ConnectScreen(graph: HearthGraph, target: ConnectTarget, onBack: () -> Unit, onDone: () -> Unit = {}, forceLogin: Boolean = false) {
    val vm: ConnectViewModel = viewModel(key = "connect/${target.baseDomain}", factory = viewModelFactory { initializer { ConnectViewModel(graph, target) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val flow = remember { AuthFlow(context) }
    DisposableEffect(flow) { onDispose { flow.dispose() } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> vm.finish(flow.parse(r.data)) }

    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
        Text(target.baseDomain, style = MaterialTheme.typography.headlineSmall)
        target.email?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Spacer(Modifier.height(32.dp))
        when (val s = state) {
            is ConnectState.Working -> { CircularProgressIndicator(); Spacer(Modifier.height(16.dp)); Text(s.step, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            is ConnectState.Ready -> {
                Text("Sign in on your suite's own page. The password never passes through this app; the suite asks whether to allow it.", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                s.discovered.hearthdHint?.let { Text("hearthd $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)) }
                Spacer(Modifier.height(24.dp))
                Button(onClick = { launcher.launch(flow.authorizationIntent(vm.suite, s.discovered.oauth, s.clientId, graph.redirectUri, target.email, forceLogin)) }) { Text("Sign in at login.${target.baseDomain}") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onBack) { Text("Not this suite") }
            }
            is ConnectState.Failed -> {
                Text(s.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                Spacer(Modifier.height(24.dp))
                Row {
                    OutlinedButton(onClick = onBack) { Text("Back") }
                    Spacer(Modifier.width(12.dp))
                    if (s.canRetry) Button(onClick = { vm.start() }) { Text("Try again") }
                    else OutlinedButton(onClick = { vm.forgetRegistrationAndRetry() }) { Text("Register again") }
                }
            }
            ConnectState.Done -> { Text("Connected.", color = MaterialTheme.colorScheme.primary) }
        }
    }
    // the sign-in page opens by itself once the suite is known; the button stays for a second try
    LaunchedEffect(state) {
        val s = state
        if (s is ConnectState.Done) onDone()
        if (s is ConnectState.Ready && !vm.opened) {
            vm.opened = true
            launcher.launch(flow.authorizationIntent(vm.suite, s.discovered.oauth, s.clientId, graph.redirectUri, target.email, forceLogin))
        }
    }
}
