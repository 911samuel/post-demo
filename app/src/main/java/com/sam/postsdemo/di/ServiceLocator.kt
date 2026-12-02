package com.sam.postsdemo.di

import com.sam.postsdemo.BuildConfig
import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.data.remote.createSpaceflightNewsApi
import com.sam.postsdemo.data.repository.PostRepositoryImpl
import com.sam.postsdemo.domain.repository.PostRepository
import android.content.res.AssetManager
import com.sam.postsdemo.experiments.common.AssetReader
import com.sam.postsdemo.experiments.common.DemoModeSwitch
import com.sam.postsdemo.experiments.common.DemoRecordings
import com.sam.postsdemo.experiments.routingengine.DemoRoutingEngine
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.FileNotFoundException

object ServiceLocator {

    /** GTP-27971 experiment B, wired for a manual run only. Off unless a debug build is launched with `--ez demo true`. */
    val demoMode = DemoModeSwitch(initial = false)

    lateinit var assets: AssetManager

    private val httpClient: HttpClient by lazy {
        val recordings = DemoRecordings(AssetReader { path ->
            try {
                assets.open(path).use { it.readBytes() }
            } catch (_: FileNotFoundException) {
                null
            }
        })
        HttpClientFactory.create(
            engine = DemoRoutingEngine(OkHttp.create(), recordings, demoMode),
            enableLogging = BuildConfig.DEBUG
        )
    }

    // Coil gets its own Ktor client so image bytes are not body-logged (see PostsDemoApp).
    val imageHttpClient: HttpClient by lazy {
        HttpClientFactory.create(engine = OkHttp.create(), enableLogging = false)
    }

    private val api: SpaceflightNewsApi by lazy {
        HttpClientFactory
            .createKtorfit(httpClient, SpaceflightNewsApi.BASE_URL)
            .createSpaceflightNewsApi()
    }

    val postRepository: PostRepository by lazy {
        PostRepositoryImpl(api)
    }
}
