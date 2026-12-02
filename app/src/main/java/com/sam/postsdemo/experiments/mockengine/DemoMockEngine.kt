package com.sam.postsdemo.experiments.mockengine

import com.sam.postsdemo.experiments.common.DemoRecordings
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.delay

/**
 * Experiment A: Ktor's MockEngine serves the recordings.
 *
 * The engine is chosen when the HttpClient is built, so demo mode is fixed for that client's lifetime.
 * MockEngine has no way to fall through to a real engine: every request it receives is answered from
 * recordings, and unconfigured requests get the fail-closed 503.
 * Public API only.
 */
object DemoMockEngine {

    fun create(recordings: DemoRecordings): MockEngine {
        val config = MockEngineConfig().apply {
            reuseHandlers = true
            addHandler { request ->
                val recorded = recordings.find(request.method.value, request.url.encodedPath) { name ->
                    request.url.parameters[name]
                } ?: DemoRecordings.NOT_AVAILABLE_IN_DEMO
                delay(recorded.delayMs)
                respond(
                    content = recorded.body,
                    status = HttpStatusCode.fromValue(recorded.status),
                    headers = headersOf(HttpHeaders.ContentType, recorded.contentType)
                )
            }
        }
        return MockEngine(config)
    }

    /** Engine selection at client build time: the only switch point approach A offers. */
    fun select(
        demoEnabled: Boolean,
        recordings: DemoRecordings,
        liveEngine: () -> HttpClientEngine
    ): HttpClientEngine = if (demoEnabled) create(recordings) else liveEngine()
}
