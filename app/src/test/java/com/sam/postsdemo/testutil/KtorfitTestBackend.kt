package com.sam.postsdemo.testutil

import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.data.remote.createSpaceflightNewsApi
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf

/** Real Ktorfit + the app's HttpClient config on Ktor's MockEngine (same idea as the Employee App's FakeBackend). */
class KtorfitTestBackend(
    handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData
) {
    val engine = MockEngine { request -> handler(request) }

    val api: SpaceflightNewsApi = HttpClientFactory
        .createKtorfit(
            HttpClientFactory.create(engine, enableLogging = false),
            SpaceflightNewsApi.BASE_URL
        )
        .createSpaceflightNewsApi()
}

fun MockRequestHandleScope.jsonResponse(
    body: String,
    status: HttpStatusCode = HttpStatusCode.OK
): HttpResponseData = respond(
    content = body,
    status = status,
    headers = headersOf(HttpHeaders.ContentType, "application/json")
)

const val TWO_ARTICLES_JSON = """
{
  "count": 2, "next": null, "previous": null,
  "results": [
    {"id": 1, "title": "First", "image_url": "https://img/1.jpg", "news_site": "NASA",
     "summary": "s", "published_at": "2026-11-30T10:00:00Z", "unknown_field": true},
    {"id": 2, "title": "Second", "image_url": null, "news_site": null,
     "summary": null, "published_at": null}
  ]
}
"""
