package hearth.android.feature.mail

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import hearth.android.core.api.MailAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/** "#rrggbb" of a Compose colour, for the mail's own style. */
private fun Color.hex(): String = String.format("#%06x", toArgb() and 0xffffff)

/** The dark colours of the app's skin for a mail that sets none; null on a light skin. */
@Composable
fun mailDarkColours(): HtmlMail.Colours? {
    val c = MaterialTheme.colorScheme
    return if (c.background.luminance() < 0.5f) HtmlMail.Colours(c.surface.hex(), c.onSurface.hex(), c.primary.hex(), c.onSurfaceVariant.hex()) else null
}

/**
 * An HTML mail in a WebView with nothing of its own allowed (0.9.0): no JavaScript, no files, no content providers,
 * no network unless [loadImages]; every link a tap hands to [onLink] (the app decides, as for links in text); the
 * inline parts (`cid:`) answered from [part]; pinch to zoom. A mail with colours of its own is shown on a light page in
 * dark mode (its colours were chosen for one); one without takes the app's dark colours (HtmlMail).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlMailView(prepared: HtmlMail.Prepared, loadImages: Boolean, onLink: (String) -> Unit, part: suspend (String) -> Pair<String, ByteArray>?, modifier: Modifier = Modifier,
                 /** The page could not be shown (the main document failed): the screen falls back to the text. */
                 onFailed: (String) -> Unit = {},
                 /** The page finished: its content height in CSS pixels and its title (tests). */
                 onShown: (Int, String?) -> Unit = { _, _ -> },
                 /**
                  * Every request the page makes, with the filter's verdict, before it is answered (0.13.0: the tests count
                  * what would leave the phone). A non-null answer is used instead of the network (tests only).
                  */
                 onRequest: (String, HtmlMail.Intercept) -> WebResourceResponse? = { _, _ -> null }) {
    val failed by rememberUpdatedState(onFailed)
    val done by rememberUpdatedState(onShown)
    val link by rememberUpdatedState(onLink)
    val fetch by rememberUpdatedState(part)
    val images by rememberUpdatedState(loadImages)
    val requested by rememberUpdatedState(onRequest)
    val darkSkin = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val lightPage = prepared.ownColours && darkSkin
    AndroidView(
        modifier = modifier.fillMaxWidth().then(if (lightPage) Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White) else Modifier).testTag("html-mail"),
        factory = { ctx ->
            WebView(ctx).apply {
                layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                minimumHeight = (48 * ctx.resources.displayMetrics.density).toInt()
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                settings.setGeolocationEnabled(false)
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                settings.setSupportZoom(true)
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
                isVerticalScrollBarEnabled = false
                setBackgroundColor(if (lightPage) android.graphics.Color.WHITE else android.graphics.Color.TRANSPARENT)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val url = request.url.toString()
                        if (!url.startsWith(HtmlMail.BASE)) link(url)
                        return true
                    }
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val url = request.url.toString()
                        val verdict = HtmlMail.intercept(url, request.isForMainFrame, images)
                        requested(url, verdict)?.let { return it }
                        HtmlMailProbe.observer?.invoke(url, verdict)?.let { return it }
                        return when (verdict) {
                            HtmlMail.Intercept.PASS -> null
                            HtmlMail.Intercept.CID -> {
                                val got = runCatching { runBlocking { fetch(url) } }.getOrNull()
                                if (got != null) WebResourceResponse(got.first, null, ByteArrayInputStream(got.second)) else empty()
                            }
                            // nothing leaves the phone for a mail until its remote content is allowed (images, style sheets, fonts)
                            HtmlMail.Intercept.EMPTY -> empty()
                        }
                    }
                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                        if (request.isForMainFrame) failed("${error.errorCode} ${error.description}")
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                        if (request.isForMainFrame) failed("HTTP ${errorResponse.statusCode}")
                    }
                    override fun onPageFinished(view: WebView, url: String?) {
                        HtmlMailProbe.shown.incrementAndGet()
                        // the height comes with the first layout after the load: asked a few times, then said as it is
                        var tries = 0
                        fun report() { if (view.contentHeight > 0 || ++tries >= 25) done(view.contentHeight, view.title) else view.postDelayed({ report() }, 200) }
                        view.postDelayed({ report() }, 100)
                    }
                }
            }
        },
        update = { view ->
            if (view.tag != prepared.html) {
                view.tag = prepared.html
                view.setBackgroundColor(if (lightPage) android.graphics.Color.WHITE else android.graphics.Color.TRANSPARENT)
                view.loadDataWithBaseURL(HtmlMail.BASE, prepared.html, "text/html", "utf-8", null)
            }
        },
    )
}

