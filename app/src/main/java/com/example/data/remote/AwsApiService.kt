package com.example.data.remote

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

interface AwsApiService {

    @GET("health")
    suspend fun getHealth(): Response<HealthResponse>

    @POST("devices/register")
    suspend fun registerDevice(@Body request: DeviceRegistrationRequest): Response<GenericApiResponse>

    @POST("devices/unregister")
    suspend fun unregisterDevice(): Response<GenericApiResponse>

    @GET("recipients")
    suspend fun getRecipients(): Response<RecipientsResponse>

    @POST("emergencies")
    suspend fun createEmergency(@Body request: CreateEmergencyRequest): Response<CreateEmergencyResponse>

    @GET("emergencies")
    suspend fun getEmergencies(): Response<EmergenciesListResponse>

    @GET("emergencies/{id}")
    suspend fun getEmergency(@Path("id") emergencyId: String): Response<RemoteEmergencyDto>

    @POST("emergencies/{id}/receipts")
    suspend fun reportReceipt(
        @Path("id") emergencyId: String,
        @Body request: ReceiptEventRequest
    ): Response<GenericApiResponse>

    @POST("emergencies/{id}/acknowledge")
    suspend fun acknowledgeSafe(
        @Path("id") emergencyId: String,
        @Body request: AcknowledgeSafeRequest
    ): Response<GenericApiResponse>

    @POST("emergencies/{id}/resolve")
    suspend fun resolveEmergency(
        @Path("id") emergencyId: String,
        @Body request: ResolveEmergencyRequest
    ): Response<GenericApiResponse>

    @GET("emergencies/{id}/delivery-status")
    suspend fun getDeliveryStatus(@Path("id") emergencyId: String): Response<DeliveryStatusResponse>

    @POST("sync")
    suspend fun syncPendingOperations(@Body request: BatchSyncRequest): Response<BatchSyncResponse>
}
