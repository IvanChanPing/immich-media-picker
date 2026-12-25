package com.immichpicker.app.provider

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Point
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.immichpicker.app.data.model.MediaItem
import com.immichpicker.app.data.model.MediaSource
import com.immichpicker.app.data.model.MediaType
import java.io.File
import java.io.FileNotFoundException

/**
 * Purpose: list phone folders and their contents for the picker's collections page.
 * Invocation: PickerFolders on provider binder threads.
 * Contract: reads MediaStore directly, so folders are complete straight after a cold start.
 * Verification: open Collections straight after a cold start; phone folders must be listed.
 */
class DeviceFolders(context: Context) {
    private val appContext = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver
    private val servedFile = File(appContext.filesDir, "served_local_media.txt")

    @Volatile
    private var lastFolder: CachedFolder? = null

    /** Folders holding at least one item of [mimeTypes]; null or empty means any photo or video. */
    fun folders(mimeTypes: List<String>?): List<DeviceFolder> {
        val byBucket = linkedMapOf<Long, FolderBuilder>()
        readableCollections().forEach { (collection, isVideo) ->
            query(collection, FOLDER_PROJECTION, VISIBLE, null) { cursor ->
                val id = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val bucket = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_ID)
                val name = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val path = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val mime = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                while (cursor.moveToNext()) {
                    if (cursor.isNull(bucket) || !accepts(mimeTypes, cursor.getString(mime))) continue
                    val folderName = cursor.getString(name)?.takeIf(String::isNotBlank) ?: continue
                    val date = cursor.dateMillis()
                    val folder = byBucket.getOrPut(cursor.getLong(bucket)) {
                        FolderBuilder(folderName, cursor.getString(path).orEmpty())
                    }
                    folder.count++
                    if (folder.coverId == null || date > folder.newestMillis) {
                        folder.newestMillis = date
                        folder.coverId = mediaId(cursor.getLong(id), isVideo)
                    }
                }
            }
        }
        return byBucket.mapNotNull { (bucketId, folder) ->
            val cover = folder.coverId ?: return@mapNotNull null
            DeviceFolder(bucketId, folder.name, folder.relativePath, folder.count, cover, folder.newestMillis)
        }
    }

    /**
     * Newest first. The picker reads a folder page by page, so the listing is held briefly: it
     * avoids re-reading a large folder per page and keeps page offsets stable during one read.
     */
    fun items(bucketId: Long, firstPage: Boolean): List<MediaItem> {
        lastFolder?.takeIf {
            !firstPage && it.bucketId == bucketId && System.currentTimeMillis() - it.readAtMillis < FOLDER_TTL_MS
        }?.let { return it.items }
        val items = mutableListOf<MediaItem>()
        readableCollections().forEach { (collection, isVideo) ->
            val selection = "$VISIBLE AND ${MediaStore.MediaColumns.BUCKET_ID}=?"
            query(collection, ITEM_PROJECTION, selection, arrayOf(bucketId.toString())) { cursor ->
                while (cursor.moveToNext()) items += cursor.toAsset(isVideo)
            }
        }
        items.sortByDescending { it.timestampMs }
        lastFolder = CachedFolder(bucketId, System.currentTimeMillis(), items)
        return items
    }

    fun openOriginal(mediaId: String, signal: CancellationSignal?): ParcelFileDescriptor =
        resolver.openFileDescriptor(requireUri(mediaId), "r", signal)
            ?: throw FileNotFoundException("Phone photo is no longer available")

    fun openPreview(
        mediaId: String,
        size: Point,
        thumbnailOnly: Boolean,
        signal: CancellationSignal?,
    ): AssetFileDescriptor {
        // Full-screen previews use the file itself; MediaStore thumbnails are too small for that.
        if (!thumbnailOnly && (mediaId.startsWith(VIDEO_PREFIX) || size.x > THUMBNAIL_PX || size.y > THUMBNAIL_PX)) {
            return AssetFileDescriptor(openOriginal(mediaId, signal), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
        }
        val options = Bundle().apply { putParcelable(ContentResolver.EXTRA_SIZE, size) }
        return resolver.openTypedAssetFileDescriptor(requireUri(mediaId), "image/*", options, signal)
            ?: throw FileNotFoundException("Phone thumbnail is not available")
    }

    /**
     * The picker may copy album rows into its main library while a sync is running. Remembering
     * which phone items were handed out lets [vanished] retract the ones deleted since, which
     * would otherwise stay behind as blank tiles.
     */
    fun rememberServed(items: List<MediaItem>) = synchronized(servedFile) {
        val known = readServed()
        val added = items.map { it.id }.filterNot(known::contains)
        if (added.isNotEmpty()) servedFile.appendText(added.joinToString("\n", postfix = "\n"))
    }

    /** Handed-out phone items that no longer exist. Empty unless the whole library is readable. */
    fun vanished(): List<String> = synchronized(servedFile) {
        val served = readServed()
        val collections = readableCollections()
        if (served.isEmpty() || collections.size < 2) return emptyList()
        val present = HashSet<String>()
        collections.forEach { (collection, isVideo) ->
            query(collection, arrayOf(MediaStore.MediaColumns._ID), VISIBLE, null) { cursor ->
                while (cursor.moveToNext()) present += mediaId(cursor.getLong(0), isVideo)
            }
        }
        // A detached volume reads as an empty library; never mistake that for mass deletion.
        if (present.isEmpty()) emptyList() else served.filterNot(present::contains)
    }

    private fun readServed(): Set<String> =
        if (servedFile.exists()) servedFile.readLines().filterTo(HashSet(), ::isDeviceMedia) else emptySet()

    private fun requireUri(mediaId: String): Uri =
        uriOf(mediaId) ?: throw FileNotFoundException("Not a phone media id")

    private fun readableCollections(): List<Pair<Uri, Boolean>> = buildList {
        if (isGranted(Manifest.permission.READ_MEDIA_IMAGES)) {
            add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false)
        }
        if (isGranted(Manifest.permission.READ_MEDIA_VIDEO)) {
            add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI to true)
        }
    }

    /** Which photo permissions are held; part of the saved list's key, so granting one shows new folders at once. */
    fun access(): String = readableCollections().joinToString { if (it.second) "video" else "image" }

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    private fun query(
        collection: Uri,
        projection: Array<String>,
        selection: String,
        arguments: Array<String>?,
        read: (Cursor) -> Unit,
    ) {
        val cursor = resolver.query(collection, projection, selection, arguments, null)
            ?: throw IllegalStateException("MediaStore returned no cursor")
        cursor.use(read)
    }

    /** The phone id doubles as the picker id; its MediaStore address makes the picker use the phone copy. */
    private fun Cursor.toAsset(isVideo: Boolean): MediaItem {
        val rowId = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
        val mediaId = mediaId(rowId, isVideo)
        return MediaItem(
            id = mediaId,
            remoteId = mediaId,
            localId = rowId,
            localUri = uriOf(mediaId),
            displayName = getString(getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)).orEmpty(),
            mimeType = getString(getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE))
                ?: if (isVideo) "video/mp4" else "image/jpeg",
            type = if (isVideo) MediaType.VIDEO else MediaType.IMAGE,
            source = MediaSource.LOCAL,
            timestampMs = dateMillis(),
            sizeBytes = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)),
            durationMs = if (isVideo) getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)) else 0L,
            width = getInt(getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)),
            height = getInt(getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)),
        )
    }

    private fun Cursor.dateMillis(): Long =
        getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)).takeIf { it > 0L }
            ?: (getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)) * 1_000L)

    private class FolderBuilder(val name: String, val relativePath: String) {
        var count = 0
        var newestMillis = 0L
        var coverId: String? = null
    }

    private class CachedFolder(val bucketId: Long, val readAtMillis: Long, val items: List<MediaItem>)

    companion object {
        private const val IMAGE_PREFIX = "local-image-"
        private const val VIDEO_PREFIX = "local-video-"
        private const val FOLDER_TTL_MS = 60_000L
        private const val THUMBNAIL_PX = 512
        private const val VISIBLE = "${MediaStore.MediaColumns.IS_PENDING}=0 AND ${MediaStore.MediaColumns.SIZE}>0"

        private val FOLDER_PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )

        private val ITEM_PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
        )

        fun isDeviceMedia(mediaId: String): Boolean =
            mediaId.startsWith(IMAGE_PREFIX) || mediaId.startsWith(VIDEO_PREFIX)

        fun uriOf(mediaId: String): Uri? = when {
            mediaId.startsWith(IMAGE_PREFIX) -> mediaId.removePrefix(IMAGE_PREFIX).toLongOrNull()
                ?.let { ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it) }
            mediaId.startsWith(VIDEO_PREFIX) -> mediaId.removePrefix(VIDEO_PREFIX).toLongOrNull()
                ?.let { ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, it) }
            else -> null
        }

        private fun mediaId(id: Long, isVideo: Boolean) = (if (isVideo) VIDEO_PREFIX else IMAGE_PREFIX) + id

        internal fun accepts(filters: List<String>?, mimeType: String?): Boolean {
            if (filters.isNullOrEmpty()) return true
            val type = mimeType ?: return false
            return filters.any { filter ->
                filter == "*/*" || filter.equals(type, ignoreCase = true) ||
                    (filter.endsWith("/*") && type.startsWith(filter.dropLast(1), ignoreCase = true))
            }
        }
    }
}
