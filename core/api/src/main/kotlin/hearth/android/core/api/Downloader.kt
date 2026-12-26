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
