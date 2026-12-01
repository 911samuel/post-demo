package com.sam.postsdemo.experiments.mockengine

import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.FakeCryptoInterceptor
import com.sam.postsdemo.experiments.common.FakeTokenStore
import com.sam.postsdemo.experiments.common.LIVE_TITLE
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.bundledAssets
import com.sam.postsdemo.experiments.common.demoApi
import com.sam.postsdemo.experiments.common.fakeAuthPlugin
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.ServerResponseException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Experiment A: MockEngine chosen at client build time. */
class DemoMockEngineTest {

    private val recordings = DemoRecordings(bundledAssets)

    @Test
    fun `AC1 demo on - configured request returns bundled recording through Ktorfit`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(DemoMockEngine.select(true, recordings) { OkHttp.create() }, live.baseUrl)

            val result = api.getArticles()

            assertEquals(3, result.results.size)
            assertTrue(result.results.all { it.title.startsWith("[DEMO]") })
        }
    }

    @Test
    fun `AC2 demo on - nothing reaches the backend, unconfigured requests fail closed`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(DemoMockEngine.select(true, recordings) { OkHttp.create() }, live.baseUrl)

            api.getArticles()
            val unconfigured = assertThrows(ServerResponseException::class.java) {
                runBlocking { api.getArticles(ordering = "title") }
            }

            assertEquals(503, unconfigured.response.status.value)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `AC3 demo off - live engine is used unchanged`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(DemoMockEngine.select(false, recordings) { OkHttp.create() }, live.baseUrl)

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
            assertEquals(1, live.requestCount)
        }
    }

    @Test
    fun `OkHttp-level crypto below the engine is never reached in demo mode`() = runBlocking {
        val crypto = FakeCryptoInterceptor(key = null)
        LiveBackend().use { live ->
            val liveEngine = { OkHttp.create { preconfigured = OkHttpClient.Builder().addInterceptor(crypto).build() } }
            val api = demoApi(DemoMockEngine.select(true, recordings, liveEngine), live.baseUrl)

            assertEquals(3, api.getArticles().results.size)
            assertEquals(0, crypto.calls)
        }
    }

    @Test
    fun `Ktor request plugins still run - a token-requiring plugin breaks demo unless the demo client omits it`() =
        runBlocking {
            LiveBackend().use { live ->
                val withAuth = demoApi(DemoMockEngine.create(recordings), live.baseUrl) {
                    install(fakeAuthPlugin(FakeTokenStore(token = null)))
                }
                val e = assertThrows(IllegalStateException::class.java) { runBlocking { withAuth.getArticles() } }
                assertEquals("no access token", e.message)

                // Approach A builds a separate client, so it can simply leave the plugin out.
                val withoutAuth = demoApi(DemoMockEngine.create(recordings), live.baseUrl)
                assertEquals(3, withoutAuth.getArticles().results.size)
            }
        }

    @Test
    fun `MockEngine keeps every request and response in memory`() = runBlocking {
        val engine = DemoMockEngine.create(DemoRecordings(bundledAssets.let { assets ->
            // Zero-delay copy of the bundled manifest so the loop is fast.
            com.sam.postsdemo.experiments.common.AssetReader { path ->
                if (path == "demo/manifest.json") {
                    assets.read(path)!!.decodeToString().replace("\"delayMs\": 400", "\"delayMs\": 0").encodeToByteArray()
                } else {
                    assets.read(path)
                }
            }
        }))
        LiveBackend().use { live ->
            val api = demoApi(engine, live.baseUrl)
            repeat(200) { api.getArticles() }
        }

        assertEquals(200, engine.requestHistory.size)
        assertEquals(200, engine.responseHistory.size)
    }
}