/**
 * The device tests' window into every mail page the app shows (0.13.0): each request with the filter's verdict (an
 * answer given here replaces the network), and how many pages finished. Null in the app.
 */
object HtmlMailProbe {
    @Volatile var observer: ((String, HtmlMail.Intercept) -> WebResourceResponse?)? = null
    val shown = java.util.concurrent.atomic.AtomicInteger(0)
}

private fun empty() = WebResourceResponse("text/plain", "utf-8", 200, "OK", emptyMap(), ByteArrayInputStream(ByteArray(0)))

/**
 * Roundcube's banner (0.13.0) above a mail whose remote content was blocked: amber, "To protect your privacy remote
 * content has been blocked.", an Allow button (once) and beside it a small menu: Allow once / Always allow from <sender>.
 */
@Composable
fun RemoteContentBanner(sender: String?, onAllowOnce: () -> Unit, onAlways: (() -> Unit)?) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val bg = if (dark) Color(0xFF8C7433) else Color(0xFFFFF3CD)
    val fg = if (dark) Color(0xFFFFF8E6) else Color(0xFF5C4400)
    val button = if (dark) Color(0xFF1F5F8B) else Color(0xFF1F6FA8)
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(bg).padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp).testTag("remote-banner"),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Warning, null, tint = fg.copy(alpha = 0.85f))
        Spacer(Modifier.width(10.dp))
        Text("To protect your privacy remote content has been blocked.", style = MaterialTheme.typography.bodyMedium, color = fg, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(6.dp))
        Box {
            Row(Modifier.clip(RoundedCornerShape(4.dp)).background(button), verticalAlignment = Alignment.CenterVertically) {
                Text("Allow", color = Color.White, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clickable(onClick = onAllowOnce).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp).testTag("allow-remote"))
                Box(Modifier.width(1.dp).height(20.dp).background(Color.White.copy(alpha = 0.4f)))
                Icon(Icons.Default.ArrowDropDown, "More ways to allow", tint = Color.White,
                    modifier = Modifier.clickable { menu = true }.padding(horizontal = 4.dp, vertical = 6.dp).testTag("allow-menu"))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Allow once") }, onClick = { menu = false; onAllowOnce() }, modifier = Modifier.testTag("allow-once"))
                if (onAlways != null && sender != null) DropdownMenuItem(text = { Text("Always allow from $sender") }, onClick = { menu = false; onAlways() }, modifier = Modifier.testTag("allow-always"))
            }
        }
    }
}

/**
 * The inline images of a mail the suite answered as text (its image parts without a file name), drawn under the text
 * as they were in the mail; each fetched through mail-attachment and scaled down to the screen.
 */
@Composable
fun InlineImages(images: List<MailAttachment>, bytes: suspend (MailAttachment) -> ByteArray?, onOpen: (MailAttachment) -> Unit) {
    images.forEach { a ->
        var bmp by remember(a.index) { mutableStateOf<android.graphics.Bitmap?>(null) }
        var failed by remember(a.index) { mutableStateOf(false) }
        LaunchedEffect(a.index) {
            val b = bytes(a)
            bmp = b?.let { withContext(Dispatchers.Default) { decodeScaled(it, 1600) } }
            failed = bmp == null
        }
        val img = bmp
        when {
            img != null -> Image(img.asImageBitmap(), contentDescription = a.name ?: "image", contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().heightIn(max = 1200.dp).padding(vertical = 6.dp).clip(RoundedCornerShape(6.dp)).clickable { onOpen(a) }.testTag("inline-image"))
            failed -> Text("(an image of the mail could not be shown)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> Spacer(Modifier.height(24.dp))
        }
    }
}

/** A bitmap no wider than [maxWidth] pixels (sampled down while decoding). */
fun decodeScaled(bytes: ByteArray, maxWidth: Int): android.graphics.Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
    if (o.outWidth <= 0) return null
    var sample = 1
    while (o.outWidth / (sample * 2) >= maxWidth) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
