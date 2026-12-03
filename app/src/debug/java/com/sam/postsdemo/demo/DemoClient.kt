package com.sam.postsdemo.demo

import com.sam.postsdemo.data.remote.HttpClientFactory
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.data.remote.createSpaceflightNewsApi
import com.sam.postsdemo.experiments.common.AssetReader
import com.sam.postsdemo.experiments.common.DemoRecordings

/** Debug builds: builds the separate demo client. It has no login, signing or encryption steps to skip. */
object DemoClient {

    fun createApi(assets: AssetReader, enableLogging: Boolean): SpaceflightNewsApi? {
        val httpClient = HttpClientFactory.create(DemoEngine.create(DemoRecordings(assets)), enableLogging)
        return HttpClientFactory.createKtorfit(httpClient, SpaceflightNewsApi.BASE_URL).createSpaceflightNewsApi()
    }
}
