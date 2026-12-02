package com.sam.postsdemo.experiments.okhttpinterceptor

import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.FakeCheckResponseForErrorInterceptor
import com.sam.postsdemo.experiments.common.FakeCryptoInterceptor
import com.sam.postsdemo.experiments.common.FakeInvalidTokenException
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.demoApi
import com.sam.postsdemo.experiments.common.inMemoryAssets
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gap 2 follow-up: option D placed between the Employee App's error-mapping interceptor and the crypto
 * interceptor (MApiFactory order: CheckResponseForError -> Gzip -> crypto -> ...).
 * Demo answers then get the same typed exceptions as live ones, and crypto is still skipped.
 */
class DemoOkHttpInterceptorErrorContractTest {

    private val recordings = DemoRecordings(
        inMemoryAssets(
            mapOf(
                "demo/manifest.json" to """
                    {"routes":[
                      {"method":"GET","path":"/v4/articles/","query":{"ordering":"-published_at"},"bodyFile":"ok.json"},
                      {"method":"GET","path":"/v4/articles/","query":{"ordering":"title"},"status":401,"bodyFile":"err.json"}
                    ]}
                """.trimIndent(),
                "demo/ok.json" to """{"count":1,"results":[{"id":9,"title":"[DEMO] ok"}]}""",
                "demo/err.json" to """{"error":"invalid token"}"""
            )
        )
    )

    private fun okHttpInAppOrder(crypto: FakeCryptoInterceptor) = OkHttpClient.Builder()
        .addInterceptor(FakeCheckResponseForErrorInterceptor())
        .addInterceptor(DemoOkHttpInterceptor(recordings, DemoModeSwitch(true)))
        .addInterceptor(crypto)
        .build()

    @Test
    fun `recorded 401 becomes the same typed InvalidTokenException as live, crypto skipped`() = runBlocking {
        val crypto = FakeCryptoInterceptor(key = null)
        LiveBackend().use { live ->
            val api = demoApi(OkHttp.create { preconfigured = okHttpInAppOrder(crypto) }, live.baseUrl)

            val error = runCatching { api.getArticles(ordering = "title") }.exceptionOrNull()!!

            assertTrue(generateSequence(error) { it.cause }.any { it is FakeInvalidTokenException })
            assertEquals(0, crypto.calls)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `recorded 200 passes the error mapping and decodes normally`() = runBlocking {
        val crypto = FakeCryptoInterceptor(key = null)
        LiveBackend().use { live ->
            val api = demoApi(OkHttp.create { preconfigured = okHttpInAppOrder(crypto) }, live.baseUrl)

            assertEquals("[DEMO] ok", api.getArticles().results.single().title)
            assertEquals(0, crypto.calls)
            assertEquals(0, live.requestCount)
        }
    }
}
