package com.sam.postsdemo.experiments.routingengine

import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.UnmatchedPolicy
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.delay

/**
 * Experiment B: a Ktor engine that answers configured demo routes itself and delegates everything else
 * to the real engine (OkHttp).
 *
 * Demo mode is read per request, so it can change at runtime without rebuilding the client.
 * Overriding `execute` and calling `callContext()` / `delegate.execute()` need `@OptIn(InternalAPI::class)`.
 */
@OptIn(InternalAPI::class)
class DemoRoutingEngine(
    private val delegate: HttpClientEngine,
    private val recordings: DemoRecordings,
    private val demoMode: DemoModeSwitch,
    private val unmatchedPolicy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED
) : HttpClientEngineBase("demo-routing") {

    override val config: HttpClientEngineConfig get() = delegate.config

    // The client rejects requests needing capabilities the engine lacks (e.g. HttpTimeout), so forward them.
    override val supportedCapabilities: Set<HttpClientEngineCapability<*>>
        get() = delegate.supportedCapabilities

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        if (!demoMode.isEnabled) return delegate.execute(data)

        val recorded = recordings.find(data.method.value, data.url.encodedPath) { data.url.parameters[it] }
            ?: when (unmatchedPolicy) {
                UnmatchedPolicy.PASS_THROUGH -> return delegate.execute(data)
                UnmatchedPolicy.FAIL_CLOSED -> DemoRecordings.NOT_AVAILABLE_IN_DEMO
            }
        delay(recorded.delayMs)
        return HttpResponseData(
            statusCode = HttpStatusCode.fromValue(recorded.status),
            requestTime = GMTDate(),
            headers = headersOf(HttpHeaders.ContentType, recorded.contentType),
            version = HttpProtocolVersion.HTTP_1_1,
            body = ByteReadChannel(recorded.body),
            callContext = callContext()
        )
    }

    override fun close() {
        super.close()
        delegate.close()
    }
}
