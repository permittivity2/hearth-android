package hearth.android.feature.drive

import hearth.android.core.api.DriveItem
import hearth.android.core.cache.HearthCache
import hearth.android.core.cache.toEntity
import hearth.android.core.cache.toModel

/** A cached listing and when it was fetched (epoch millis). */
data class CachedListing(val items: List<DriveItem>, val fetchedAt: Long)

/** One listing per folder, replaced whenever the suite answers; [RoomDriveCache] over core/cache, [InMemoryDriveCache] for tests. */
interface DriveCache {
    suspend fun listing(folderId: Long?): CachedListing?
    suspend fun putListing(folderId: Long?, items: List<DriveItem>, at: Long = System.currentTimeMillis())
    suspend fun remove(folderId: Long?, id: Long)
}

class RoomDriveCache(private val cache: HearthCache) : DriveCache {
    override suspend fun listing(folderId: Long?): CachedListing? {
        val at = cache.fetchedAt(HearthCache.driveKey(folderId)) ?: return null
        return CachedListing(cache.drive.listing(HearthCache.driveFolderKey(folderId)).map { it.toModel() }, at)
    }
    override suspend fun putListing(folderId: Long?, items: List<DriveItem>, at: Long) {
        val key = HearthCache.driveFolderKey(folderId)
        cache.drive.replaceFolder(key, items.mapIndexed { i, it -> it.toEntity(key, i) })
        cache.stamp(HearthCache.driveKey(folderId), at)
    }
    override suspend fun remove(folderId: Long?, id: Long) {
        val l = listing(folderId) ?: return
        putListing(folderId, l.items.filterNot { it.id == id }, l.fetchedAt)
    }
}

class InMemoryDriveCache : DriveCache {
    private val folders = mutableMapOf<Long?, CachedListing>()
    override suspend fun listing(folderId: Long?) = folders[folderId]
    override suspend fun putListing(folderId: Long?, items: List<DriveItem>, at: Long) { folders[folderId] = CachedListing(items, at) }
    override suspend fun remove(folderId: Long?, id: Long) { folders[folderId]?.let { l -> folders[folderId] = l.copy(items = l.items.filterNot { it.id == id }) } }
}
