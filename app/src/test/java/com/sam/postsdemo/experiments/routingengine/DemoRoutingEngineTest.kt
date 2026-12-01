package com.sam.postsdemo.experiments.routingengine

import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.FakeCryptoInterceptor
import com.sam.postsdemo.experiments.common.FakeTokenStore
import com.sam.postsdemo.experiments.common.LIVE_TITLE
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.UnmatchedPolicy
import com.sam.postsdemo.experiments.common.bundledAssets
import com.sam.postsdemo.experiments.common.demoApi
import com.sam.postsdemo.experiments.common.fakeAuthPlugin
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.ServerResponseException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Experiment B: delegating engine, demo mode read per request. */
class DemoRoutingEngineTest {

    private val recordings = DemoRecordings(bundledAssets)

    private fun engine(
        demo: DemoModeSwitch,
        policy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED,
        crypto: FakeCryptoInterceptor? = null
    ) = DemoRoutingEngine(
        delegate = OkHttp.create {
            if (crypto != null) preconfigured = OkHttpClient.Builder().addInterceptor(crypto).build()
        },
        recordings = recordings,
        demoMode = demo,
        unmatchedPolicy = policy
    )

    @Test
    fun `AC1 demo on - configured request returns bundled recording through Ktorfit`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(engine(DemoModeSwitch(true)), live.baseUrl)

            val result = api.getArticles()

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
    fun `AC3 demo off - requests are delegated to OkHttp unchanged`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(engine(DemoModeSwitch(false)), live.baseUrl)

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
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
            demo.isEnabled = false
            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)

            assertEquals(2, live.requestCount)
        }
    }

    @Test
    fun `pass-through policy sends unconfigured requests to the backend`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(engine(DemoModeSwitch(true), UnmatchedPolicy.PASS_THROUGH), live.baseUrl)

            assertEquals(LIVE_TITLE, api.getArticles(ordering = "title").results.single().title)
            assertEquals(1, live.requestCount)
        }
    }

    @Test
    fun `OkHttp-level crypto below the engine is never reached in demo mode`() = runBlocking {
        val crypto = FakeCryptoInterceptor(key = null)
        LiveBackend().use { live ->
            val api = demoApi(engine(DemoModeSwitch(true), crypto = crypto), live.baseUrl)

            assertEquals(3, api.getArticles().results.size)
            assertEquals(0, crypto.calls)
        }
    }

    @Test
    fun `Ktor request plugins still run - a token-requiring plugin breaks demo mode`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(engine(DemoModeSwitch(true)), live.baseUrl) {
                install(fakeAuthPlugin(FakeTokenStore(token = null)))
            }

            val e = assertThrows(IllegalStateException::class.java) { runBlocking { api.getArticles() } }
            assertEquals("no access token", e.message)
        }
    }

    @Test
    fun `delegate capabilities are forwarded so HttpTimeout can be installed`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(engine(DemoModeSwitch(false)), live.baseUrl) {
                install(HttpTimeout) { requestTimeoutMillis = 5_000 }
            }

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
        }
    }
}
