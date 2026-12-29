package hearth.android.core.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.coroutineContext

/** Progress of a transfer: bytes done, the total when known (-1 otherwise). */
typealias Progress = (done: Long, total: Long) -> Unit

/** What a download answered besides its bytes; [sha256] is mail-raw's `X-Hearth-Sha256` (hearthd 0.126.0), lower-case hex. */
data class DownloadInfo(val fileName: String?, val contentType: String?, val length: Long, val sha256: String? = null)

/** One file to upload: its name, type, size when known and a way to open its bytes (again, for a retry). */
data class UploadPart(val fileName: String, val mimeType: String?, val size: Long, val open: () -> InputStream)

/**
 * The abilities that carry bytes: `drive-download` (Range requests work as on the drive), `drive-upload`
 * (multipart/form-data with `id` of the folder and one `file` part per file), `mail-attachment`.
 */
class HearthFiles(private val suite: Suite, private val http: OkHttpClient) {

    /** `GET /api/v1/drive/file?id=`: the file's bytes. */
    suspend fun downloadDriveFile(id: Long, into: OutputStream, progress: Progress? = null): DownloadInfo =
        download(suite.api(Abilities.Paths.DRIVE_DOWNLOAD).newBuilder().addQueryParameter("id", id.toString()).build().toString(), into, progress)

    /** `GET /api/v1/mail/messages/{uid}/attachments/{n}?mailbox=`: the attachment's bytes. */
    suspend fun downloadAttachment(uid: Long, index: Int, mailbox: String, into: OutputStream, progress: Progress? = null): DownloadInfo {
        val path = Abilities.Paths.MAIL_ATTACHMENT.replace("{uid}", uid.toString()).replace("{n}", index.toString())
        return download(suite.api(path).newBuilder().addQueryParameter("mailbox", mailbox).build().toString(), into, progress)
    }

    /**
     * `GET /api/v1/mail/messages/{uid}/raw?mailbox=` (mail-raw, hearthd 0.126.0): the message exactly as stored, byte
     * for byte (an .eml); never marks it read. The answer's [DownloadInfo.sha256] is the server's SHA-256 of the bytes.
     */
    suspend fun downloadRaw(uid: Long, mailbox: String, into: OutputStream, progress: Progress? = null): DownloadInfo {
        val path = Abilities.Paths.MAIL_RAW.replace("{uid}", uid.toString())
        return download(suite.api(path).newBuilder().addQueryParameter("mailbox", mailbox).build().toString(), into, progress)
    }

    /**
     * `GET /api/v1/mail/messages/{uid}/parts/{id}?mailbox=` (mail-part, hearthd 0.126.0): one MIME part's decoded
     * bytes by its section id; [utf8] converts a text part to UTF-8, [download] asks for it as an attachment.
     */
    suspend fun downloadPart(uid: Long, partId: String, mailbox: String, into: OutputStream, utf8: Boolean = false, download: Boolean = false, progress: Progress? = null): DownloadInfo {
        val path = Abilities.Paths.MAIL_PART.replace("{uid}", uid.toString()).replace("{id}", partId)
        val url = suite.api(path).newBuilder().addQueryParameter("mailbox", mailbox).apply {
            if (utf8) addQueryParameter("charset", "utf-8")
            if (download) addQueryParameter("download", "1")
        }.build().toString()
        return download(url, into, progress)
    }

