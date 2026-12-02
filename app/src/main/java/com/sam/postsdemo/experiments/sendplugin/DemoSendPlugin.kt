package com.sam.postsdemo.experiments.sendplugin

import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.UnmatchedPolicy
import io.ktor.client.call.HttpClientCall
import io.ktor.client.plugins.api.Send
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

class DemoSendPluginConfig {
    lateinit var recordings: DemoRecordings
    var demoMode: DemoModeSwitch = DemoModeSwitch()
    var unmatchedPolicy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED
}

/**
 * Experiment C: a client plugin that returns a synthetic call from the Send hook instead of calling the engine.
 *
 * Building an HttpClientCall from request and response data uses the `@InternalAPI` constructor.
 * There is no public way to do it.
 */
@OptIn(InternalAPI::class)
val DemoSendPlugin = createClientPlugin("DemoSendPlugin", ::DemoSendPluginConfig) {
    val recordings = pluginConfig.recordings
    val demoMode = pluginConfig.demoMode
    val unmatchedPolicy = pluginConfig.unmatchedPolicy

    on(Send) { request ->
        if (!demoMode.isEnabled) return@on proceed(request)

        val recorded = recordings.find(request.method.value, request.url.build().encodedPath) {
            request.url.parameters[it]
        } ?: when (unmatchedPolicy) {
            UnmatchedPolicy.PASS_THROUGH -> return@on proceed(request)
            UnmatchedPolicy.FAIL_CLOSED -> DemoRecordings.NOT_AVAILABLE_IN_DEMO
        }
        delay(recorded.delayMs)
        val requestData = request.build()
        val responseData = HttpResponseData(
            statusCode = HttpStatusCode.fromValue(recorded.status),
            requestTime = GMTDate(),
            headers = headersOf(HttpHeaders.ContentType, recorded.contentType),
            version = HttpProtocolVersion.HTTP_1_1,
            body = ByteReadChannel(recorded.body),
            callContext = Job(requestData.executionContext)
        )
        HttpClientCall(client, requestData, responseData)
    }
}
