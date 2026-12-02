package com.sam.postsdemo.experiments.routingengine

import com.sam.postsdemo.data.dto.ArticlesResponseDto
import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.FakeAuthState
import com.sam.postsdemo.experiments.common.FakeCheckResponseForErrorInterceptor
import com.sam.postsdemo.experiments.common.FakeHttpException
import com.sam.postsdemo.experiments.common.FakeInvalidTokenException
import com.sam.postsdemo.experiments.common.FakeUnexpectedHttpResponseCodeException
import com.sam.postsdemo.experiments.common.LIVE_TITLE
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.UnmatchedPolicy
import com.sam.postsdemo.experiments.common.demoApi
import com.sam.postsdemo.experiments.common.inMemoryAssets
import com.sam.postsdemo.experiments.common.liveArticlesResponse
import com.sam.postsdemo.experiments.common.realisticOAuthPlugin
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.auth.Auth
import io.ktor.client.plugins.auth.providers.BearerTokens
import io.ktor.client.plugins.auth.providers.bearer
import io.ktor.client.plugins.cache.HttpCache
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.serialization.JsonConvertException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Gap 2: experiment B against redirects, HttpCache, auth and the Employee App's error contract. */
class DemoRoutingEngineStackTest {

    private val demoTitle = "[DEMO] Recorded article"

    private fun recordings(host: String, articleHeaders: String = "{}") = DemoRecordings(
        inMemoryAssets(
            mapOf(
                "demo/manifest.json" to """
                    {"routes":[
                      {"method":"GET","host":"$host","path":"/v4/old-articles/","status":302,
                       "headers":{"Location":"/v4/articles/?ordering=-published_at"}},
                      {"method":"GET","host":"$host","path":"/v4/moved-away/","status":302,
                       "headers":{"Location":"http://other.example/v4/articles/?ordering=-published_at"}},
                      {"method":"GET","host":"$host","path":"/v4/articles/","query":{"ordering":"-published_at"},
                       "bodyFile":"articles.json","headers":$articleHeaders},
                      {"method":"GET","host":"$host","path":"/v4/secure/","status":401,
                       "headers":{"WWW-Authenticate":"Bearer realm=\"demo\""},"bodyFile":"unauthorized.json"},
                      {"method":"GET","host":"$host","path":"/v4/expired/","status":401,"bodyFile":"unauthorized.json"},
                      {"method":"DELETE","host":"$host","path":"/v4/reports/7/","status":204}
                    ]}
                """.trimIndent(),
                "demo/articles.json" to """{"count":1,"results":[{"id":9,"title":"$demoTitle"}]}""",
                "demo/unauthorized.json" to """{"error":"invalid token"}"""
            )
        )
    )

    private fun engine(
        live: LiveBackend,
        demo: DemoModeSwitch,
        articleHeaders: String = "{}",
        forceNoStore: Boolean = true,
        okHttp: OkHttpClient? = null
    ) = DemoRoutingEngine(
        delegate = OkHttp.create { if (okHttp != null) preconfigured = okHttp },
        recordings = recordings(live.host, articleHeaders),
        demoMode = demo,
        forceNoStore = forceNoStore
    )

    /** Shaped like the Employee App's createKtorfit client: no expectSuccess, extra plugins via [configure]. */
    private fun appLikeClient(engine: DemoRoutingEngine, configure: HttpClientConfig<*>.() -> Unit = {}): HttpClient =
        HttpClientFactory.create(engine, enableLogging = false) {
            expectSuccess = false
            configure()
        }

    // ---- Redirects (Ktor follows them by default; the Employee App does not change that) ----

