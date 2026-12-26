package hearth.android.app.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import hearth.android.app.ConnectLink
import hearth.android.app.ConnectTarget
import hearth.android.core.api.Suite

/**
 * The first screen: three ways in. Scan the QR code from the account page or the welcome mail; open (or paste) the
 * connect link; or type the suite's base domain and, if wanted, the address. Each ends in [onConnect].
 */
@Composable
fun OnboardingScreen(defaultBaseDomain: String, onConnect: (ConnectTarget) -> Unit) {
    var domain by rememberSaveable { mutableStateOf(defaultBaseDomain) }
    var email by rememberSaveable { mutableStateOf("") }
    var pasted by rememberSaveable { mutableStateOf("") }
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val target = ConnectLink.parse(result.contents)
        if (result.contents != null && target == null) problem = "That QR code is not a Hearth connect link."
        target?.let(onConnect)
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 32.dp)) {
        Spacer(Modifier.height(24.dp))
        Text("Hearth", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
        Spacer(Modifier.height(6.dp))
        Text("Your mail, files and notes, from your own suite. Connect this phone to it in one of three ways.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(28.dp))

        WayCard(Icons.Default.QrCodeScanner, "Scan the QR code", "Your account page (account.<your suite>) and your welcome mail show one.") {
            Button(onClick = {
                scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Point the camera at the connect code").setBeepEnabled(false).setOrientationLocked(false))
            }, modifier = Modifier.testTag("scan")) { Text("Scan") }
        }
        Spacer(Modifier.height(16.dp))

        WayCard(Icons.Default.Link, "Open your connect link", "Tap the link in your welcome mail and this app opens. Or paste it here.") {
            OutlinedTextField(value = pasted, onValueChange = { pasted = it; problem = null }, label = { Text("https://account.example.com/app/connect?u=...") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("link"))
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = {
                val t = ConnectLink.parse(pasted)
                if (t == null) problem = "That is not a connect link: it looks like https://account.<suite>/app/connect?u=<address> or hearth://connect?bd=<suite>&u=<address>." else onConnect(t)
            }, enabled = pasted.isNotBlank(), modifier = Modifier.testTag("open-link")) { Text("Open") }
        }
        Spacer(Modifier.height(16.dp))

        WayCard(Icons.Default.Keyboard, "Type your suite", "The domain your suite answers at, like example.com; the address is optional.") {
            OutlinedTextField(value = domain, onValueChange = { domain = it; problem = null }, label = { Text("Suite (base domain)") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth().testTag("domain"))
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = email, onValueChange = { email = it }, label = { Text("Your address (optional)") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth().testTag("email"))
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                val bd = runCatching { Suite.normalizeBaseDomain(domain) }.getOrNull()
                if (bd == null) problem = "'$domain' is not a domain name." else onConnect(ConnectTarget(bd, email.trim().takeIf { it.contains('@') }))
            }, enabled = domain.isNotBlank(), modifier = Modifier.testTag("continue")) { Text("Continue") }
        }

        problem?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("problem"))
        }
        Spacer(Modifier.height(24.dp))
        Text("The password is typed on your suite's own sign-in page, never here.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WayCard(icon: ImageVector, title: String, text: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(4.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) { content() }
        }
    }
}
