package com.sam.postsdemo.ui.posts

import com.sam.postsdemo.domain.model.Post
import com.sam.postsdemo.domain.repository.PostRepository
import com.sam.postsdemo.domain.utils.Resource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
}
