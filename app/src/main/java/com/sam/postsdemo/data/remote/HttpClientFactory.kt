package com.sam.postsdemo.data.remote

import de.jensklingenberg.ktorfit.Ktorfit
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.ANDROID
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

/**
 * Builds the app's Ktor stack.
 *
 * The engine is a parameter so production code passes OkHttp and tests pass Ktor's MockEngine.
 * This mirrors `CoreModule.createKtorfit` in the Employee App.
 */
object HttpClientFactory {

    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun create(
        engine: HttpClientEngine,
        enableLogging: Boolean,
        configure: HttpClientConfig<*>.() -> Unit = {}
    ): HttpClient =
        HttpClient(engine) {
            // Non-2xx responses throw ResponseException; the repository maps it to a server error.
            expectSuccess = true
            install(ContentNegotiation) { json(json) }
            if (enableLogging) {
                install(Logging) {
                    // Logger.DEFAULT prints nothing to logcat on Android; ANDROID uses android.util.Log.
                    logger = Logger.ANDROID
                    level = LogLevel.BODY
                }
            }
            configure()
        }

    fun createKtorfit(httpClient: HttpClient, baseUrl: String): Ktorfit =
        Ktorfit.Builder()
            .baseUrl(baseUrl)
            .httpClient(httpClient)
            .build()
}
