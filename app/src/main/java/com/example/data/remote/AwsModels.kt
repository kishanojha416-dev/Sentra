package com.example.data.remote

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class DeviceRegistrationRequest(
    val userId: String,
    val fcmToken: String,
    val role: String,
    val campusZone: String,
    val platform: String = "ANDROID"
)

@JsonClass(generateAdapter = true)
data class HealthResponse(
    val status: String = "OK",
    val service: String? = null,
    val testMode: Boolean = true,
    val firebaseProjectId: String? = null
)

@JsonClass(generateAdapter = true)
data class GenericApiResponse(
    val status: String = "OK",
    val message: String? = null,
    val requestId: String? = null
)

@JsonClass(generateAdapter = true)
data class RemoteRecipientDto(
    val recipientId: String,
    val name: String,
    val phoneNumber: String,
    val role: String,
    val campusZone: String,
    val smsConsent: Boolean = false,
    val activeStatus: Boolean = true
)

@JsonClass(generateAdapter = true)
data class RecipientsResponse(
    val recipients: List<RemoteRecipientDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class CreateEmergencyRequest(
    val emergencyId: String,
    val emergencyType: String,
    val severity: String,
    val instructions: String,
    val targetZones: List<String>,
    val createdBy: String,
    val createdAt: Long,
    val deliveryMode: String,
    val isPrototypeTest: Boolean
)

@JsonClass(generateAdapter = true)
data class CreateEmergencyResponse(
    val emergencyId: String,
    val accepted: Boolean = true,
    val targetedRecipientCount: Int = 0,
    val dispatchState: String? = null,
    val testMode: Boolean? = null,
    val duplicate: Boolean? = null,
    val message: String? = null
)

@JsonClass(generateAdapter = true)
data class RemoteEmergencyDto(
    val emergencyId: String,
    val emergencyType: String,
    val severity: String,
    val instructions: String,
    val createdAt: Long,
    val createdBy: String,
    val status: String,
    val targetZones: List<String> = emptyList(),
    val deliveryMode: String = "ONLINE",
    val resolvedAt: Long? = null
)

@JsonClass(generateAdapter = true)
data class EmergenciesListResponse(
    val emergencies: List<RemoteEmergencyDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class ReceiptEventRequest(
    val emergencyId: String,
    val userId: String,
    val receivedAt: Long,
    val channel: String = "CLOUD_PUSH"
)

@JsonClass(generateAdapter = true)
data class AcknowledgeSafeRequest(
    val acknowledgementId: String,
    val emergencyId: String,
    val userId: String,
    val userName: String,
    val status: String = "SAFE",
    val acknowledgedAt: Long
)

@JsonClass(generateAdapter = true)
data class ResolveEmergencyRequest(
    val emergencyId: String,
    val resolvedBy: String,
    val resolvedAt: Long
)

@JsonClass(generateAdapter = true)
data class DeliveryStatusItemDto(
    val recipientId: String,
    val channel: String,
    val status: String,
    val updatedAt: Long
)

@JsonClass(generateAdapter = true)
data class DeliveryStatusResponse(
    val emergencyId: String,
    val cloudAcceptedCount: Int = 0,
    val pushReceiptCount: Int = 0,
    val acknowledgedSafeCount: Int = 0,
    val items: List<DeliveryStatusItemDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class SyncOperationDto(
    val operationId: String,
    val operationType: String,
    val entityId: String,
    val payloadJson: String,
    val createdAt: Long
)

@JsonClass(generateAdapter = true)
data class BatchSyncRequest(
    val operations: List<SyncOperationDto>
)

@JsonClass(generateAdapter = true)
data class BatchSyncResponse(
    val processedIds: List<String> = emptyList(),
    val failedIds: List<String> = emptyList()
)
