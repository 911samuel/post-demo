package com.sam.postsdemo.demo

import com.sam.postsdemo.data.dto.ArticlesResponseDto
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.di.ServiceLocator
import com.sam.postsdemo.experiments.common.DemoModeSwitch
import io.ktor.client.engine.okhttp.OkHttpEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two separate clients: the switch picks one per call; the live client contains no demo code. */
class DemoSwitchingApiTest {

    private class CountingApi : SpaceflightNewsApi {
        var calls = 0
        override suspend fun getArticles(limit: Int, ordering: String): ArticlesResponseDto {
            calls++
            return ArticlesResponseDto(count = 0, next = null, previous = null, results = emptyList())
        }
    }

    private val live = CountingApi()
    private val demo = CountingApi()

    @Test
    fun `demo off uses only the live client`() = runBlocking {
        DemoSwitchingApi(live, demo, DemoModeSwitch(false)).getArticles()

        assertEquals(1, live.calls)
        assertEquals(0, demo.calls)
    }

    @Test
    fun `demo on uses only the demo client`() = runBlocking {
        DemoSwitchingApi(live, demo, DemoModeSwitch(true)).getArticles()

        assertEquals(0, live.calls)
        assertEquals(1, demo.calls)
    }

    @Test
    fun `the switch is read on every call, so no restart is needed`() = runBlocking {
        val switch = DemoModeSwitch(false)
        val api = DemoSwitchingApi(live, demo, switch)

        api.getArticles()
        switch.isEnabled = true
        api.getArticles()
        switch.isEnabled = false
        api.getArticles()

        assertEquals(2, live.calls)
        assertEquals(1, demo.calls)
    }

    @Test
    fun `without a demo client (release) demo on still uses live`() = runBlocking {
        DemoSwitchingApi(live, demo = null, demoMode = DemoModeSwitch(true)).getArticles()

        assertEquals(1, live.calls)
    }

    @Test
    fun `the app's live client is plain OkHttp with no demo code`() {
        assertTrue(ServiceLocator.liveHttpClient.engine is OkHttpEngine)
    }
}
