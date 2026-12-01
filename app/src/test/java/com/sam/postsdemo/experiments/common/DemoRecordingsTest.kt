package com.sam.postsdemo.experiments.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoRecordingsTest {

    private val manifest = """
        {"routes":[
          {"method":"GET","path":"/v4/articles/","query":{"ordering":"-published_at"},"bodyFile":"ok.json"},
          {"method":"GET","path":"/v4/broken/","status":500,"bodyFile":"error.json"},
          {"method":"DELETE","path":"/v4/articles/1/","status":204},
          {"method":"GET","path":"/v4/missing/","bodyFile":"nope.json"}
        ]}
    """.trimIndent()

    private val recordings = DemoRecordings(
        inMemoryAssets(
            mapOf(
                "demo/manifest.json" to manifest,
                "demo/ok.json" to """{"ok":true}""",
                "demo/error.json" to """{"error":"boom"}"""
            )
        )
    )

    private fun query(vararg pairs: Pair<String, String>): (String) -> String? = mapOf(*pairs)::get

    @Test
    fun `matches method, path and configured query, ignoring extra query params`() {
        val response = recordings.find("GET", "/v4/articles/", query("ordering" to "-published_at", "limit" to "20"))

        assertEquals(200, response!!.status)
        assertEquals("""{"ok":true}""", response.body.decodeToString())
    }

    @Test
    fun `different query value, method or path does not match`() {
        assertNull(recordings.find("GET", "/v4/articles/", query("ordering" to "title")))
        assertNull(recordings.find("GET", "/v4/articles/", query()))
        assertNull(recordings.find("POST", "/v4/articles/", query("ordering" to "-published_at")))
        assertNull(recordings.find("GET", "/v4/other/", query()))
    }

    @Test
    fun `error status and bodiless routes are served as recorded`() {
        val error = recordings.find("GET", "/v4/broken/", query())!!
        assertEquals(500, error.status)
        assertEquals("""{"error":"boom"}""", error.body.decodeToString())

        val noContent = recordings.find("DELETE", "/v4/articles/1/", query())!!
        assertEquals(204, noContent.status)
        assertEquals(0, noContent.body.size)
    }

    @Test
    fun `missing recording file fails loudly`() {
        val e = assertThrows(DemoRecordingException::class.java) {
            recordings.find("GET", "/v4/missing/", query())
        }
        assertTrue(e.message!!.contains("demo/nope.json"))
    }

    @Test
    fun `missing manifest fails loudly`() {
        assertThrows(DemoRecordingException::class.java) {
            DemoRecordings(inMemoryAssets(emptyMap())).find("GET", "/", query())
        }
    }

    @Test
    fun `bundled manifest and recording parse`() {
        val response = DemoRecordings(bundledAssets)
            .find("GET", "/v4/articles/", query("ordering" to "-published_at", "limit" to "20"))!!
        assertTrue(response.body.decodeToString().contains("[DEMO]"))
    }
}
