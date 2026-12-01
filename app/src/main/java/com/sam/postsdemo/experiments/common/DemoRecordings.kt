package com.sam.postsdemo.experiments.common

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Bundled recording manifest, `assets/demo/manifest.json`. */
@Serializable
data class DemoManifest(val routes: List<DemoRoute>)

/**
 * One configured demo request.
 * A request matches when the method and path are equal and every configured query parameter has the same value.
 * Extra query parameters on the request are ignored.
 */
@Serializable
data class DemoRoute(
    val method: String = "GET",
    val path: String,
    val query: Map<String, String> = emptyMap(),
    val status: Int = 200,
    val bodyFile: String? = null,
    val contentType: String = "application/json",
    val delayMs: Long = 0
)

class DemoResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val delayMs: Long
)

/** Reads a bundled file. Returns null if it does not exist. Android: AssetManager. JVM tests: the file system. */
fun interface AssetReader {
    fun read(path: String): ByteArray?
}

class DemoRecordingException(message: String) : IllegalStateException(message)

/** Looks up recorded responses. Engine-, plugin- and OkHttp-agnostic: every experiment uses it. */
class DemoRecordings(
    private val assets: AssetReader,
    private val root: String = "demo"
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val routes: List<DemoRoute> by lazy {
        val manifest = assets.read("$root/manifest.json")
            ?: throw DemoRecordingException("Demo manifest $root/manifest.json is missing")
        json.decodeFromString<DemoManifest>(manifest.decodeToString()).routes
    }

    fun find(method: String, path: String, queryValue: (String) -> String?): DemoResponse? {
        val route = routes.firstOrNull { route ->
            route.method.equals(method, ignoreCase = true) &&
                route.path == path &&
                route.query.all { (name, value) -> queryValue(name) == value }
        } ?: return null
        val body = route.bodyFile?.let { file ->
            assets.read("$root/$file")
                ?: throw DemoRecordingException("Demo recording $root/$file is missing")
        } ?: ByteArray(0)
        return DemoResponse(route.status, route.contentType, body, route.delayMs)
    }

    companion object {
        /** Fail-closed answer for requests that are not configured while demo mode is on. */
        val NOT_AVAILABLE_IN_DEMO = DemoResponse(
            status = 503,
            contentType = "application/json",
            body = """{"error":"not available in demo mode"}""".encodeToByteArray(),
            delayMs = 0
        )
    }
}

enum class UnmatchedPolicy {
    /** Unconfigured requests get [DemoRecordings.NOT_AVAILABLE_IN_DEMO] and never reach the network. */
    FAIL_CLOSED,

    /** Unconfigured requests go to the real backend. */
    PASS_THROUGH
}

/** Stand-in for the Employee App feature flag. Read on every request, so it can change at runtime. */
class DemoModeSwitch(initial: Boolean = false) {
    @Volatile
    var isEnabled: Boolean = initial
}
