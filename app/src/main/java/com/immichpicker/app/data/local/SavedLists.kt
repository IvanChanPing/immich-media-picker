package com.immichpicker.app.data.local

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Purpose: show a list (albums, people, phone folders) at once from the last time it was loaded,
 * and load it again in the background for the next look.
 * Invocation: MediaRepository and PickerFolders. Works across app restarts; one file per kind of list.
 * Contract: a failed load never replaces a saved list. Without a saved list the caller waits for the
 * real load, exactly as before. Keys keep accounts and file-type filters apart.
 * Verification: SavedListsTest.
 */
class SavedLists<T>(
    private val file: File,
    itemSerializer: KSerializer<T>,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val serializer = MapSerializer(String.serializer(), ListSerializer(itemSerializer))
    private var saved: LinkedHashMap<String, List<T>>? = null
    private val loading = HashMap<String, Deferred<Result<List<T>>>>()
    private val loadedAt = HashMap<String, Long>()

    @Synchronized
    fun peek(key: String): List<T>? = all()[key]

    /** The saved list, or a real load when there is none. [freshWaitMs]: how long a fresh list may still win. */
    suspend fun get(key: String, freshWaitMs: Long = 0L, load: suspend () -> Result<List<T>>): Result<List<T>> {
        val old = peek(key) ?: return reload(key, load)
        val fresh = startLoad(key, evenIfRecent = false, load) ?: return Result.success(old)
        val inTime = if (freshWaitMs > 0L) withTimeoutOrNull(freshWaitMs) { fresh.await() } else null
        return Result.success(inTime?.getOrNull() ?: old)
    }

    /** Always loads, and saves the result when the load succeeded. */
    suspend fun reload(key: String, load: suspend () -> Result<List<T>>): Result<List<T>> =
        checkNotNull(startLoad(key, evenIfRecent = true, load)).await()

    @Synchronized
    fun clear() {
        saved = LinkedHashMap()
        loadedAt.clear()
        file.delete()
    }

    @Synchronized
    private fun startLoad(
        key: String,
        evenIfRecent: Boolean,
        load: suspend () -> Result<List<T>>,
    ): Deferred<Result<List<T>>>? {
        loading[key]?.let { return it }
        if (!evenIfRecent && now() - (loadedAt[key] ?: 0L) < RECENT_MS) return null
        val job = scope.async(start = CoroutineStart.LAZY) {
            val result = runCatching { load().getOrThrow() }
            finished(key, result)
            result
        }
        loading[key] = job
        job.start()
        return job
    }

    @Synchronized
    private fun finished(key: String, result: Result<List<T>>) {
        loading.remove(key)
        val items = result.getOrNull() ?: return
        loadedAt[key] = now()
        val lists = all()
        if (lists[key] == items) return
        lists.remove(key)
        lists[key] = items
        while (lists.size > MAX_KEYS) lists.remove(lists.keys.first())
        runCatching {
            file.parentFile?.mkdirs()
            val temporary = File(file.path + ".tmp")
            temporary.writeText(json.encodeToString(serializer, lists))
            check(temporary.renameTo(file))
        }
    }

    private fun all(): LinkedHashMap<String, List<T>> = saved ?: LinkedHashMap(
        runCatching { json.decodeFromString(serializer, file.readText()) }.getOrDefault(emptyMap()),
    ).also { saved = it }

    private companion object {
        const val RECENT_MS = 10_000L
        const val MAX_KEYS = 6
        val json = Json { ignoreUnknownKeys = true }
    }
}
