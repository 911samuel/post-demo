package com.sam.postsdemo.experiments.okhttpinterceptor

import com.sam.postsdemo.experiments.common.DemoModeSwitch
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
import java.io.IOException

/** Experiment D: OkHttp application interceptor under the Ktor OkHttp engine. */
class DemoOkHttpInterceptorTest {

    private val recordings = DemoRecordings(bundledAssets)

    private fun engine(demo: DemoModeSwitch) = OkHttp.create { addInterceptor(DemoOkHttpInterceptor(recordings, demo)) }

    @Test
    fun `AC1 demo on - configured request returns bundled recording through Ktorfit`() = runBlocking {
        LiveBackend().use { live ->
            val result = demoApi(engine(DemoModeSwitch(true)), live.baseUrl).getArticles()

            assertEquals(3, result.results.size)
            assertTrue(result.results.all { it.title.startsWith("[DEMO]") })
        }
    }

    @Test
    fun `AC2 demo on - nothing reaches the backend, unconfigured requests fail closed`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(engine(DemoModeSwitch(true)), live.baseUrl)

            api.getArticles()
            val unconfigured = assertThrows(ServerResponseException::class.java) {
                runBlocking { api.getArticles(ordering = "title") }
            }

            assertEquals(503, unconfigured.response.status.value)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `AC3 demo off - requests proceed unchanged`() = runBlocking {
        LiveBackend().use { live ->
            assertEquals(LIVE_TITLE, demoApi(engine(DemoModeSwitch(false)), live.baseUrl).getArticles().results.single().title)
            assertEquals(1, live.requestCount)
        }
    }

    @Test
    fun `demo mode can be toggled at runtime on the same client`() = runBlocking {
        val demo = DemoModeSwitch(false)
        LiveBackend().use { live ->
            val api = demoApi(engine(demo), live.baseUrl)

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
            demo.isEnabled = true
            assertTrue(api.getArticles().results.first().title.startsWith("[DEMO]"))
            assertEquals(1, live.requestCount)
        }
    }

    @Test
    fun `added via engine config on a preconfigured client it runs AFTER existing interceptors - crypto breaks demo`() =
        runBlocking {
            val crypto = FakeCryptoInterceptor(key = null)
            LiveBackend().use { live ->
                val engine = OkHttp.create {
                    preconfigured = OkHttpClient.Builder().addInterceptor(crypto).build()
                    addInterceptor(DemoOkHttpInterceptor(recordings, DemoModeSwitch(true)))
                }

                // OkHttp's async call wraps the interceptor's IllegalStateException in an IOException,
                // so the app would report "No internet connection" instead of the real cause.
                val e = assertThrows(IOException::class.java) {
                    runBlocking { demoApi(engine, live.baseUrl).getArticles() }
                }
                assertEquals("No shared secret key", generateSequence<Throwable>(e) { it.cause }.last().message)
                assertEquals(1, crypto.calls)
                assertEquals(0, live.requestCount)
            }
        }

    @Test
    fun `placed first in the preconfigured client it bypasses crypto`() = runBlocking {
        val crypto = FakeCryptoInterceptor(key = null)
        LiveBackend().use { live ->
            val engine = OkHttp.create {
                preconfigured = OkHttpClient.Builder()
                    .addInterceptor(DemoOkHttpInterceptor(recordings, DemoModeSwitch(true)))
                    .addInterceptor(crypto)
                    .build()
            }

            assertEquals(3, demoApi(engine, live.baseUrl).getArticles().results.size)
            assertEquals(0, crypto.calls)
        }
    }

    @Test
    fun `Ktor request plugins still run above the engine - a token-requiring plugin breaks demo mode`() =
        runBlocking {
            LiveBackend().use { live ->
                val api = demoApi(engine(DemoModeSwitch(true)), live.baseUrl) {
                    install(fakeAuthPlugin(FakeTokenStore(token = null)))
                }

                val e = assertThrows(IllegalStateException::class.java) { runBlocking { api.getArticles() } }
                assertEquals("no access token", e.message)
            }
        }
}
