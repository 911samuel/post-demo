package com.sam.postsdemo.demo

import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.experiments.common.AssetReader
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.FakeTokenStore
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.bundledAssets
import com.sam.postsdemo.experiments.common.demoApi
import com.sam.postsdemo.experiments.common.fakeAuthPlugin
import com.sam.postsdemo.experiments.common.inMemoryAssets
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.ServerResponseException
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The chosen approach: a separate demo client on MockEngine, answering only from recordings. */
class DemoEngineTest {

    private val recordings = DemoRecordings(bundledAssets)

    /** The bundled manifest without its 400 ms delay, so loops stay fast. */
    private val noDelayAssets = AssetReader { path ->
        val bytes = bundledAssets.read(path)
        if (path.endsWith("manifest.json")) {
            bytes?.decodeToString()?.replace(Regex("\"delayMs\":\\s*\\d+"), "\"delayMs\": 0")?.encodeToByteArray()
        } else {
            bytes
        }
    }

    @Test
    fun `AC1 - configured request returns its bundled recording through Ktorfit`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(DemoEngine.create(recordings), live.baseUrl)

            val result = api.getArticles()

            assertEquals(3, result.results.size)
            assertTrue(result.results.all { it.title.startsWith("[DEMO]") })
        }
    }

    @Test
    fun `AC2 - nothing reaches the backend and unconfigured requests fail closed with 503`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(DemoEngine.create(recordings), live.baseUrl)

            api.getArticles()
            val unconfigured = assertThrows(ServerResponseException::class.java) {
                runBlocking { api.getArticles(ordering = "title") }
            }

            assertEquals(503, unconfigured.response.status.value)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `the manifest delay is applied so loading screens are visible`() = runBlocking {
        val api = demoApi(DemoEngine.create(recordings), "https://api.spaceflightnewsapi.net/")

        val startedAt = System.nanoTime()
        api.getArticles()
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

        assertTrue("expected at least 400 ms, took $elapsedMs ms", elapsedMs >= 400)
    }

    @Test
    fun `answers carry the demo marker header and are never cached`() = runBlocking {
        val client = HttpClientFactory.create(DemoEngine.create(DemoRecordings(noDelayAssets)), enableLogging = false)

        val answer = client.get("https://api.spaceflightnewsapi.net/v4/articles/?ordering=-published_at")
        val blocked = assertThrows(ServerResponseException::class.java) {
            runBlocking { client.get("https://api.spaceflightnewsapi.net/v4/unknown/") }
        }.response

        assertEquals("responses/articles_latest.json", answer.headers[DemoEngine.DEMO_HEADER])
        assertEquals("no-store", answer.headers[HttpHeaders.CacheControl])
        assertEquals("fail-closed", blocked.headers[DemoEngine.DEMO_HEADER])
    }

    @Test
    fun `POST bodies pick the recording by content - an unknown body is blocked`() = runBlocking {
        val writeRecordings = DemoRecordings(
            inMemoryAssets(
                mapOf(
                    "demo/manifest.json" to """
                        {"routes":[
                          {"method":"POST","path":"/v4/reports/","requestBody":{"title":"Flu","days":3},
                           "status":201,"bodyFile":"created.json"},
                          {"method":"POST","path":"/v4/reports/","requestBody":{"title":"Too long","days":99},
                           "status":422,"bodyFile":"invalid.json"}
                        ]}
                    """.trimIndent(),
                    "demo/created.json" to """{"id":7,"status":"created"}""",
                    "demo/invalid.json" to """{"error":"days out of range"}"""
                )
            )
        )
        val client = HttpClientFactory.create(DemoEngine.create(writeRecordings), enableLogging = false)
        suspend fun post(body: String) = client.post("https://example.test/v4/reports/") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }

        val created = post("""{"days":3,"title":"Flu"}""")
        val invalid = assertThrows(ClientRequestException::class.java) {
            runBlocking { post("""{"title":"Too long","days":99}""") }
        }
        val unknown = assertThrows(ServerResponseException::class.java) {
            runBlocking { post("""{"title":"Other","days":1}""") }
        }

        assertEquals(201, created.status.value)
        assertEquals(422, invalid.response.status.value)
        assertEquals(503, unknown.response.status.value)
    }

    @Test
    fun `the demo client needs no login - it simply has no auth plugin`() = runBlocking {
        LiveBackend().use { live ->
            val withAuth = demoApi(DemoEngine.create(recordings), live.baseUrl) {
                install(fakeAuthPlugin(FakeTokenStore(token = null)))
            }
            val e = assertThrows(IllegalStateException::class.java) { runBlocking { withAuth.getArticles() } }
            assertEquals("no access token", e.message)

            val demoClientAsBuilt = demoApi(DemoEngine.create(recordings), live.baseUrl)
            assertEquals(3, demoClientAsBuilt.getArticles().results.size)
        }
    }

    @Test
    fun `known limit - MockEngine keeps every request and response in memory`() = runBlocking {
        val engine = DemoEngine.create(DemoRecordings(noDelayAssets))
        LiveBackend().use { live ->
            val api = demoApi(engine, live.baseUrl)
            repeat(200) { api.getArticles() }
        }

        assertEquals(200, engine.requestHistory.size)
        assertEquals(200, engine.responseHistory.size)
    }

    @Test
    fun `the demo engine uses only multiplatform APIs, so it can move to shared KMP code`() {
        val allowed = listOf("io.ktor.", "kotlinx.", "kotlin.", "com.sam.postsdemo.experiments.common.")
        val source = java.io.File("src/debug/java/com/sam/postsdemo/demo/DemoEngine.kt").readText()
        val platformImports = source.lines()
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }
            .filterNot { import -> allowed.any { import.startsWith(it) } }

        assertTrue("DemoEngine imports platform APIs: $platformImports", platformImports.isEmpty())
    }

    @Test
    fun `the debug build provides a demo client`() {
        assertNotNull(DemoClient.createApi(bundledAssets, enableLogging = false))
    }
}
