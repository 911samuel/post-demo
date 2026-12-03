package com.sam.postsdemo.demo

import com.sam.postsdemo.data.dto.ArticlesResponseDto
import com.sam.postsdemo.data.remote.SpaceflightNewsApi
import com.sam.postsdemo.experiments.common.DemoModeSwitch

/**
 * Picks the demo or the live API on each call, so demo mode can be switched without a restart.
 * The two HttpClients stay fully separate: the live client contains no demo code.
 * Without a demo client (release builds) it always uses the live API.
 */
class DemoSwitchingApi(
    private val live: SpaceflightNewsApi,
    private val demo: SpaceflightNewsApi?,
    private val demoMode: DemoModeSwitch
) : SpaceflightNewsApi {

    private val current: SpaceflightNewsApi
        get() = if (demo != null && demoMode.isEnabled) demo else live

    override suspend fun getArticles(limit: Int, ordering: String): ArticlesResponseDto =
        current.getArticles(limit, ordering)
}
