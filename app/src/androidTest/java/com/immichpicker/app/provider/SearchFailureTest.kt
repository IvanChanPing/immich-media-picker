package com.immichpicker.app.provider

import android.os.Bundle
import android.os.CancellationSignal
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.immichpicker.app.ImmichPickerApplication
import com.immichpicker.app.data.model.ServerConfig
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Android's picker remembers an empty search reply for good, so a failure must never look like one. */
@RunWith(AndroidJUnit4::class)
class SearchFailureTest {
    @Test
    fun failedSearchIsAnErrorAndEmptySearchIsNot() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ImmichPickerApplication
        var broken = true
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when {
                    broken -> MockResponse().setResponseCode(500)
                    request.path.orEmpty().contains("/search/person") -> MockResponse().setBody("[]")
                    else -> MockResponse().setBody("""{"assets":{"items":[],"nextPage":null}}""")
                }
            }
            server.start()
            app.preferences.saveConfig(
                ServerConfig(serverUrl = server.url("/").toString().trimEnd('/'), credential = "key", userEmail = "t@example.com"),
            )
            app.contentResolver.acquireContentProviderClient(CloudMediaSyncHelper.authority)!!.use { client ->
                val provider = client.localContentProvider as ImmichCloudMediaProvider
                assertThrows(IllegalStateException::class.java) {
                    provider.onSearchMedia("dodge charger", Bundle(), CancellationSignal())
                }
                broken = false
                provider.onSearchMedia("dodge charger", Bundle(), CancellationSignal()).use { assertEquals(0, it.count) }
            }
        }
    }
}
