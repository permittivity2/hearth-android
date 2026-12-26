package hearth.android.app.io

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import hearth.android.core.api.DownloadInfo
import hearth.android.core.api.Downloader
import hearth.android.core.api.Progress
import hearth.android.core.api.SavedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * Saves a download into the phone's `Downloads/Hearth/` through MediaStore (Android 10 and up; the app-private
 * Downloads folder before that, where MediaStore needs a permission), with a notification that shows the progress
 * and opens the file when done.
 */
class MediaStoreDownloader(private val context: Context) : Downloader {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val ids = AtomicInteger(1000)

    init {
        notifications?.createNotificationChannel(NotificationChannel(CHANNEL, "Transfers", NotificationManager.IMPORTANCE_LOW).apply { description = "Downloads and uploads" })
    }

    override suspend fun save(suggestedName: String, mimeType: String?, expectedSize: Long?, fetch: suspend (OutputStream, Progress) -> DownloadInfo): SavedFile = withContext(Dispatchers.IO) {
        val id = ids.incrementAndGet()
        val name = safeName(suggestedName)
        var lastShown = 0L
        fun show(done: Long, total: Long) {
            val now = System.currentTimeMillis()
            if (now - lastShown < 400 && done != total) return
            lastShown = now
            val b = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(name).setOnlyAlertOnce(true).setOngoing(true)
            if (total > 0) b.setProgress(100, ((done * 100) / total).toInt().coerceIn(0, 100), false).setContentText("${done * 100 / total} %") else b.setProgress(0, 0, true)
            runCatching { notifications?.notify(id, b.build()) }
        }
        show(0, expectedSize ?: -1)
        try {
            val saved = if (Build.VERSION.SDK_INT >= 29) saveToMediaStore(name, mimeType, fetch, ::show) else saveToFile(name, mimeType, fetch, ::show)
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(saved.uri), saved.mimeType ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            val pending = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            runCatching {
                notifications?.notify(id, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(saved.displayName)
                    .setContentText("Saved to Downloads/Hearth").setContentIntent(pending).setAutoCancel(true).build())
            }
            saved
        } catch (e: Throwable) {
            runCatching { notifications?.notify(id, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle(name).setContentText(e.message ?: "the download failed").setAutoCancel(true).build()) }
            throw e
        }
    }

    private suspend fun saveToMediaStore(name: String, mimeType: String?, fetch: suspend (OutputStream, Progress) -> DownloadInfo, progress: Progress): SavedFile {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Hearth")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("Downloads refused the file")
        var written = 0L
        try {
            val info = resolver.openOutputStream(uri)!!.use { out -> fetch(out) { done, total -> written = done; progress(done, total) } }
            val finalType = info.contentType?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: mimeType
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0); finalType?.let { put(MediaStore.Downloads.MIME_TYPE, it) } }, null, null)
            return SavedFile(name, uri.toString(), finalType, written)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private suspend fun saveToFile(name: String, mimeType: String?, fetch: suspend (OutputStream, Progress) -> DownloadInfo, progress: Progress): SavedFile {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "Hearth").apply { mkdirs() }
        var file = File(dir, name)
        var n = 1
        while (file.exists()) { file = File(dir, name.substringBeforeLast('.') + " ($n)" + name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }); n++ }
        var written = 0L
        val info = file.outputStream().use { out -> fetch(out) { done, total -> written = done; progress(done, total) } }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        return SavedFile(file.name, uri.toString(), info.contentType?.substringBefore(';')?.trim() ?: mimeType, written)
    }

    companion object {
        const val CHANNEL = "transfers"
        fun safeName(s: String): String = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "download" }.take(200)
    }
}
