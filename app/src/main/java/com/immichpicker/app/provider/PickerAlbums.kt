package com.immichpicker.app.provider

import com.immichpicker.app.data.model.RemoteAlbum
import kotlinx.serialization.Serializable
import java.util.Locale

/** One phone folder that holds photos or videos, as MediaStore reports it. */
@Serializable
data class DeviceFolder(
    val bucketId: Long,
    val name: String,
    val relativePath: String,
    val itemCount: Int,
    val coverMediaId: String,
    val newestMillis: Long,
)

/** One tile in the photo picker's collections page. */
data class PickerAlbum(
    val id: String,
    val name: String,
    val itemCount: Int,
    val coverMediaId: String,
    val dateMillis: Long,
    val bucketId: Long?,
    val cloudAlbumId: String?,
)

/**
 * Purpose: present phone folders and Immich albums as one album list, the way a gallery app does.
 * Invocation: PickerFolders, for both the album list and the contents of one album.
 * Contract: a phone folder and an Immich album become one album only when exactly one of each has
 * the name; ambiguous names stay separate rather than guessing. Folders Android's picker already
 * pins (Camera, Screenshots, Download) are left out so they do not appear twice.
 * Verification: PickerAlbumsTest.
 */
object PickerAlbums {
    const val FOLDER_PREFIX = "folder-"

    fun merge(cloud: List<RemoteAlbum>, folders: List<DeviceFolder>): List<PickerAlbum> {
        val shown = folders.filterNot { isPinnedByPicker(it.relativePath) }
        val cloudByName = cloud.groupBy { it.name.key() }
        val foldersByName = shown.groupBy { it.name.key() }
        val combinedCloudIds = mutableSetOf<String>()
        val result = mutableListOf<PickerAlbum>()
        shown.forEach { folder ->
            val key = folder.name.key()
            val match = cloudByName[key]?.singleOrNull()?.takeIf { foldersByName.getValue(key).size == 1 }
            if (match != null) combinedCloudIds += match.id
            result += PickerAlbum(
                id = FOLDER_PREFIX + folder.bucketId,
                name = folder.name,
                itemCount = maxOf(folder.itemCount, match?.assetCount ?: 0),
                coverMediaId = folder.coverMediaId,
                dateMillis = maxOf(folder.newestMillis, match?.updatedAtMs ?: 0L),
                bucketId = folder.bucketId,
                cloudAlbumId = match?.id,
            )
        }
        cloud.filterNot { it.id in combinedCloudIds }.forEach { album ->
            val coverId = album.thumbnailAssetId ?: return@forEach
            result += PickerAlbum(
                id = album.id,
                name = if (album.name.key() in PINNED_NAMES) "${album.name} (cloud)" else album.name,
                itemCount = album.assetCount,
                coverMediaId = coverId,
                dateMillis = album.updatedAtMs,
                bucketId = null,
                cloudAlbumId = album.id,
            )
        }
        return result.sortedByDescending { it.dateMillis }
    }

    /** Mirrors the paths MediaProvider's ExternalDbFacade uses for its own fixed albums. */
    internal fun isPinnedByPicker(relativePath: String): Boolean {
        val segments = relativePath.lowercase(Locale.ROOT).split('/').filter(String::isNotEmpty)
        return segments.take(2) == listOf("dcim", "camera") ||
            "screenshots" in segments ||
            segments == listOf("download")
    }

    private fun String.key() = trim().lowercase(Locale.ROOT)

    private val PINNED_NAMES = setOf("camera", "screenshots", "download", "downloads")
}
