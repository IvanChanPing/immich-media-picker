package io.github.immichmediapicker.diag

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Personal diagnostic build only (not part of the upstream fix): reports each picker search
 * outcome (result count or error class, duration, app version; never the query text) to the
 * owner's log collector so search behaviour on the phone can be checked without pulling logcat.
 * Fire-and-forget on one background thread with a bounded queue that drops the oldest entry.
 */
internal object SearchDiag {
    // Injected at build time from the SEARCH_DIAG_ENDPOINT secret; blank in any other build, which disables reporting.
    private val ENDPOINT: String = io.github.immichmediapicker.BuildConfig.SEARCH_DIAG_ENDPOINT
    private val executor = ThreadPoolExecutor(
        1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(32), ThreadPoolExecutor.DiscardOldestPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    fun report(context: Context?, line: String) {
        if (ENDPOINT.isBlank()) return
        val app = context?.applicationContext ?: return
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        val body = "${Instant.now()} v=$version ${line.take(400)}\n"
        executor.execute { runCatching { post(app, body) } }
    }

    private fun post(context: Context, body: String) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val network = cm.activeNetwork ?: return
        val caps = cm.getNetworkCapabilities(network) ?: return
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        ) return
        val conn = network.openConnection(URL(ENDPOINT)) as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            conn.setRequestProperty("X-Device", Build.MODEL)
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray()) }
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }
}
