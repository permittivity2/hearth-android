package hearth.android.feature.drive

import hearth.android.core.api.DriveItem
import hearth.android.core.api.DriveListing
import hearth.android.core.api.DriveMkdirRequest
import hearth.android.core.api.DriveRenameRequest
import hearth.android.core.api.DriveShareRequest
import hearth.android.core.api.DriveUploadResult
import hearth.android.core.api.Downloader
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Progress
import hearth.android.core.api.SavedFile
import hearth.android.core.api.UploadPart
import hearth.android.core.api.apiCall

/**
 * The drive through the API's `drive-*` family, every item by its id (`docs/api.md`, "Ids": a rename or a move
 * never changes it). The top folder has no id: it is listed with none.
 */
class DriveRepository(private val client: HearthClient) {

    suspend fun list(folderId: Long?): DriveListing = apiCall { client.api.driveList(folderId) }

    suspend fun mkdir(parentId: Long?, name: String) = apiCall { client.api.driveMkdir(DriveMkdirRequest(id = parentId, dir = if (parentId == null) "" else null, name = name)) }
    suspend fun rename(id: Long, name: String) = apiCall { client.api.driveRename(DriveRenameRequest(id, name)) }
    suspend fun trash(id: Long) = apiCall { client.api.driveDelete(id) }
    suspend fun shareLink(id: Long, expiresDays: Int = 7): String = apiCall { client.api.driveShare(DriveShareRequest(id, expiresDays)).url ?: throw IllegalStateException("the share answered no link") }

    suspend fun download(item: DriveItem, downloader: Downloader): SavedFile =
        downloader.save(item.name, mimeOf(item), item.size) { into, progress -> client.files.downloadDriveFile(item.id, into, progress) }

    suspend fun upload(folderId: Long?, parts: List<UploadPart>, progress: Progress? = null): DriveUploadResult = apiCall { client.files.uploadToDrive(folderId, parts, progress) }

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
    }
}
