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
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headers
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Experiment B: a Ktor engine that answers configured demo routes itself and delegates everything else
 * to the real engine (OkHttp).
 *
 * Demo mode is read per request, so it can change at runtime without rebuilding the client.
 * Overriding `execute` and calling `callContext()` / `delegate.execute()` need `@OptIn(InternalAPI::class)`.
 *
 * Every demo answer carries [DEMO_HEADER] so logs and plugins can tell it from live traffic.
 * With [forceNoStore], demo answers are never cached by Ktor's HttpCache above the engine.
 */
@OptIn(InternalAPI::class)
class DemoRoutingEngine(
    private val delegate: HttpClientEngine,
    private val recordings: DemoRecordings,
    private val demoMode: DemoModeSwitch,
    private val unmatchedPolicy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED,
    private val forceNoStore: Boolean = true
) : HttpClientEngineBase("demo-routing") {

    override val config: HttpClientEngineConfig get() = delegate.config

    // The client rejects requests needing capabilities the engine lacks (e.g. HttpTimeout), so forward them.
    override val supportedCapabilities: Set<HttpClientEngineCapability<*>>
        get() = delegate.supportedCapabilities

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        if (!demoMode.isEnabled) return delegate.execute(data)

        val path = data.url.encodedPath
        val requestBody = if (recordings.needsRequestBody(data.method.value, path)) readBody(data.body) else null
        val recorded = recordings.find(data.method.value, data.url.host, path, { data.url.parameters[it] }, requestBody)
            ?: when (unmatchedPolicy) {
                UnmatchedPolicy.PASS_THROUGH -> return delegate.execute(data.withBufferedBody(requestBody))
                UnmatchedPolicy.FAIL_CLOSED -> DemoRecordings.NOT_AVAILABLE_IN_DEMO
            }
        delay(recorded.delayMs)
        return HttpResponseData(
            statusCode = HttpStatusCode.fromValue(recorded.status),
            requestTime = GMTDate(),
            headers = headers {
                recorded.headers.forEach { (name, value) -> append(name, value) }
                set(HttpHeaders.ContentType, recorded.contentType)
                set(DEMO_HEADER, recorded.source.ifEmpty { "fail-closed" })
                if (forceNoStore) set(HttpHeaders.CacheControl, "no-store")
            },
            version = HttpProtocolVersion.HTTP_1_1,
            body = ByteReadChannel(recorded.body),
            callContext = callContext()
        )
    }

    override fun close() {
        super.close()
        delegate.close()
    }

    /**
     * A body read for matching may be a one-shot stream, so pass the buffered bytes on instead of the
     * original content. Without this the backend receives an empty body (test: one-shot stream).
     */
    private fun HttpRequestData.withBufferedBody(buffered: ByteArray?): HttpRequestData {
        if (buffered == null) return this
        return HttpRequestData(
            url = url,
            method = method,
            headers = headers,
            body = ByteArrayContent(buffered, body.contentType, body.status),
            executionContext = executionContext,
            attributes = attributes
        )
    }

    companion object {
        const val DEMO_HEADER = "X-Demo-Recording"

        /** Reads an outgoing body for matching. Write-channel bodies (multipart, streams) are written into memory. */
        suspend fun readBody(content: OutgoingContent): ByteArray? = when (content) {
            is OutgoingContent.ByteArrayContent -> content.bytes()
            is OutgoingContent.NoContent -> null
            is OutgoingContent.ReadChannelContent -> content.readFrom().toByteArray()
            is OutgoingContent.WriteChannelContent -> coroutineScope {
                val channel = ByteChannel()
                launch {
                    content.writeTo(channel)
                    channel.flushAndClose()
                }
                channel.toByteArray()
            }
            is OutgoingContent.ContentWrapper -> readBody(content.delegate())
            is OutgoingContent.ProtocolUpgrade -> null
        }
    }
}
