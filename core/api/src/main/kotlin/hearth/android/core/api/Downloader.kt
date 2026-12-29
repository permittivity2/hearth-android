package hearth.android.core.api

import java.io.OutputStream

/** Where a downloaded file ends up (the phone's Downloads/Hearth/ in the app; a temp file in tests). */
data class SavedFile(val displayName: String, val uri: String, val mimeType: String?, val size: Long)

/**
 * Saves bytes the API streams: the app's implementation writes into MediaStore `Downloads/Hearth/` and shows a
 * notification with the progress; [fetch] is handed the stream to write into and reports progress.
 */
interface Downloader {
    suspend fun save(
        suggestedName: String,
        mimeType: String?,
        expectedSize: Long?,
        fetch: suspend (into: OutputStream, progress: Progress) -> DownloadInfo,
    ): SavedFile
}

/**
 * A free name beside the [taken] ones (0.10.0, Downloads): the name itself, else "name (2).ext", "(3)" ... -- the
 * suite's own numbering; case does not count (Downloads' file systems ignore it).
 */
object NumberedName {
    fun free(name: String, taken: Collection<String>): String {
        val lower = taken.map { it.lowercase() }.toSet()
        if (name.lowercase() !in lower) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 }
        val base = if (dot != null) name.substring(0, dot) else name
        val ext = if (dot != null) name.substring(dot) else ""
        var n = 2
        while ("$base ($n)$ext".lowercase() in lower) n++
        return "$base ($n)$ext"
    }
}