    /**
     * Streams [url] into [into], resuming with a Range request after a dropped connection (up to three tries,
     * from the bytes already written). The output stream is appended to, never rewound.
     */
    suspend fun download(url: String, into: OutputStream, progress: Progress? = null, maxTries: Int = 3): DownloadInfo = withContext(Dispatchers.IO) {
        var written = 0L
        var total = -1L
        var info: DownloadInfo? = null
        var lastFailure: IOException? = null
        for (attempt in 1..maxTries) {
            coroutineContext.ensureActive()
            val b = Request.Builder().url(url).header("Accept", "*/*")
            if (written > 0) b.header("Range", "bytes=$written-")
            try {
                http.newCall(b.build()).execute().use { response ->
                    if (written > 0 && response.code == 200) throw ApiError(0, "the server restarted the download from the start")
                    if (!response.isSuccessful) throw ApiError.from(response)
                    val body = response.body
                    if (info == null) {
                        total = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: body.contentLength().let { if (it >= 0) it + written else -1 }
                        info = DownloadInfo(fileNameOf(response.header("Content-Disposition")), response.header("Content-Type"), total, response.header("X-Hearth-Sha256")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() })
                    }
                    val buffer = ByteArray(64 * 1024)
                    body.byteStream().use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            into.write(buffer, 0, n)
                            written += n
                            progress?.invoke(written, total)
                        }
                    }
                    into.flush()
                    return@withContext info!!
                }
            } catch (e: IOException) {
                lastFailure = e
                if (attempt == maxTries) throw ApiError(0, "the download broke off: ${e.message ?: "connection lost"}")
            }
        }
        throw ApiError(0, "the download broke off: ${lastFailure?.message ?: "connection lost"}")
    }

    /**
     * `POST /api/v1/drive/upload`: the parts into the folder [folderId] (null: the top folder), with progress over
     * all bytes. The API takes 64 MB in one request; the caller splits bigger sets.
     */
    suspend fun uploadToDrive(folderId: Long?, parts: List<UploadPart>, onConflict: String? = null, progress: Progress? = null): DriveUploadResult = withContext(Dispatchers.IO) {
        require(parts.isNotEmpty()) { "nothing to upload" }
        val total = parts.sumOf { if (it.size >= 0) it.size else 0L }
        var done = 0L
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
        if (folderId != null) multipart.addFormDataPart("id", folderId.toString()) else multipart.addFormDataPart("dir", "")
        // hearthd 0.124.0: replace (the default) | rename | fail for a name already in the folder
        onConflict?.let { multipart.addFormDataPart("on_conflict", it) }
        for (part in parts) {
            val body = StreamRequestBody(part) { n -> done += n; progress?.invoke(done, total) }
            multipart.addFormDataPart("file", part.fileName, body)
        }
        val request = Request.Builder().url(suite.api(Abilities.Paths.DRIVE_UPLOAD)).post(multipart.build()).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ApiError.from(response)
            HearthJson.decodeFromString(DriveUploadResult.serializer(), response.body.string())
        }
    }

    /**
     * `POST /api/v1/mail/send` as `multipart/form-data` (the suite's record lists `file`): the fields of
     * [SendMailRequest] as form fields (the lists one field per address), one `file` part per attachment picked on the
     * phone and one `drive_id` field per file attached from the drive, with progress over the attachments' bytes.
     */
    suspend fun sendMailMultipart(request: SendMailRequest, files: List<UploadPart>, driveIds: List<Long> = emptyList(), progress: Progress? = null): SendMailResult = withContext(Dispatchers.IO) {
        val total = files.sumOf { if (it.size >= 0) it.size else 0L }
        var done = 0L
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
        request.to.forEach { multipart.addFormDataPart("to", it) }
        request.cc.forEach { multipart.addFormDataPart("cc", it) }
        request.bcc.forEach { multipart.addFormDataPart("bcc", it) }
        multipart.addFormDataPart("subject", request.subject)
        multipart.addFormDataPart("text", request.text)
        request.from?.let { multipart.addFormDataPart("from", it) }
        request.inReplyTo?.let { multipart.addFormDataPart("in_reply_to", it) }
        request.fromChosen?.let { multipart.addFormDataPart("from_chosen", if (it) "true" else "false") }
        driveIds.forEach { multipart.addFormDataPart("drive_id", it.toString()) }
        for (part in files) multipart.addFormDataPart("file", part.fileName, StreamRequestBody(part) { n -> done += n; progress?.invoke(done, total) })
        val req = Request.Builder().url(suite.api(Abilities.Paths.MAIL_SEND)).post(multipart.build()).build()
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw ApiError.from(response)
            HearthJson.decodeFromString(SendMailResult.serializer(), response.body.string())
        }
    }

    /** `PUT /api/v1/drive/uploads/<id>/<n>`: one part's bytes of a chunked upload (UpcomingAbilities). */
    suspend fun uploadPart(uploadId: String, n: Int, bytes: ByteArray, length: Int = bytes.size): UploadPartResult = withContext(Dispatchers.IO) {
        val path = UpcomingAbilities.Paths.DRIVE_UPLOAD_PART.replace("{id}", uploadId).replace("{n}", n.toString())
        val body = bytes.toRequestBody("application/octet-stream".toMediaTypeOrNull(), 0, length)
        val req = Request.Builder().url(suite.api(path)).put(body).build()
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw ApiError.from(response)
            val text = response.body.string()
            if (text.isBlank()) UploadPartResult(part = n, received = length.toLong()) else runCatching { HearthJson.decodeFromString(UploadPartResult.serializer(), text) }.getOrDefault(UploadPartResult(part = n))
        }
    }

    /** SHA-256 of a part's bytes as lower-case hex, streaming (the file is read once for it). */
    suspend fun sha256Of(part: UploadPart): String = withContext(Dispatchers.IO) {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        part.open().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) { coroutineContext.ensureActive(); val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** The filename of a Content-Disposition header: `filename*=UTF-8''...` first, then `filename=` (quoted or not). */
        fun fileNameOf(disposition: String?): String? {
            if (disposition == null) return null
            Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""").find(disposition)?.let {
                return runCatching { java.net.URLDecoder.decode(it.groupValues[1].trim(), "UTF-8") }.getOrNull()?.takeIf { s -> s.isNotBlank() }
            }
            Regex("""filename\s*=\s*"((?:[^"\\]|\\.)*)"""").find(disposition)?.let { return it.groupValues[1].replace("\\\"", "\"").takeIf { s -> s.isNotBlank() } }
            Regex("""filename\s*=\s*([^;]+)""").find(disposition)?.let { return it.groupValues[1].trim().takeIf { s -> s.isNotBlank() } }
            return null
        }
    }
}

/** A request body read from a stream the part opens, counting the bytes as they go out. */
private class StreamRequestBody(private val part: UploadPart, private val onBytes: (Long) -> Unit) : RequestBody() {
    override fun contentType(): MediaType? = (part.mimeType ?: "application/octet-stream").toMediaTypeOrNull()
    override fun contentLength(): Long = part.size
    override fun writeTo(sink: BufferedSink) {
        part.open().use { input ->
            val source = input.source()
            val buffer = okio.Buffer()
            while (true) {
                val n = source.read(buffer, 64 * 1024)
                if (n < 0) break
                sink.write(buffer, n)
                onBytes(n)
            }
        }
    }
}
