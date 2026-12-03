package com.sam.postsdemo.experiments.common

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.concurrent.Volatile

/** Bundled recording manifest, `assets/demo/manifest.json`. */
@Serializable
data class DemoManifest(val routes: List<DemoRoute>)

/**
 * One configured demo request.
 * A request matches when the method and path are equal, every configured query parameter has the same value,
 * and, if set, the host and request body match. Extra query parameters on the request are ignored.
 * Routes are tried in order; the first match wins.
 */
@Serializable
data class DemoRoute(
    val method: String = "GET",
    /** Matches any host when null. */
    val host: String? = null,
    val path: String,
    val query: Map<String, String> = emptyMap(),
    /** JSON request body, compared semantically (key order and whitespace do not matter). */
    val requestBody: JsonElement? = null,
    /** Substring the raw request body must contain (e.g. a multipart file name). */
    val requestBodyContains: String? = null,
    val status: Int = 200,
    val bodyFile: String? = null,
    val contentType: String = "application/json",
    /** Extra recorded response headers (e.g. Location, Cache-Control). */
    val headers: Map<String, String> = emptyMap(),
    val delayMs: Long = 0
) {
    val matchesOnBody: Boolean get() = requestBody != null || requestBodyContains != null
}

class DemoResponse(
    val status: Int,
    val contentType: String,
    val body: ByteArray,
    val delayMs: Long,
    val headers: Map<String, String> = emptyMap(),
    /** Manifest file the answer came from, for the marker header. */
    val source: String = ""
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

    fun find(method: String, path: String, queryValue: (String) -> String?): DemoResponse? =
        find(method, host = null, path, queryValue, requestBody = null)

    /**
     * True if any route for this method and path matches on the request body.
     * Callers read the body only then, so large uploads are not buffered for nothing.
     */
    fun needsRequestBody(method: String, path: String): Boolean =
        routes.any { it.method.equals(method, ignoreCase = true) && it.path == path && it.matchesOnBody }

    fun find(
        method: String,
        host: String?,
        path: String,
        queryValue: (String) -> String?,
        requestBody: ByteArray?
    ): DemoResponse? {
        val route = routes.firstOrNull { route ->
            route.method.equals(method, ignoreCase = true) &&
                (route.host == null || route.host.equals(host, ignoreCase = true)) &&
                route.path == path &&
                route.query.all { (name, value) -> queryValue(name) == value } &&
                bodyMatches(route, requestBody)
        } ?: return null
        val body = route.bodyFile?.let { file ->
            assets.read("$root/$file")
                ?: throw DemoRecordingException("Demo recording $root/$file is missing")
        } ?: ByteArray(0)
        return DemoResponse(
            status = route.status,
            contentType = route.contentType,
            body = body,
            delayMs = route.delayMs,
            headers = route.headers,
            source = route.bodyFile ?: "${route.method} ${route.path}"
        )
    }

    private fun bodyMatches(route: DemoRoute, requestBody: ByteArray?): Boolean {
        if (!route.matchesOnBody) return true
        val text = requestBody?.decodeToString() ?: return false
        if (route.requestBodyContains != null && !text.contains(route.requestBodyContains)) return false
        if (route.requestBody != null) {
            val actual = try {
                json.parseToJsonElement(text)
            } catch (_: SerializationException) {
                return false
            }
            if (actual != route.requestBody) return false
        }
        return true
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