    @Test
    fun `recorded redirect to a configured path is followed and served from recordings`() = runBlocking {
        LiveBackend().use { live ->
            val client = appLikeClient(engine(live, DemoModeSwitch(true)))

            val articles = client.get("${live.baseUrl}v4/old-articles/").body<ArticlesResponseDto>()

            assertEquals(demoTitle, articles.results.single().title)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `recorded redirect to another host fails closed instead of leaving the device`() = runBlocking {
        LiveBackend().use { live ->
            val client = appLikeClient(engine(live, DemoModeSwitch(true)))

            // No DNS lookup for other.example happens; a network attempt would throw UnknownHostException.
            val response = client.get("${live.baseUrl}v4/moved-away/")

            assertEquals(503, response.status.value)
            assertEquals("fail-closed", response.headers[DemoRoutingEngine.DEMO_HEADER])
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `demo off - live redirects are followed unchanged`() = runBlocking {
        val live = LiveBackend(
            listOf(
                MockResponse().setResponseCode(302).setHeader(HttpHeaders.Location, "/v4/articles/?ordering=-published_at"),
                liveArticlesResponse()
            )
        )
        live.use {
            val articles = appLikeClient(engine(live, DemoModeSwitch(false)))
                .get("${live.baseUrl}v4/old-articles/").body<ArticlesResponseDto>()

            assertEquals(LIVE_TITLE, articles.results.single().title)
            assertEquals(2, live.requestCount)
        }
    }

    // ---- HttpCache (installed by the Employee App's EmilHttpClient) ----

    @Test
    fun `without no-store a cacheable demo response leaks into live mode after switching off`() = runBlocking {
        val demo = DemoModeSwitch(true)
        LiveBackend().use { live ->
            val engine = engine(live, demo, articleHeaders = """{"Cache-Control":"max-age=60"}""", forceNoStore = false)
            val api = demoApi(engine, live.baseUrl) { install(HttpCache) }

            assertEquals(demoTitle, api.getArticles().results.single().title)
            demo.isEnabled = false

            assertEquals(demoTitle, api.getArticles().results.single().title)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `with forced no-store the next live request goes to the backend`() = runBlocking {
        val demo = DemoModeSwitch(true)
        LiveBackend().use { live ->
            val engine = engine(live, demo, articleHeaders = """{"Cache-Control":"max-age=60"}""")
            val api = demoApi(engine, live.baseUrl) { install(HttpCache) }

            assertEquals(demoTitle, api.getArticles().results.single().title)
            demo.isEnabled = false

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
            assertEquals(1, live.requestCount)
        }
    }

    @Test
    fun `a cached live response is served after switching demo on - the recording is not used`() = runBlocking {
        val demo = DemoModeSwitch(false)
        val live = LiveBackend(listOf(liveArticlesResponse().setHeader(HttpHeaders.CacheControl, "max-age=60")))
        live.use {
            val api = demoApi(engine(live, demo), live.baseUrl) { install(HttpCache) }

            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
            demo.isEnabled = true

            // HttpCache answers above the engine, so the demo engine is never asked. No network either.
            assertEquals(LIVE_TITLE, api.getArticles().results.single().title)
            assertEquals(1, live.requestCount)
        }
    }

    // ---- Auth ----

    @Test
    fun `real-style OAuth plugin without an auth state skips silently - demo works`() = runBlocking {
        val auth = FakeAuthState(isPossible = false)
        LiveBackend().use { live ->
            val api = demoApi(engine(live, DemoModeSwitch(true)), live.baseUrl) { install(realisticOAuthPlugin(auth)) }

            assertEquals(demoTitle, api.getArticles().results.single().title)
            assertEquals(0, auth.identityProviderCalls)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `real-style OAuth plugin with an expired token refreshes at the identity provider in demo mode`() =
        runBlocking {
            val auth = FakeAuthState(isPossible = true, tokenExpired = true)
            LiveBackend().use { live ->
                val api = demoApi(engine(live, DemoModeSwitch(true)), live.baseUrl) {
                    install(realisticOAuthPlugin(auth))
                }

                assertEquals(demoTitle, api.getArticles().results.single().title)
                // The backend saw nothing, but the identity provider was called: outside Ktor, not interceptable.
                assertEquals(1, auth.identityProviderCalls)
                assertEquals(0, live.requestCount)
            }
        }

    @Test
    fun `with fail-closed, skipping the OAuth plugin whenever demo is on avoids the refresh`() = runBlocking {
        val auth = FakeAuthState(isPossible = true, tokenExpired = true)
        val demo = DemoModeSwitch(true)
        LiveBackend().use { live ->
            val api = demoApi(engine(live, demo), live.baseUrl) {
                // Safe only with FAIL_CLOSED: then no demo-mode request can reach a backend that needs a token.
                install(realisticOAuthPlugin(auth, skip = { demo.isEnabled }))
            }

            assertEquals(demoTitle, api.getArticles().results.single().title)
            assertEquals(0, auth.identityProviderCalls)
        }
    }

    @Test
    fun `Ktor Auth plugin - recorded 401 triggers one refresh, which is itself answered in demo mode`() = runBlocking {
        var refreshCalls = 0
        LiveBackend().use { live ->
            val client = appLikeClient(engine(live, DemoModeSwitch(true))) {
                install(Auth) {
                    bearer {
                        loadTokens { BearerTokens("old-access", "refresh") }
                        refreshTokens {
                            refreshCalls++
                            val refreshed = client.post("${live.baseUrl}oauth/token") { markAsRefreshTokenRequest() }
                            if (refreshed.status.isSuccess()) BearerTokens("new-access", "refresh") else null
                        }
                    }
                }
            }

            val response = client.get("${live.baseUrl}v4/secure/")

            assertEquals(401, response.status.value)
            assertEquals(1, refreshCalls)
            assertEquals(0, live.requestCount)
        }
    }

    // ---- The Employee App's error contract (CheckResponseForErrorInterceptor, below the engine) ----

    private fun errorMappingOkHttp() = OkHttpClient.Builder().addInterceptor(FakeCheckResponseForErrorInterceptor()).build()

    private fun Throwable.chain() = generateSequence(this) { it.cause }.toList()

    @Test
    fun `live 401 becomes the typed InvalidTokenException`() = runBlocking {
        val live = LiveBackend(listOf(MockResponse().setResponseCode(401).setBody("""{"error":"invalid token"}""")))
        live.use {
            val client = appLikeClient(engine(live, DemoModeSwitch(false), okHttp = errorMappingOkHttp()))

            val error = runCatching { client.get("${live.baseUrl}v4/expired/").body<ArticlesResponseDto>() }
                .exceptionOrNull()!!

            assertTrue(error.chain().any { it is FakeInvalidTokenException })
        }
    }

    @Test
    fun `recorded 401 in demo mode does NOT become InvalidTokenException - feature error handling differs`() =
        runBlocking {
            LiveBackend().use { live ->
                val client = appLikeClient(engine(live, DemoModeSwitch(true), okHttp = errorMappingOkHttp()))

                val error = runCatching { client.get("${live.baseUrl}v4/expired/").body<ArticlesResponseDto>() }
                    .exceptionOrNull()!!

                // The recorded error body is decoded as the success DTO instead and fails as a conversion error.
                assertFalse(error.chain().any { it is FakeHttpException })
                assertFalse(error is IOException)
                assertTrue(error is JsonConvertException)
                assertEquals(0, live.requestCount)
            }
        }

    @Test
    fun `204 is an error on the live path but a success from a recording`() = runBlocking {
        val live = LiveBackend(listOf(MockResponse().setResponseCode(204)))
        live.use {
            val liveClient = appLikeClient(engine(live, DemoModeSwitch(false), okHttp = errorMappingOkHttp()))
            val liveError = runCatching { liveClient.delete("${live.baseUrl}v4/reports/7/") }.exceptionOrNull()!!
            assertTrue(liveError.chain().any { it is FakeUnexpectedHttpResponseCodeException })

            val demoClient = appLikeClient(engine(live, DemoModeSwitch(true), okHttp = errorMappingOkHttp()))
            assertEquals(204, demoClient.delete("${live.baseUrl}v4/reports/7/").status.value)
        }
    }
}
