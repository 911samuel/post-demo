package com.sam.postsdemo.experiments.routingengine

import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.UnmatchedPolicy
import com.sam.postsdemo.experiments.common.inMemoryAssets
import com.sam.postsdemo.experiments.common.liveArticlesResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Gap 1: write requests, request bodies and uploads through experiment B. */
class DemoRoutingEngineBodiesTest {

    private val manifest = """
        {"routes":[
          {"method":"POST","path":"/v4/reports/","requestBody":{"title":"Flu","days":3,"tags":["a","b"]},
           "status":201,"bodyFile":"created.json"},
          {"method":"POST","path":"/v4/reports/","requestBody":{"title":"Too long","days":99},
           "status":422,"bodyFile":"invalid.json"},
          {"method":"PUT","path":"/v4/reports/7/","bodyFile":"updated.json"},
          {"method":"DELETE","path":"/v4/reports/7/","status":204},
          {"method":"POST","path":"/v4/uploads/","requestBodyContains":"filename=\"report.pdf\"",
           "status":201,"bodyFile":"uploaded.json"},
          {"method":"POST","path":"/v4/blobs/","status":201,"bodyFile":"uploaded.json"}
        ]}
    """.trimIndent()

    private val recordings = DemoRecordings(
        inMemoryAssets(
            mapOf(
                "demo/manifest.json" to manifest,
                "demo/created.json" to """{"id":7,"status":"created"}""",
                "demo/invalid.json" to """{"error":"days out of range"}""",
                "demo/updated.json" to """{"id":7,"status":"updated"}""",
                "demo/uploaded.json" to """{"fileId":"demo-file-1"}"""
            )
        )
    )

    private fun engine(demo: Boolean, policy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED) =
        DemoRoutingEngine(OkHttp.create(), recordings, DemoModeSwitch(demo), policy)

    private fun client(demo: Boolean, policy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED): HttpClient =
        HttpClientFactory.create(engine(demo, policy), enableLogging = false)

    private fun api(live: LiveBackend, demo: Boolean, policy: UnmatchedPolicy = UnmatchedPolicy.FAIL_CLOSED) =
        HttpClientFactory.createKtorfit(client(demo, policy), live.baseUrl).createDemoWriteApi()

    private val pdfBytes = ByteArray(64 * 1024) { (it % 251).toByte() }

    private fun multipart(fileName: String) = MultiPartFormDataContent(
        formData {
            append("description", "quarterly report")
            append(
                "file",
                pdfBytes,
                Headers.build {
                    append(HttpHeaders.ContentType, "application/pdf")
                    append(HttpHeaders.ContentDisposition, "filename=\"$fileName\"")
                }
            )
        }
    )

    @Test
    fun `POST JSON body selects the recording by semantic JSON equality`() = runBlocking {
        LiveBackend().use { live ->
            // Ktorfit serializes the DTO with its own key order; the manifest's order differs on purpose.
            val created = api(live, demo = true).createReport(ReportDto(title = "Flu", days = 3, tags = listOf("a", "b")))

            assertEquals(ReportCreatedDto(7, "created"), created)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `a different request body selects a different recording - recorded 422`() = runBlocking {
        LiveBackend().use { live ->
            val e = runCatching { api(live, demo = true).createReport(ReportDto("Too long", 99)) }.exceptionOrNull()

            assertEquals(422, (e as ClientRequestException).response.status.value)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `a body that matches no recording fails closed`() = runBlocking {
        LiveBackend().use { live ->
            val e = runCatching { api(live, demo = true).createReport(ReportDto("Other", 1)) }.exceptionOrNull()

            assertEquals(503, (e as io.ktor.client.plugins.ServerResponseException).response.status.value)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `PUT with a path parameter and DELETE 204 are served from recordings`() = runBlocking {
        LiveBackend().use { live ->
            val api = api(live, demo = true)

            assertEquals(ReportCreatedDto(7, "updated"), api.updateReport(7, ReportDto("Flu", 4)))
            val deleted = api.deleteReport(7)

            assertEquals(204, deleted.status.value)
            assertEquals("DELETE /v4/reports/7/", deleted.headers[DemoRoutingEngine.DEMO_HEADER])
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `multipart upload is matched on its file name and never reaches the backend`() = runBlocking {
        LiveBackend().use { live ->
            val uploaded = api(live, demo = true).upload(multipart("report.pdf"))

            assertEquals(UploadDto("demo-file-1"), uploaded)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `pass-through re-sends a multipart body intact after it was read for matching`() = runBlocking {
        val live = LiveBackend(listOf(liveArticlesResponse().setBody("""{"fileId":"live-file"}""")))
        live.use {
            // Same path as a body-matching route, different file name: body is read, no match, then delegated.
            val uploaded = api(live, demo = true, policy = UnmatchedPolicy.PASS_THROUGH).upload(multipart("other.pdf"))

            assertEquals(UploadDto("live-file"), uploaded)
            val received = live.takeRequest().body.readByteArray()
            assertEquals(true, received.decodeToString(throwOnInvalidSequence = false).contains("filename=\"other.pdf\""))
            assertEquals(true, received.size > pdfBytes.size)
        }
    }

    /** A streamed body that can be written once, like a file stream from a content resolver. */
    private class OneShotStream(private val bytes: ByteArray) : OutgoingContent.WriteChannelContent() {
        var writes = 0
        override val contentType = ContentType.Application.OctetStream
        override suspend fun writeTo(channel: ByteWriteChannel) {
            writes++
            if (writes == 1) channel.writeFully(bytes)
        }
    }

    @Test
    fun `body is not read when no route for the method and path matches on bodies`() = runBlocking {
        LiveBackend().use { live ->
            val stream = OneShotStream(pdfBytes)

            val response = client(demo = true).post("${live.baseUrl}v4/blobs/") { setBody(stream) }

            assertEquals(201, response.status.value)
            assertEquals(0, stream.writes)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `pass-through after reading a one-shot stream forwards the buffered body intact`() = runBlocking {
        LiveBackend().use { live ->
            val stream = OneShotStream(pdfBytes)

            client(demo = true, policy = UnmatchedPolicy.PASS_THROUGH)
                .post("${live.baseUrl}v4/uploads/") { setBody(stream) }

            // Before the fix the delegate called writeTo a second time and the backend got 0 bytes.
            assertEquals(1, stream.writes)
            assertArrayEquals(pdfBytes, live.takeRequest().body.readByteArray())
        }
    }

    @Test
    fun `demo off - write requests and uploads go to the backend unchanged`() = runBlocking {
        val live = LiveBackend(listOf(liveArticlesResponse().setBody("""{"fileId":"live-file"}""")))
        live.use {
            assertEquals(UploadDto("live-file"), api(live, demo = false).upload(multipart("report.pdf")))
            assertEquals(1, live.requestCount)
        }
    }
}
