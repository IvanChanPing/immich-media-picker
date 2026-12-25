package com.immichpicker.app.provider

import android.content.Context
import com.immichpicker.app.data.model.MediaItem
import com.immichpicker.app.data.model.MediaType
import com.immichpicker.app.data.repository.MediaRepository

/** One page of a phone folder, with the token for the next one. */
data class FolderPage(val items: List<MediaItem>, val nextToken: String?)

/**
 * Purpose: serve phone folders and Immich albums to Android's picker as one album list.
 * Invocation: ImmichCloudMediaProvider's album list and album contents.
 * Contract: either side may fail without hiding the other. Page tokens are "device:<offset>" and
 * "cloud:<album id>:<page>"; carrying the album id avoids matching albums again for every page.
 * Verification: PickerAlbumsTest, and tools/picker_test.py in the real picker.
 */
class PickerFolders(context: Context, private val repository: MediaRepository) {
    val device = DeviceFolders(context)

    suspend fun albums(mimeTypes: List<String>?, onFailure: (Throwable) -> Unit): List<PickerAlbum> =
        PickerAlbums.merge(
            cloud = repository.loadRemoteAlbums().onFailure(onFailure).getOrDefault(emptyList())
                .filter { it.assetCount > 0 },
            folders = runCatching { device.folders(mimeTypes) }.onFailure(onFailure).getOrDefault(emptyList()),
        )

    suspend fun page(
        albumId: String,
        token: String?,
        pageSize: Int,
        allowImages: Boolean,
        allowVideos: Boolean,
    ): FolderPage {
        val bucketId = albumId.removePrefix(PickerAlbums.FOLDER_PREFIX).toLongOrNull()
            ?: return FolderPage(emptyList(), null)
        val inFolder = device.items(bucketId, firstPage = token == null)
        if (token == null || token.startsWith(DEVICE_PAGE)) {
            val items = inFolder.filter { if (it.type == MediaType.VIDEO) allowVideos else allowImages }
            val start = (token?.removePrefix(DEVICE_PAGE)?.toIntOrNull() ?: 0).coerceIn(0, items.size)
            val end = (start + pageSize).coerceAtMost(items.size)
            val page = items.subList(start, end)
            device.rememberServed(page)
            val next = if (end < items.size) {
                DEVICE_PAGE + end
            } else {
                albums(null) {}.firstOrNull { it.id == albumId }?.cloudAlbumId?.let { "$CLOUD_PAGE$it:1" }
            }
            return FolderPage(page, next)
        }
        val cloudAlbumId = token.removePrefix(CLOUD_PAGE).substringBeforeLast(':')
        val result = repository.loadAlbumAssets(
            albumId = cloudAlbumId,
            page = token.substringAfterLast(':').toIntOrNull() ?: 1,
            allowImages = allowImages,
            allowVideos = allowVideos,
        )
        // A photo that is already in the folder is shown once, using the phone copy.
        val shownIds = inFolder.mapNotNullTo(HashSet()) { it.localId }
        return FolderPage(
            result.items.filterNot { it.localId in shownIds },
            result.nextPage?.let { "$CLOUD_PAGE$cloudAlbumId:$it" },
        )
    }

    private companion object {
        const val DEVICE_PAGE = "device:"
        const val CLOUD_PAGE = "cloud:"
    }
}
