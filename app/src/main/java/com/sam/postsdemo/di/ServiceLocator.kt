package com.sam.postsdemo.di

import android.content.res.AssetManager
import com.sam.postsdemo.BuildConfig
import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.data.remote.createSpaceflightNewsApi
import com.sam.postsdemo.data.repository.PostRepositoryImpl
import com.sam.postsdemo.demo.DemoClient
import com.sam.postsdemo.demo.DemoSwitchingApi
import com.sam.postsdemo.domain.repository.PostRepository
import com.sam.postsdemo.experiments.common.AssetReader
import com.sam.postsdemo.experiments.common.DemoModeSwitch
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.FileNotFoundException

object ServiceLocator {

    /** GTP-27971 demo switch. Launch a debug build with `--ez demo true` or use the on-screen toggle. */
    val demoMode = DemoModeSwitch(initial = false)

    lateinit var assets: AssetManager

    /** The live client: plain OkHttp, no demo code. Identical with demo mode on or off. */
    internal val liveHttpClient: HttpClient by lazy {
        HttpClientFactory.create(engine = OkHttp.create(), enableLogging = BuildConfig.DEBUG)
    }

    // Coil gets its own Ktor client so image bytes are not body-logged (see PostsDemoApp).
    val imageHttpClient: HttpClient by lazy {
        HttpClientFactory.create(engine = OkHttp.create(), enableLogging = false)
    }

    private val liveApi: SpaceflightNewsApi by lazy {
        HttpClientFactory
            .createKtorfit(liveHttpClient, SpaceflightNewsApi.BASE_URL)
            .createSpaceflightNewsApi()
    }

    /** The separate demo client. Null in release builds, which have no demo client at all. */
    private val demoApi: SpaceflightNewsApi? by lazy {
        DemoClient.createApi(
            assets = AssetReader { path ->
                try {
                    assets.open(path).use { it.readBytes() }
                } catch (_: FileNotFoundException) {
                    null
                }
            },
            enableLogging = BuildConfig.DEBUG
        )
    }

    /** True only in builds that contain the demo client (debug). */
    val isDemoAvailable: Boolean get() = demoApi != null

    val postRepository: PostRepository by lazy {
        PostRepositoryImpl(DemoSwitchingApi(live = liveApi, demo = demoApi, demoMode = demoMode))
    }
}
