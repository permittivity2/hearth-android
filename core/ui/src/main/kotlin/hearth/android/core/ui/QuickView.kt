package hearth.android.core.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import hearth.android.core.api.DownloadInfo
import hearth.android.core.api.Progress
import hearth.android.core.api.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/** What the in-app viewer shows itself: images and PDFs; everything else goes to the system. */
fun quickViewKind(name: String, kind: String?, mime: String?): String? {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        kind == "pdf" || mime == "application/pdf" || ext == "pdf" -> "pdf"
        kind == "image" || mime?.startsWith("image/") == true || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif") -> "image"
        else -> null
    }
}

/**
 * The quick view: the bytes are streamed once into [cacheDir] (the app's cache; the system may clear it), then an
 * image is shown with pinch-to-zoom, a PDF page by page. The bar keeps Save (to Downloads) and Open with (the
 * system) for the rest.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickViewScreen(
    title: String,
    kind: String,
    cacheDir: File,
    cacheName: String,
    fetch: suspend (into: OutputStream, progress: Progress) -> DownloadInfo,
    onBack: () -> Unit,
    onSave: (() -> Unit)? = null,
    onOpenWith: ((File) -> Unit)? = null,
) {
    var progress by remember { mutableStateOf(0L to -1L) }
    var error by remember { mutableStateOf<String?>(null) }
    val file by produceState<File?>(initialValue = null, cacheName) {
        value = withContext(Dispatchers.IO) {
            val dir = File(cacheDir, "quickview").apply { mkdirs() }
            val f = File(dir, cacheName)
            if (f.exists() && f.length() > 0) return@withContext f
            val tmp = File(dir, "$cacheName.part")
            try {
                tmp.outputStream().use { out -> fetch(out) { done, total -> progress = done to total } }
                tmp.renameTo(f); f
            } catch (e: Throwable) {
                tmp.delete(); error = e.userMessage(); null
            }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (onSave != null) IconButton(onClick = onSave) { Icon(Icons.Default.Download, "Save to Downloads") }
                    val f = file
                    if (onOpenWith != null && f != null) IconButton(onClick = { onOpenWith(f) }) { Icon(Icons.Default.OpenInNew, "Open with") }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(Color.Black)) {
            val f = file
            when {
                error != null -> Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error ?: "", color = MaterialTheme.colorScheme.error)
                }
                f == null -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val (done, total) = progress
                    if (total > 0) LinearProgressIndicator(progress = { (done.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) else CircularProgressIndicator()
                    Text(if (total > 0) "${formatBytes(done)} of ${formatBytes(total)}" else "Fetching", color = Color.White, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 12.dp))
                }
                kind == "pdf" -> PdfPages(f)
                else -> ZoomableImage(f, title)
            }
        }
    }
}

@Composable
private fun ZoomableImage(file: File, title: String) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        offset = if (scale > 1f) offset + pan else Offset.Zero
    }
    val bitmap by produceState<Bitmap?>(initialValue = null, file) { value = withContext(Dispatchers.IO) { decodeSampled(file, 2048) } }
    val b = bitmap
    if (b == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Could not decode this image", color = Color.White) }; return }
    Image(
        bitmap = b.asImageBitmap(),
        contentDescription = title,
        contentScale = ContentScale.Fit,
        modifier = Modifier.fillMaxSize().testTag("quick-image")
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; offset = Offset.Zero }) }
            .transformable(state)
            .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
    )
}

/** The image decoded to at most [maxDim] px a side (ImageDecoder on API 28+: EXIF rotation and HEIC; BitmapFactory before). */
fun decodeSampled(file: File, maxDim: Int): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            var sample = 1
            while (longest / sample > maxDim) sample *= 2
            decoder.setTargetSampleSize(sample)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDim) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}.getOrNull()

private val pdfLock = Mutex()

@Composable
private fun PdfPages(file: File) {
    val density = LocalDensity.current
    val renderer by produceState<PdfRenderer?>(initialValue = null, file) {
        value = withContext(Dispatchers.IO) { runCatching { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) }.getOrNull() }
    }
    val r = renderer
    if (r == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    val widthPx = with(density) { 1080.dp.roundToPx() }.coerceAtMost(2000)
    LazyColumn(Modifier.fillMaxSize().testTag("quick-pdf")) {
        items((0 until r.pageCount).toList()) { index ->
            val page by produceState<Pair<Bitmap, Float>?>(initialValue = null, index) {
                value = withContext(Dispatchers.IO) {
                    pdfLock.withLock {
                        runCatching {
                            r.openPage(index).use { p ->
                                val w = widthPx.coerceAtMost(p.width * 3)
                                val h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(android.graphics.Color.WHITE)
                                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bmp to (p.width.toFloat() / p.height)
                            }
                        }.getOrNull()
                    }
                }
            }
            val pg = page
            if (pg == null) Box(Modifier.fillMaxWidth().height(400.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            else Image(pg.first.asImageBitmap(), contentDescription = "Page ${index + 1}", modifier = Modifier.fillMaxWidth().aspectRatio(pg.second).padding(bottom = 4.dp), contentScale = ContentScale.FillWidth)
        }
    }
}
