package com.sam.postsdemo.experiments.routingengine

import com.sam.postsdemo.experiments.common.AssetReader
import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.common.LiveBackend
import com.sam.postsdemo.experiments.common.bundledAssets
import com.sam.postsdemo.experiments.common.demoApi
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Proves the benefits the research claims for option B that the other B tests do not cover:
 * the fake delay, no per-request state, multiplatform-only code, and samples kept out of release builds.
 */
class DemoRoutingEngineBenefitsTest {

    private fun engine(assets: AssetReader, demo: DemoModeSwitch) =
        DemoRoutingEngine(delegate = OkHttp.create(), recordings = DemoRecordings(assets), demoMode = demo)

    /** The bundled manifest with its 400 ms delay removed, so many calls stay fast. */
    private val noDelayAssets = AssetReader { path ->
        val bytes = bundledAssets.read(path)
        if (path.endsWith("manifest.json")) {
            bytes?.decodeToString()?.replace(Regex("\"delayMs\":\\s*\\d+"), "\"delayMs\": 0")?.encodeToByteArray()
        } else {
            bytes
        }
    }

    @Test
    fun `the manifest delay is applied so loading screens are visible`() = runBlocking {
        LiveBackend().use { live ->
            val api = demoApi(engine(bundledAssets, DemoModeSwitch(true)), live.baseUrl)

            val startedAt = System.nanoTime()
            api.getArticles()
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000

            assertTrue("expected at least 400 ms, took $elapsedMs ms", elapsedMs >= 400)
            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `no memory growth - the engine keeps no per-request state over 200 calls`() = runBlocking {
        val storesRequests = DemoRoutingEngine::class.java.declaredFields.filter { field ->
            Collection::class.java.isAssignableFrom(field.type) ||
                Map::class.java.isAssignableFrom(field.type) ||
                field.type.isArray
        }
        assertTrue("fields that could hold request history: $storesRequests", storesRequests.isEmpty())

        LiveBackend().use { live ->
            val api = demoApi(engine(noDelayAssets, DemoModeSwitch(true)), live.baseUrl)

            repeat(200) { assertEquals(3, api.getArticles().results.size) }

            assertEquals(0, live.requestCount)
        }
    }

    @Test
    fun `engine and recordings use only multiplatform APIs, so they can move to shared KMP code`() {
        val allowed = listOf("io.ktor.", "kotlinx.", "kotlin.", "com.sam.postsdemo.experiments.common.")
        listOf(
            "src/main/java/com/sam/postsdemo/experiments/routingengine/DemoRoutingEngine.kt",
            "src/main/java/com/sam/postsdemo/experiments/common/DemoRecordings.kt"
        ).forEach { path ->
            val source = File(path).readText()
            val imports = source.lines().filter { it.startsWith("import ") }.map { it.removePrefix("import ").trim() }
            val platformImports = imports.filterNot { import -> allowed.any { import.startsWith(it) } }

            assertTrue("$path imports platform APIs: $platformImports", platformImports.isEmpty())
            assertFalse("$path uses a fully qualified java. API", Regex("""\bjava\.""").containsMatchIn(source))
            assertFalse("$path uses a fully qualified android. API", Regex("""\bandroid\.""").containsMatchIn(source))
            if ("@Volatile" in source) {
                // Without this import Kotlin/JVM resolves @Volatile to the JVM-only kotlin.jvm.Volatile.
                assertTrue("$path must use kotlin.concurrent.Volatile", "kotlin.concurrent.Volatile" in imports)
            }
        }
    }

    @Test
    fun `sample answers live only in the debug source set, so release builds ship none`() {
        assertTrue(File("src/debug/assets/demo/manifest.json").isFile)
        assertFalse(File("src/main/assets/demo").exists())
        assertFalse(File("src/release/assets/demo").exists())
    }
}
