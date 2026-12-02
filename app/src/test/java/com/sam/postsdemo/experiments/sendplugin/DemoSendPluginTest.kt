package com.sam.postsdemo.experiments.sendplugin

import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.FakeCryptoInterceptor
import com.sam.postsdemo.experiments.common.FakeTokenStore
import com.sam.postsdemo.experiments.common.LIVE_TITLE
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.bundledAssets
import com.sam.postsdemo.experiments.common.demoApi
import com.sam.postsdemo.experiments.common.fakeAuthPlugin
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.ServerResponseException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Experiment C: plugin returning a synthetic call from the Send hook. */
class DemoSendPluginTest {

    private val recordings = DemoRecordings(bundledAssets)

    private fun HttpClientConfig<*>.demoPlugin(demo: DemoModeSwitch) = install(DemoSendPlugin) {
        this.recordings = this@DemoSendPluginTest.recordings
        this.demoMode = demo
    }

    @Test
    fun `AC1 demo on - configured request returns bundled recording through Ktorfit`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(OkHttp.create(), live.baseUrl) { demoPlugin(DemoModeSwitch(true)) }

            val result = api.getArticles()

            assertEquals(3, result.results.size)
            assertTrue(result.results.all { it.title.startsWith("[DEMO]") })
        }
    }

    @Test
    fun `AC2 demo on - nothing reaches the backend, unconfigured requests fail closed`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(OkHttp.create(), live.baseUrl) { demoPlugin(DemoModeSwitch(true)) }

            api.getArticles()
            val unconfigured = assertThrows(ServerResponseException::class.java) {
                runBlocking { api.getArticles(ordering = "title") }
            }

            assertEquals(503, unconfigured.response.status.value)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `AC3 demo off - requests go to the engine unchanged`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(OkHttp.create(), live.baseUrl) { demoPlugin(DemoModeSwitch(false)) }

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
            assertEquals(1, live.requestCount)
        }
    }

    @Test
    fun `demo mode can be toggled at runtime on the same client`() = runBlocking {
        val demo = DemoModeSwitch(false)
        LiveBackend().use { live ->
            val api = demoApi(OkHttp.create(), live.baseUrl) { demoPlugin(demo) }

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
            demo.isEnabled = true
            assertTrue(api.getArticles().results.first().title.startsWith("[DEMO]"))
            assertEquals(1, live.requestCount)
        }
    }

    @Test
    fun `OkHttp-level crypto below the engine is never reached in demo mode`() = runBlocking {
        val crypto = FakeCryptoInterceptor(key = null)
        LiveBackend().use { live ->
            val engine = OkHttp.create { preconfigured = OkHttpClient.Builder().addInterceptor(crypto).build() }
            val api = demoApi(engine, live.baseUrl) { demoPlugin(DemoModeSwitch(true)) }

            assertEquals(3, api.getArticles().results.size)
            assertEquals(0, crypto.calls)
        }
    }

    @Test
    fun `Ktor request plugins still run before Send - a token-requiring plugin breaks demo mode`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(OkHttp.create(), live.baseUrl) {
                demoPlugin(DemoModeSwitch(true))
                install(fakeAuthPlugin(FakeTokenStore(token = null)))
            }

            val e = assertThrows(IllegalStateException::class.java) { runBlocking { api.getArticles() } }
            assertEquals("no access token", e.message)
        }
    }
}
