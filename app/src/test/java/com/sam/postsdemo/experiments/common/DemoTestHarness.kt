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
import okhttp3.mockwebserver.RecordedRequest
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.io.File

/** The real bundled recordings in src/debug/assets (debug builds only; unit tests run with the module dir as working dir). */
val bundledAssets = AssetReader { path -> File("src/debug/assets/$path").takeIf { it.isFile }?.readBytes() }

fun inMemoryAssets(files: Map<String, String>) = AssetReader { path -> files[path]?.encodeToByteArray() }

const val LIVE_TITLE = "LIVE article from the backend"

const val LIVE_ARTICLES_JSON =
    """{"count":1,"next":null,"previous":null,"results":[{"id":1,"title":"$LIVE_TITLE",""" +
        """"image_url":null,"news_site":"Live","summary":null,"published_at":null}]}"""

fun liveArticlesResponse(): MockResponse = MockResponse()
    .setHeader(HttpHeaders.ContentType, "application/json")
    .setBody(LIVE_ARTICLES_JSON)

/**
 * Plays the live backend. requestCount proves whether anything reached it (AC2 / AC3).
 * By default it answers 50 requests with the live article list; pass [responses] to script it.
 */
class LiveBackend(responses: List<MockResponse> = List(50) { liveArticlesResponse() }) : AutoCloseable {
    private val server = MockWebServer()

    init {
        responses.forEach(server::enqueue)
        server.start()
    }

    val baseUrl: String get() = server.url("/").toString()
    val host: String get() = server.hostName
    val requestCount: Int get() = server.requestCount

    fun takeRequest(): RecordedRequest = server.takeRequest(2, TimeUnit.SECONDS)
        ?: error("The live backend received no request")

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

/**
 * Faithful stand-in for the Employee App's OAuthAuthorizationHeaderPlugin (emil/stack/authorization):
 * skips silently when OAuth is not possible, otherwise gets a valid token, refreshing it first if expired.
 * The refresh happens through AppAuth, outside Ktor, so a demo engine cannot intercept it.
 */
class FakeAuthState(var isPossible: Boolean, var tokenExpired: Boolean = false) {
    /** Calls that would go to the identity provider (Entra ID) over the network. */
    var identityProviderCalls = 0
        private set

    suspend fun performWithValidTokens(callback: suspend (accessToken: String) -> Unit) {
        if (tokenExpired) {
            identityProviderCalls++
            tokenExpired = false
        }
        callback("access-token")
    }
}

fun realisticOAuthPlugin(state: FakeAuthState, skip: () -> Boolean = { false }) =
    createClientPlugin("RealisticOAuth") {
        onRequest { request, _ ->
            if (skip()) return@onRequest
            if (!state.isPossible) return@onRequest
            state.performWithValidTokens { request.headers[HttpHeaders.Authorization] = "Bearer $it" }
        }
    }

/** Stand-ins for the Employee App's typed M-Api exceptions: IOExceptions that carry the okhttp3.Response. */
open class FakeHttpException(val response: Response) : IOException("HTTP ${response.code}")
class FakeInvalidTokenException(response: Response) : FakeHttpException(response)
class FakeServerErrorException(response: Response) : FakeHttpException(response)
class FakeUnexpectedHttpResponseCodeException(response: Response) : FakeHttpException(response)

/** Stand-in for CheckResponseForErrorInterceptor: only 200, 208 and 304 pass; everything else throws. */
class FakeCheckResponseForErrorInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        throw when (response.code) {
            401, 498 -> FakeInvalidTokenException(response)
            500 -> FakeServerErrorException(response)
            200, 208, 304 -> return response
            else -> FakeUnexpectedHttpResponseCodeException(response)
        }
    }
}
