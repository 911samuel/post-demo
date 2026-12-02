package com.sam.postsdemo.di

import com.sam.postsdemo.BuildConfig
import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.data.remote.createSpaceflightNewsApi
import com.sam.postsdemo.data.repository.PostRepositoryImpl
import com.sam.postsdemo.domain.repository.PostRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp

object ServiceLocator {

    private val httpClient: HttpClient by lazy {
        HttpClientFactory.create(
            engine = OkHttp.create(),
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
