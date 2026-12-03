package com.sam.postsdemo.demo

import com.sam.postsdemo.experiments.common.DemoRecordings
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headers
import kotlinx.coroutines.delay

/**
 * GTP-27971 chosen approach: the demo HttpClient runs on Ktor's MockEngine and answers only from the bundled
 * recordings. It is a separate client, so the live client contains no demo code at all.
 *
 * - Requests without a recording get [DemoRecordings.NOT_AVAILABLE_IN_DEMO] (503): MockEngine has no network.
 * - Every answer carries [DEMO_HEADER] and `Cache-Control: no-store`.
 * - Public Ktor API only. Debug builds only: `ktor-client-mock` is a debug dependency.
 */
object DemoEngine {

    const val DEMO_HEADER = "X-Demo-Recording"

    fun create(recordings: DemoRecordings): MockEngine = MockEngine { request ->
        val method = request.method.value
        val path = request.url.encodedPath
        val body = if (recordings.needsRequestBody(method, path)) request.body.toByteArray() else null
        val recorded = recordings.find(method, request.url.host, path, { request.url.parameters[it] }, body)
            ?: DemoRecordings.NOT_AVAILABLE_IN_DEMO
        delay(recorded.delayMs)
        respond(
            content = recorded.body,
            status = HttpStatusCode.fromValue(recorded.status),
            headers = headers {
                recorded.headers.forEach { (name, value) -> append(name, value) }
                set(HttpHeaders.ContentType, recorded.contentType)
                set(DEMO_HEADER, recorded.source.ifEmpty { "fail-closed" })
                set(HttpHeaders.CacheControl, "no-store")
            }
        )
    }
}
