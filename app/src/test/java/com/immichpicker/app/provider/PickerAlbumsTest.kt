package com.immichpicker.app.provider

import com.immichpicker.app.data.model.RemoteAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PickerAlbumsTest {
    private fun cloud(id: String, name: String, updated: Long = 1L, count: Int = 5, cover: String? = "cover-$id") =
        RemoteAlbum(id, name, assetCount = count, thumbnailAssetId = cover, updatedAtMs = updated)

    private fun folder(id: Long, name: String, newest: Long = 1L, path: String = "Pictures/$name/") =
        DeviceFolder(id, name, path, 3, "local-image-$id", newest)

    @Test
    fun `phone only and cloud only albums are mixed newest first`() {
        val albums = PickerAlbums.merge(
            listOf(cloud("a", "Old trip", 10L), cloud("b", "New trip", 30L)),
            listOf(folder(7L, "WhatsApp Images", 20L)),
        )
        assertEquals(listOf("New trip", "WhatsApp Images", "Old trip"), albums.map { it.name })
        assertEquals(listOf("b", "folder-7", "a"), albums.map { it.id })
    }

    @Test
    fun `same name becomes one album backed by both`() {
        val album = PickerAlbums.merge(listOf(cloud("a", "trips ", 50L)), listOf(folder(7L, "Trips", 20L))).single()
        assertEquals(7L, album.bucketId)
        assertEquals("a", album.cloudAlbumId)
        assertEquals("local-image-7", album.coverMediaId)
        assertEquals(50L, album.dateMillis)
    }

    @Test
    fun `combined cloud album without a cover is still combined`() {
        val album = PickerAlbums.merge(listOf(cloud("a", "Trips", cover = null)), listOf(folder(7L, "Trips"))).single()
        assertEquals("a", album.cloudAlbumId)
    }

    @Test
    fun `ambiguous names are not combined`() {
        val twoFolders = PickerAlbums.merge(listOf(cloud("a", "Sent")), listOf(folder(1L, "Sent"), folder(2L, "Sent")))
        assertEquals(3, twoFolders.size)
        val twoClouds = PickerAlbums.merge(listOf(cloud("a", "Sent"), cloud("b", "Sent")), listOf(folder(1L, "Sent")))
        assertEquals(3, twoClouds.size)
    }

    @Test
    fun `folders the picker pins are left out and their cloud twins are labelled`() {
        val albums = PickerAlbums.merge(
            listOf(cloud("a", "Camera")),
            listOf(folder(1L, "Camera", path = "DCIM/Camera/"), folder(2L, "Screenshots", path = "Pictures/Screenshots/")),
        )
        assertEquals(listOf("Camera (cloud)"), albums.map { it.name })
        assertTrue(PickerAlbums.isPinnedByPicker("Download/"))
        assertFalse(PickerAlbums.isPinnedByPicker("Download/SealPlus/"))
    }

    @Test
    fun `mime filters follow the picker request`() {
        assertTrue(DeviceFolders.accepts(null, "video/mp4"))
        assertTrue(DeviceFolders.accepts(listOf("image/*"), "image/jpeg"))
        assertFalse(DeviceFolders.accepts(listOf("image/*"), "video/mp4"))
    }
}
