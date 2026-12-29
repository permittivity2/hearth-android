package hearth.android.core.ui

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView

/**
 * A page of the account's own suite shown inside the app (0.8.0: a mail's link to the suite that the app has no screen
 * for), never handed to the browser. The page asks for the suite's sign-in itself when it needs one. A link out of the
 * suite opens in the browser ([isSuite] says which is which).
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuitePageScreen(url: String, isSuite: (String) -> Boolean, onExternal: (String) -> Unit, onClose: () -> Unit) {
    var title by remember { mutableStateOf(android.net.Uri.parse(url).host ?: url) }
    var progress by remember { mutableStateOf(0) }
    Scaffold(topBar = {
        TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
            navigationIcon = { IconButton(onClick = onClose, modifier = Modifier.testTag("suite-page-close")) { Icon(Icons.Default.Close, "Close") } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
            AndroidView(modifier = Modifier.fillMaxSize().testTag("suite-page"), factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val u = request.url.toString()
                            if (isSuite(u)) return false
                            onExternal(u); return true
                        }
                        override fun onPageFinished(view: WebView, u: String?) { view.title?.takeIf { it.isNotBlank() }?.let { title = it } }
                    }
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                    }
                    loadUrl(url)
                }
            })
        }
    }
}
