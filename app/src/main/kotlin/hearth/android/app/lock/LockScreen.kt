package hearth.android.app.lock

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** The authenticators the lock accepts: a fingerprint or face, else the device's PIN, pattern or password. */
const val LOCK_AUTHENTICATORS = BIOMETRIC_STRONG or BIOMETRIC_WEAK or DEVICE_CREDENTIAL

/** Whether this device can lock the app at all (something is enrolled). */
fun canLock(context: Context): Boolean = BiometricManager.from(context).canAuthenticate(LOCK_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

/** Why it cannot, in words, or null when it can. */
fun lockUnavailableReason(context: Context): String? = when (BiometricManager.from(context).canAuthenticate(LOCK_AUTHENTICATORS)) {
    BiometricManager.BIOMETRIC_SUCCESS -> null
    BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "No screen lock is set on this phone; set one in the system settings to lock the app."
    BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> "This phone has no way to lock the app."
    BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> "The phone's lock is not available right now."
    else -> "This phone cannot lock the app."
}

/** Shows the system prompt; [onResult] gets true when the person passed. */
fun promptUnlock(activity: FragmentActivity, appName: String, onResult: (Boolean, String?) -> Unit) {
    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true, null)
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false, if (errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON || errorCode == BiometricPrompt.ERROR_CANCELED) null else errString.toString())
        override fun onAuthenticationFailed() {}
    })
    val info = BiometricPrompt.PromptInfo.Builder().setTitle("Unlock $appName").setSubtitle("Your mail, files and notes stay behind the phone's lock.").setAllowedAuthenticators(LOCK_AUTHENTICATORS).build()
    prompt.authenticate(info)
}

/** The screen over everything while locked: one button, the prompt opens by itself first. */
@Composable
fun LockScreen(appName: String, suite: String?, onUnlock: () -> Unit, problem: String?) {
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!asked) { asked = true; onUnlock() } }
    Surface(Modifier.fillMaxSize().testTag("lock-screen"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Text(appName, style = MaterialTheme.typography.headlineSmall)
            suite?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Spacer(Modifier.height(24.dp))
            Text("Locked. Unlock with your fingerprint, face or the phone's screen lock.", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            problem?.let { Spacer(Modifier.height(12.dp)); Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(24.dp))
            Button(onClick = onUnlock, modifier = Modifier.testTag("unlock")) { Text("Unlock") }
        }
    }
}
