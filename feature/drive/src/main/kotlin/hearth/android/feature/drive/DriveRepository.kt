package hearth.android.feature.drive

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.ApiError
import hearth.android.core.api.DownloadInfo
import hearth.android.core.api.DriveItem
import hearth.android.core.api.DriveListing
import hearth.android.core.api.DriveMkdirRequest
import hearth.android.core.api.DriveRenameRequest
import hearth.android.core.api.DriveShareRequest
import hearth.android.core.api.DriveUploadResult
import hearth.android.core.api.DriveUploadedItem
import hearth.android.core.api.Downloader
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Progress
import hearth.android.core.api.SavedFile
import hearth.android.core.api.UpcomingAbilities
import hearth.android.core.api.UploadPart
import hearth.android.core.api.UploadStartRequest
import hearth.android.core.api.apiCall
import hearth.android.core.api.hasChunkedUploads
import java.io.OutputStream

/**
 * The drive through the API's `drive-*` family, every item by its id (`docs/api.md`, "Ids": a rename or a move
 * never changes it). The top folder has no id: it is listed with none. Each listing the suite answers replaces the
 * folder's copy on the phone, which the screen shows first.
 */
class DriveRepository(private val client: HearthClient, private val index: () -> AbilityIndex = { AbilityIndex.EMPTY }, val cache: DriveCache = InMemoryDriveCache()) {

    suspend fun list(folderId: Long?): DriveListing = apiCall { client.api.driveList(folderId) }.also { l -> runCatching { cache.putListing(folderId, l.items) } }

    suspend fun cachedListing(folderId: Long?): CachedListing? = runCatching { cache.listing(folderId) }.getOrNull()

    suspend fun mkdir(parentId: Long?, name: String) = apiCall { client.api.driveMkdir(DriveMkdirRequest(id = parentId, dir = if (parentId == null) "" else null, name = name)) }
    suspend fun rename(id: Long, name: String) = apiCall { client.api.driveRename(DriveRenameRequest(id, name)) }
    suspend fun trash(folderId: Long?, id: Long) = apiCall { client.api.driveDelete(id) }.also { runCatching { cache.remove(folderId, id) } }
    /** Whether the suite moves and copies over the API (drive-move; drive-copy since hearthd 0.123.0). */
    val canMove: Boolean get() = index().has(hearth.android.core.api.Abilities.Ids.DRIVE_MOVE)
    val canCopy: Boolean get() = index().has(hearth.android.core.api.Abilities.Ids.DRIVE_COPY)

    /** The items into [toId] (null: the top). [rename]: a name already there takes "name (2)" instead of failing. */
    suspend fun move(ids: List<Long>, toId: Long?, rename: Boolean = false): hearth.android.core.api.DriveMoveResult =
        apiCall { client.api.driveMove(hearth.android.core.api.DriveMoveRequest(ids = ids, toId = toId, to = if (toId == null) "/" else null, onConflict = if (rename) "rename" else null)) }

    /** Copies of the items in [toId] (null: the top); the server numbers a name already there. 507/413 refuse it whole. */
    suspend fun copy(ids: List<Long>, toId: Long?): hearth.android.core.api.DriveMoveResult =
        apiCall { client.api.driveCopy(hearth.android.core.api.DriveCopyRequest(ids = ids, toId = toId, to = if (toId == null) "/" else null)) }

    suspend fun shareLink(id: Long, expiresDays: Int = 7): String = apiCall { client.api.driveShare(DriveShareRequest(id, expiresDays)).url ?: throw IllegalStateException("the share answered no link") }

    suspend fun download(item: DriveItem, downloader: Downloader): SavedFile =
        downloader.save(item.name, mimeOf(item), item.size) { into, progress -> client.files.downloadDriveFile(item.id, into, progress) }

    /** The file's bytes into a stream (the quick view). */
    suspend fun stream(id: Long, into: OutputStream, progress: Progress? = null): DownloadInfo = apiCall { client.files.downloadDriveFile(id, into, progress) }

    /** One multipart request (`drive-upload`), parts up to 64 MB together; the caller splits bigger sets. */
    suspend fun upload(folderId: Long?, parts: List<UploadPart>, progress: Progress? = null): DriveUploadResult =
        apiCall { client.files.uploadToDrive(folderId, parts, onConflict = if (uploadsRename) "rename" else null, progress = progress) }

