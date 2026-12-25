package com.immichpicker.app.data.local

import com.immichpicker.app.data.model.MediaItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One page of an Immich album. [version] is the album's change time and photo count when it was saved. */
@Serializable
data class SavedAlbumPage(val version: String, val items: List<MediaItem>, val nextPage: Int?)

/**
 * Purpose: open an album that was opened before without asking the server again.
 * Invocation: MediaRepository.loadAlbumAssets.
 * Contract: a page is only used while the album still has the same [SavedAlbumPage.version]. Links to
 * phone copies are never saved, because those files can be deleted at any time.
 */
class SavedAlbumPages(private val dir: File) {
    fun read(name: String, version: String): SavedAlbumPage? = runCatching {
        json.decodeFromString(SavedAlbumPage.serializer(), file(name).readText()).takeIf { it.version == version }
    }.getOrNull()?.also { file(name).setLastModified(System.currentTimeMillis()) }

    fun write(name: String, page: SavedAlbumPage) {
        runCatching {
            dir.mkdirs()
            val temporary = File(dir, "$name.${System.nanoTime()}.tmp")
            temporary.writeText(json.encodeToString(SavedAlbumPage.serializer(), page))
            check(temporary.renameTo(file(name)))
            dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(MAX_FILES).forEach { it.delete() }
        }
    }

    fun clear() {
        dir.deleteRecursively()
    }

    private fun file(name: String) = File(dir, "$name.json")

    private companion object {
        const val MAX_FILES = 200
        val json = Json { ignoreUnknownKeys = true }
    }
}
