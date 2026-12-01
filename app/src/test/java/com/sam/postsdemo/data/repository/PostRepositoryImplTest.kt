package com.sam.postsdemo.data.repository

import com.sam.postsdemo.domain.model.Post
import com.sam.postsdemo.domain.utils.Resource
import com.sam.postsdemo.testutil.KtorfitTestBackend
import com.sam.postsdemo.testutil.TWO_ARTICLES_JSON
import com.sam.postsdemo.testutil.jsonResponse
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PostRepositoryImplTest {

    @Test
    fun `success maps DTOs to posts and ignores unknown fields`() = runTest {
        val backend = KtorfitTestBackend { jsonResponse(TWO_ARTICLES_JSON) }

        val result = PostRepositoryImpl(backend.api).getPosts()

        assertEquals(
            Resource.Success(
                listOf(
                    Post(1, "First", "https://img/1.jpg", "NASA"),
                    Post(2, "Second", null, "Unknown source")
                )
            ),
            result
        )
    }

    @Test
    fun `request uses the expected method, URL and query`() = runTest {
        val backend = KtorfitTestBackend { jsonResponse(TWO_ARTICLES_JSON) }

        PostRepositoryImpl(backend.api).getPosts()

        val request = backend.engine.requestHistory.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("api.spaceflightnewsapi.net", request.url.host)
        assertEquals("/v4/articles/", request.url.encodedPath)
        assertEquals("20", request.url.parameters["limit"])
        assertEquals("-published_at", request.url.parameters["ordering"])
    }

    @Test
    fun `empty result list is a success with no posts`() = runTest {
        val backend = KtorfitTestBackend {
            jsonResponse("""{"count":0,"next":null,"previous":null,"results":[]}""")
        }

        assertEquals(Resource.Success(emptyList<Post>()), PostRepositoryImpl(backend.api).getPosts())
    }

    @Test
    fun `server error maps to the server error message with status code`() = runTest {
        val backend = KtorfitTestBackend {
            jsonResponse("""{"detail":"boom"}""", HttpStatusCode.InternalServerError)
        }

        assertEquals(
            Resource.Error("Server error (500). Please try again later."),
            PostRepositoryImpl(backend.api).getPosts()
        )
    }

    @Test
    fun `client error 404 also maps to the server error message`() = runTest {
        val backend = KtorfitTestBackend { jsonResponse("{}", HttpStatusCode.NotFound) }

        assertEquals(
            Resource.Error("Server error (404). Please try again later."),
            PostRepositoryImpl(backend.api).getPosts()
        )
    }

    @Test
    fun `network failure maps to the no-connection message`() = runTest {
        val backend = KtorfitTestBackend { throw IOException("offline") }

        assertEquals(
            Resource.Error("No internet connection. Check your network and try again."),
            PostRepositoryImpl(backend.api).getPosts()
        )
    }

    @Test
    fun `malformed JSON is an error, not a crash`() = runTest {
        val backend = KtorfitTestBackend { jsonResponse("{not json") }

        val result = PostRepositoryImpl(backend.api).getPosts()

        assertTrue(result is Resource.Error)
    }
}
