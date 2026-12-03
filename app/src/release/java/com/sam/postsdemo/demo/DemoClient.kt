package com.sam.postsdemo.demo

import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.experiments.common.AssetReader

/** Release builds: no demo client, no MockEngine and no sample files, so demo mode cannot be turned on. */
object DemoClient {

    @Suppress("UNUSED_PARAMETER")
    fun createApi(assets: AssetReader, enableLogging: Boolean): SpaceflightNewsApi? = null
}
