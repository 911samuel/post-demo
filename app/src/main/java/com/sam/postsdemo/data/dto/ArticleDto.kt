package com.sam.postsdemo.data.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ArticleDto(
    @SerialName("id")
    val id: Int,

    @SerialName("title")
    val title: String,

    @SerialName("image_url")
    val imageUrl: String? = null,

    @SerialName("news_site")
    val newsSite: String? = null,

    @SerialName("summary")
    val summary: String? = null,

    @SerialName("published_at")
    val publishedAt: String? = null
)
