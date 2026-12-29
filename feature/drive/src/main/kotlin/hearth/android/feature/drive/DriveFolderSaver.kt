package hearth.android.feature.drive

import hearth.android.core.api.ApiError
import hearth.android.core.api.Progress
import hearth.android.core.api.UploadPart
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Files saved into a folder of the drive by its path (0.9.0, "Save to Drive" from a mail): the folders made where
 * missing (drive-mkdir, one level at a time from the top), a name already there numbered ("menu (2).pdf"), big files in
 * parts (drive-upload-start...). Since 0.12.0 the suite numbers it (`on_conflict=rename`, hearthd 0.124.0); against an
 * older suite, whose upload replaces a file of the same name, the app numbers it before sending.
 */
class DriveFolderSaver(private val repo: DriveRepository) {
    data class Saved(val id: Long?, val name: String, val folderId: Long?, val folder: String)

    /** The folder at [path] ("Email Attachments", "Mail/2026"), made where missing; its id (null: the top). */
    suspend fun ensureFolder(path: String): Long? {
        var parent: Long? = null
        for (seg in path.split('/').map { it.trim() }.filter { it.isNotEmpty() }) {
            val here = repo.list(parent).items
            here.firstOrNull { it.name.equals(seg, ignoreCase = false) && !it.isDir }?.let { throw ApiError(409, "a file called $seg stands where the folder would go") }
            val found = here.firstOrNull { it.isDir && it.name == seg }
            parent = found?.id ?: run {
                val made = repo.mkdir(parent, seg)
                made.id ?: repo.list(parent).items.firstOrNull { it.isDir && it.name == seg }?.id ?: throw ApiError(0, "the folder $seg was made but the drive did not list it")
            }
        }
        return parent
    }

    /** Saves [file] as [name] (numbered when taken) into the folder at [path]. */
    suspend fun save(path: String, name: String, mime: String?, file: File, progress: Progress? = null): Saved {
        val folderId = ensureFolder(path)
        val big = file.length() > hearth.android.core.api.UpcomingAbilities.SINGLE_UPLOAD_LIMIT
        // hearthd 0.124.0: the suite numbers a taken name itself (on_conflict=rename), at the moment it writes -- no
        // race with another upload; an older suite replaces, so the app lists the folder and numbers the name first
        val suiteRenames = if (big) repo.chunkedUploadsRename else repo.uploadsRename
        val unique = if (suiteRenames) safe(name) else {
            val listing = repo.list(folderId)
            if (listing.truncated) stamped(uniqueName(name, listing.items.map { it.name })) else uniqueName(name, listing.items.map { it.name })
        }
        val part = UploadPart(unique, mime, file.length()) { file.inputStream() }
        return if (repo.needsChunks(part)) {
            val item = repo.uploadChunked(folderId, part, progress)
            Saved(item.id, item.name, folderId, path)
        } else {
            val r = repo.upload(folderId, listOf(part), progress)
            if (r.uploaded == 0 && r.items.isEmpty()) throw ApiError(0, r.skipped.firstOrNull()?.toString()?.trim('"') ?: r.notice ?: "the drive took nothing")
            val it = r.items.firstOrNull()
            Saved(it?.id, it?.name ?: unique, folderId, path)
        }
    }

    companion object {
        /** [name], or "name (2).ext", "name (3).ext"... the first not in [taken] (compared without case, as a phone's eye does). */
        fun uniqueName(name: String, taken: Collection<String>): String {
            val clean = safe(name)
            val lower = taken.map { it.lowercase() }.toSet()
            if (clean.lowercase() !in lower) return clean
            val dot = clean.lastIndexOf('.').takeIf { it > 0 && clean.length - it <= 10 } ?: clean.length
            val base = clean.substring(0, dot).replace(Regex(" \\((\\d+)\\)$"), ""); val ext = clean.substring(dot)
            var n = 2
            while ("$base ($n)$ext".lowercase() in lower) n++
            return "$base ($n)$ext"
        }

        /** A name the drive takes: no slashes or control characters, not empty, not "." or "..". */
        fun safe(name: String): String = name.replace(Regex("[/\\\\\\u0000-\\u001f]"), "_").trim().takeIf { it.isNotEmpty() && it != "." && it != ".." } ?: "attachment"

        private fun stamped(name: String): String {
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            return name.substring(0, dot) + " " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + name.substring(dot)
        }
    }
}
