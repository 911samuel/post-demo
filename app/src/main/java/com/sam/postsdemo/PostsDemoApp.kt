package com.sam.postsdemo

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.ktor3.KtorNetworkFetcherFactory
import com.sam.postsdemo.di.ServiceLocator

/** Routes Coil's image requests through the app's Ktor stack. */
class PostsDemoApp : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.assets = assets
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(KtorNetworkFetcherFactory(httpClient = { ServiceLocator.imageHttpClient })) }
            .build()
}
