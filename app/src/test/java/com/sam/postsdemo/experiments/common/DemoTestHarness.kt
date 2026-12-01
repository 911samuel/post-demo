package com.sam.postsdemo.experiments.common

import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.data.remote.createSpaceflightNewsApi
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.File

/** The real bundled recordings in src/main/assets (unit tests run with the module dir as working dir). */
val bundledAssets = AssetReader { path -> File("src/main/assets/$path").takeIf { it.isFile }?.readBytes() }

fun inMemoryAssets(files: Map<String, String>) = AssetReader { path -> files[path]?.encodeToByteArray() }

const val LIVE_TITLE = "LIVE article from the backend"

/** Plays the live backend. requestCount proves whether anything reached it (AC2 / AC3). */
class LiveBackend : AutoCloseable {
    private val server = MockWebServer()

    init {
        repeat(50) {
            server.enqueue(
                MockResponse()
                    .setHeader(HttpHeaders.ContentType, "application/json")
                    .setBody(
                        """{"count":1,"next":null,"previous":null,"results":[{"id":1,"title":"$LIVE_TITLE",""" +
                            """"image_url":null,"news_site":"Live","summary":null,"published_at":null}]}"""
                    )
            )
        }
        server.start()
    }

    val baseUrl: String get() = server.url("/").toString()
    val requestCount: Int get() = server.requestCount

    override fun close() = server.shutdown()
}

/** The app's real HttpClient config + Ktorfit on the given engine, pointed at [baseUrl]. */
fun demoApi(
    engine: HttpClientEngine,
    baseUrl: String,
    configure: HttpClientConfig<*>.() -> Unit = {}
): SpaceflightNewsApi = HttpClientFactory
    .createKtorfit(HttpClientFactory.create(engine, enableLogging = false, configure = configure), baseUrl)
    .createSpaceflightNewsApi()

/**
 * Stand-in for a Ktor-plugin auth/crypto step like EmilHttpClient's OAuthAuthorizationHeaderPlugin:
 * without a token it fails the request, as the real one cannot attach credentials in demo mode.
 */
class FakeTokenStore(var token: String? = null)

fun fakeAuthPlugin(tokens: FakeTokenStore) = createClientPlugin("FakeAuth") {
    onRequest { request, _ ->
        val token = tokens.token ?: throw IllegalStateException("no access token")
        request.headers.append(HttpHeaders.Authorization, "Bearer $token")
    }
}

/** Stand-in for the Employee App's RFC8188CryptoInterceptor: throws without a shared key. */
class FakeCryptoInterceptor(private val key: String? = null) : Interceptor {
    var calls = 0
        private set

    override fun intercept(chain: Interceptor.Chain): Response {
        calls++
        checkNotNull(key) { "No shared secret key" }
        return chain.proceed(chain.request())
    }
}
