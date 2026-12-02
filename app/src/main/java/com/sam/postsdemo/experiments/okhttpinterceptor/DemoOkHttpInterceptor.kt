package com.sam.postsdemo.experiments.okhttpinterceptor

import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.UnmatchedPolicy
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Experiment D: an OkHttp application interceptor that short-circuits demo routes.
 *
 * It is added through the Ktor OkHttp engine config (`engine { addInterceptor(...) }`).
 * Public API only, but tied to the OkHttp engine, so not usable from KMP common code.
 */
class DemoOkHttpInterceptor(
    private val recordings: DemoRecordings,
    private val demoMode: DemoModeSwitch,
    private val unmatchedPolicy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!demoMode.isEnabled) return chain.proceed(request)

        val recorded = recordings.find(request.method, request.url.encodedPath) { request.url.queryParameter(it) }
            ?: when (unmatchedPolicy) {
                UnmatchedPolicy.PASS_THROUGH -> return chain.proceed(request)
                UnmatchedPolicy.FAIL_CLOSED -> DemoRecordings.NOT_AVAILABLE_IN_DEMO
            }
        if (recorded.delayMs > 0) Thread.sleep(recorded.delayMs)
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(recorded.status)
            .message("Demo")
            .header("Content-Type", recorded.contentType)
            .body(recorded.body.toResponseBody(recorded.contentType.toMediaType()))
            .build()
    }
}
