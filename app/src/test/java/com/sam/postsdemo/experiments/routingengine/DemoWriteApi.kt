package com.sam.postsdemo.experiments.routingengine

import de.jensklingenberg.ktorfit.http.Body
import de.jensklingenberg.ktorfit.http.DELETE
import de.jensklingenberg.ktorfit.http.Headers
import de.jensklingenberg.ktorfit.http.POST
import de.jensklingenberg.ktorfit.http.PUT
import de.jensklingenberg.ktorfit.http.Path
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.statement.HttpResponse
import kotlinx.serialization.Serializable

/** Test-only API with write operations, shaped like the Employee App's Ktorfit APIs (e.g. SickLeave). */
interface DemoWriteApi {

    @Headers("Content-Type: application/json")
    @POST("v4/reports/")
    suspend fun createReport(@Body report: ReportDto): ReportCreatedDto

    @Headers("Content-Type: application/json")
    @PUT("v4/reports/{id}/")
    suspend fun updateReport(@Path("id") id: Int, @Body report: ReportDto): ReportCreatedDto

    @DELETE("v4/reports/{id}/")
    suspend fun deleteReport(@Path("id") id: Int): HttpResponse

    @POST("v4/uploads/")
    suspend fun upload(@Body body: MultiPartFormDataContent): UploadDto
}

@Serializable
data class ReportDto(val title: String, val days: Int, val tags: List<String> = emptyList())

@Serializable
data class ReportCreatedDto(val id: Int, val status: String)

@Serializable
data class UploadDto(val fileId: String)
