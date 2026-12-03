package com.sam.postsdemo.ui.posts

import com.sam.postsdemo.domain.model.Post
import com.sam.postsdemo.domain.repository.PostRepository
import com.sam.postsdemo.domain.utils.Resource
import com.sam.postsdemo.experiments.common.DemoModeSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PostsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val post = Post(1, "Title", null, "NASA")

    private class FakeRepository(var result: Resource<List<Post>>) : PostRepository {
        override suspend fun getPosts(): Resource<List<Post>> = result
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `starts loading, then shows posts`() = runTest(dispatcher) {
        val viewModel = PostsViewModel(FakeRepository(Resource.Success(listOf(post))))
        assertTrue(viewModel.uiState.value.isLoading)

        advanceUntilIdle()

        assertEquals(PostsUiState(posts = listOf(post)), viewModel.uiState.value)
    }

    @Test
    fun `error is exposed and can be dismissed`() = runTest(dispatcher) {
        val viewModel = PostsViewModel(FakeRepository(Resource.Error("offline")))
        advanceUntilIdle()
        assertEquals("offline", viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.uiState.value.isLoading)

        viewModel.onErrorShown()

        assertNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `failed refresh keeps existing posts`() = runTest(dispatcher) {
        val repository = FakeRepository(Resource.Success(listOf(post)))
        val viewModel = PostsViewModel(repository)
        advanceUntilIdle()

        repository.result = Resource.Error("offline")
        viewModel.refresh()
        assertTrue(viewModel.uiState.value.isRefreshing)
        advanceUntilIdle()

        assertEquals(listOf(post), viewModel.uiState.value.posts)
        assertEquals("offline", viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.uiState.value.isRefreshing)
    }

    @Test
    fun `without a demo switch the toggle is hidden and setDemoMode does nothing`() = runTest(dispatcher) {
        val viewModel = PostsViewModel(FakeRepository(Resource.Success(listOf(post))))
        advanceUntilIdle()

        viewModel.setDemoMode(true)

        assertFalse(viewModel.uiState.value.showDemoToggle)
        assertFalse(viewModel.uiState.value.isDemoMode)
        assertEquals(listOf(post), viewModel.uiState.value.posts)
    }

    @Test
    fun `initial toggle state follows the switch`() = runTest(dispatcher) {
        val viewModel = PostsViewModel(FakeRepository(Resource.Success(emptyList())), DemoModeSwitch(initial = true))

        assertTrue(viewModel.uiState.value.showDemoToggle)
        assertTrue(viewModel.uiState.value.isDemoMode)
    }

    @Test
    fun `toggling flips the switch, drops old posts and reloads`() = runTest(dispatcher) {
        val demoPost = Post(900001, "[DEMO] Sample", null, "Demo recordings")
        val switch = DemoModeSwitch(initial = false)
        val repository = object : PostRepository {
            var calls = 0
            override suspend fun getPosts(): Resource<List<Post>> {
                calls++
                return Resource.Success(listOf(if (switch.isEnabled) demoPost else post))
            }
        }
        val viewModel = PostsViewModel(repository, switch)
        advanceUntilIdle()
        assertEquals(listOf(post), viewModel.uiState.value.posts)

        viewModel.setDemoMode(true)

        assertTrue(switch.isEnabled)
        assertTrue(viewModel.uiState.value.isDemoMode)
        assertTrue(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.posts.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(demoPost), viewModel.uiState.value.posts)

        viewModel.setDemoMode(false)
        advanceUntilIdle()
        assertFalse(switch.isEnabled)
        assertEquals(listOf(post), viewModel.uiState.value.posts)
        assertEquals(3, repository.calls)
    }

    @Test
    fun `fast toggle - a slow answer from the old mode never overwrites the new mode`() = runTest(dispatcher) {
        val demoPost = Post(900001, "[DEMO] Sample", null, "Demo recordings")
        val switch = DemoModeSwitch(initial = false)
        val repository = object : PostRepository {
            override suspend fun getPosts(): Resource<List<Post>> =
                if (switch.isEnabled) {
                    delay(400)
                    Resource.Success(listOf(demoPost))
                } else {
                    delay(10)
                    Resource.Success(listOf(post))
                }
        }
        val viewModel = PostsViewModel(repository, switch)
        advanceUntilIdle()

        viewModel.setDemoMode(true)
        advanceTimeBy(100)
        viewModel.setDemoMode(false)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isDemoMode)
        assertEquals(listOf(post), viewModel.uiState.value.posts)
    }

    @Test
    fun `setting the same mode again does not reload`() = runTest(dispatcher) {
        var calls = 0
        val repository = object : PostRepository {
            override suspend fun getPosts(): Resource<List<Post>> {
                calls++
                return Resource.Success(listOf(post))
            }
        }
        val viewModel = PostsViewModel(repository, DemoModeSwitch(initial = true))
        advanceUntilIdle()

        viewModel.setDemoMode(true)
        advanceUntilIdle()

        assertEquals(1, calls)
    }
}