    /**
     * hearthd 0.124.0: the uploads take `on_conflict`, and the app always asks `rename` -- a name already in the folder
     * becomes "name (2).ext" on the suite, so two phones (or a phone and the page) never overwrite each other. An older
     * suite replaces a same-named file: Save to Drive then numbers the name itself ([DriveFolderSaver]).
     */
    val uploadsRename: Boolean get() = index()[hearth.android.core.api.Abilities.Ids.DRIVE_UPLOAD]?.takes("on_conflict") == true
    /** The same for an upload in parts (start and finish take it). */
    val chunkedUploadsRename: Boolean get() = index()[hearth.android.core.api.Abilities.Ids.DRIVE_UPLOAD_FINISH]?.takes("on_conflict") == true

    /** Whether the suite has the chunked upload (`drive-upload-start` and friends). */
    val hasChunkedUploads: Boolean get() = index().hasChunkedUploads

    /** Parts the single request cannot take: over 64 MB each. */
    fun needsChunks(part: UploadPart): Boolean = part.size > UpcomingAbilities.SINGLE_UPLOAD_LIMIT

    /**
     * A big file in parts: start with its size and sha256, PUT each part, finish for the row; the upload is cancelled
     * on a failure so the suite keeps no half file. Refused with a sentence when the suite has no chunked door.
     */
    suspend fun uploadChunked(folderId: Long?, part: UploadPart, progress: Progress? = null): DriveItem {
        if (!hasChunkedUploads) throw ApiError(0, tooBig(part))
        val sha = client.files.sha256Of(part)
        val rename = chunkedUploadsRename
        val start = apiCall { client.api.driveUploadStart(UploadStartRequest(parentId = folderId, name = part.fileName, size = part.size, sha256 = sha, onConflict = if (rename) "rename" else null)) }
        val partSize = start.partSize.coerceIn(256 * 1024, 64L * 1024 * 1024).toInt()
        try {
            var sent = 0L
            var n = 1
            part.open().use { input ->
                val buffer = ByteArray(partSize)
                while (sent < part.size) {
                    var filled = 0
                    while (filled < partSize) { val r = input.read(buffer, filled, partSize - filled); if (r < 0) break; filled += r }
                    if (filled == 0) break
                    apiCall { client.files.uploadPart(start.uploadId, n, buffer, filled) }
                    sent += filled; n++
                    progress?.invoke(sent, part.size)
                }
            }
            return apiCall { client.api.driveUploadFinish(start.uploadId, hearth.android.core.api.UploadFinishRequest(onConflict = if (rename) "rename" else null)) }
        } catch (e: Throwable) {
            runCatching { client.api.driveUploadCancel(start.uploadId) }
            throw e
        }
    }

    /** The sentence for a file the suite cannot take whole. */
    fun tooBig(part: UploadPart): String = "${part.fileName} is ${part.size / (1024 * 1024)} MB; this suite's API takes 64 MB in one upload, and bigger files once its hearthd has drive-upload-start."

    companion object {
        /** A guess at the type from the name, for the system viewer; the download's own Content-Type wins when present. */
        fun mimeOf(item: DriveItem): String? {
            val ext = item.name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "gif" -> "image/gif"; "webp" -> "image/webp"; "heic" -> "image/heic"
                "mp4" -> "video/mp4"; "mov" -> "video/quicktime"; "mkv" -> "video/x-matroska"
                "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "flac" -> "audio/flac"
                "pdf" -> "application/pdf"; "txt", "md" -> "text/plain"; "csv" -> "text/csv"; "json" -> "application/json"
                "zip" -> "application/zip"; "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                else -> null
            }
        }

        /** Splits parts into requests of at most [limitBytes] each (the API takes 64 MB in one); a part bigger than the limit goes alone. */
        fun batches(parts: List<UploadPart>, limitBytes: Long = 60L * 1024 * 1024): List<List<UploadPart>> {
            val out = mutableListOf<MutableList<UploadPart>>()
            var current = mutableListOf<UploadPart>()
            var size = 0L
            for (p in parts) {
                val s = if (p.size >= 0) p.size else limitBytes
                if (current.isNotEmpty() && size + s > limitBytes) { out += current; current = mutableListOf(); size = 0 }
                current += p; size += s
            }
            if (current.isNotEmpty()) out += current
            return out
        }

        /** The row a chunked upload answered, in the shape of the plain upload's answer. */
        fun asUploadResult(item: DriveItem) = DriveUploadResult(uploaded = 1, items = listOf(DriveUploadedItem(id = item.id, name = item.name, size = item.size)))
    }
}
