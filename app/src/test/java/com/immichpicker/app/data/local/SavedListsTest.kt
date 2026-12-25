package com.immichpicker.app.data.local

import com.immichpicker.app.data.model.RemoteAlbum
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SavedListsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val old = listOf(RemoteAlbum(id = "a", name = "Trips", assetCount = 2, updatedAtMs = 5L))
    private val new = old + RemoteAlbum(id = "b", name = "New")
    private var clock = 1_000_000L

    private fun lists() = SavedLists(
        File(folder.root, "lists/albums.json"),
        RemoteAlbum.serializer(),
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) { clock }

    @Test
    fun firstLookWaitsForTheRealList() = runBlocking {
        assertEquals(old, lists().get("me") { Result.success(old) }.getOrThrow())
    }

    @Test
    fun afterARestartTheOldListComesAtOnceAndTheNewOneNextTime() = runBlocking {
        lists().reload("me") { Result.success(old) }
        val restarted = lists()
        val server = CompletableDeferred<Result<List<RemoteAlbum>>>()
        // The server has not answered yet, so anything but the saved list would hang here.
        assertEquals(old, restarted.get("me") { server.await() }.getOrThrow())
        server.complete(Result.success(new))
        restarted.reload("me") { Result.success(new) }
        assertEquals(new, restarted.peek("me"))
        assertEquals(new, lists().peek("me"))
    }

    @Test
    fun aFailedLoadKeepsTheSavedList() = runBlocking {
        val lists = lists()
        lists.reload("me") { Result.success(old) }
        assertTrue(lists.reload("me") { error("server down") }.isFailure)
        assertEquals(old, lists.peek("me"))
    }

    @Test
    fun aFreshListWinsWhenItArrivesInTime() = runBlocking {
        val lists = lists()
        lists.reload("me") { Result.success(old) }
        clock += 60_000L
        assertEquals(new, lists.get("me", freshWaitMs = 5_000L) { Result.success(new) }.getOrThrow())
    }

    @Test
    fun accountsAreKeptApart() = runBlocking {
        val lists = lists()
        lists.reload("me") { Result.success(old) }
        assertEquals(null, lists.peek("someone else"))
    }

    @Test
    fun anAlbumPageIsOnlyUsedWhileTheAlbumIsUnchanged() {
        val pages = SavedAlbumPages(File(folder.root, "pages"))
        pages.write("a-1-ALL", SavedAlbumPage("5-2", emptyList(), 2))
        assertEquals(2, pages.read("a-1-ALL", "5-2")?.nextPage)
        assertEquals(null, pages.read("a-1-ALL", "6-3"))
    }
}
