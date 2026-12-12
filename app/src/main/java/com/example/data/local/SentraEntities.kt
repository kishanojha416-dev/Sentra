package com.example.data.local

import androidx.compose.runtime.Immutable
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Immutable
@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey val userId: String,
    val name: String,
    val role: String, // ADMIN, FACULTY, STUDENT
    val phoneNumber: String,
    val campusZone: String,
    val fcmToken: String = "",
    val authorizationStatus: String = "AUTHORIZED"
)

@Immutable
@Entity(
    tableName = "recipients",
    indices = [
        Index(value = ["campusZone", "name"]),
        Index(value = ["activeStatus", "smsConsent"])
    ]
)
data class RecipientEntity(
    @PrimaryKey val recipientId: String,
    val name: String,
    val phoneNumber: String,
    val role: String, // STUDENT, FACULTY, ADMIN
    val campusZone: String,
    val smsConsent: Boolean = false,
    val activeStatus: Boolean = true
)

@Immutable
@Entity(
    tableName = "emergencies",
    indices = [
        Index(value = ["createdAt"]),
        Index(value = ["status", "createdAt"])
    ]
)
data class EmergencyEntity(
    @PrimaryKey val emergencyId: String,
    val emergencyType: String,
    val severity: String,
    val instructions: String,
    val createdAt: Long,
    val createdBy: String,
    val status: String, // ACTIVE, PENDING_NETWORK, RESOLVED
    val targetZones: String, // Comma-separated zones
    val deliveryMode: String, // ONLINE, OFFLINE_CELLULAR_SMS, NO_NETWORK
    val resolvedAt: Long? = null,
    val isPrototypeTest: Boolean = true
) {
    fun zoneList(): List<String> =
        targetZones.split(",").map { it.trim() }.filter { it.isNotEmpty() }
}

@Immutable
@Entity(
    tableName = "delivery_logs",
    indices = [
        Index(value = ["emergencyId"]),
        Index(value = ["emergencyId", "recipientId", "channel"]),
        Index(value = ["attemptedAt"])
    ]
)
data class DeliveryLogEntity(
    @PrimaryKey val logId: String,
    val emergencyId: String,
    val recipientId: String,
    val recipientName: String = "",
    val channel: String, // CLOUD_PUSH, SIM_SMS, MANUAL_SMS, LOCAL_QUEUE
    val status: String, // DeliveryStatus.name
    val attemptedAt: Long,
    val sentAt: Long? = null,
    val deliveredAt: Long? = null,
    val failureReason: String? = null
)

@Immutable
@Entity(
    tableName = "acknowledgements",
    indices = [
        Index(value = ["emergencyId"]),
        Index(value = ["emergencyId", "userId"]),
        Index(value = ["acknowledgedAt"])
    ]
)
data class AcknowledgementEntity(
    @PrimaryKey val acknowledgementId: String,
    val emergencyId: String,
    val userId: String,
    val userName: String = "",
    val status: String, // SAFE
    val acknowledgedAt: Long,
    val syncStatus: String // PENDING, SYNCED, FAILED
)

@Immutable
@Entity(
    tableName = "pending_sync",
    indices = [Index(value = ["syncStatus"])]
)
data class PendingSyncEntity(
    @PrimaryKey val operationId: String,
    val operationType: String, // CREATE_EMERGENCY, RESOLVE_EMERGENCY, ACKNOWLEDGE_SAFE, REGISTER_DEVICE, DELIVERY_RECEIPT
    val entityId: String,
    val payload: String,
    val retryCount: Int = 0,
    val lastAttempt: Long? = null,
    val syncStatus: String = "PENDING"
)

@Immutable
@Entity(
    tableName = "emergency_templates",
    indices = [Index(value = ["emergencyType", "language"], unique = true)]
)
data class EmergencyTemplateEntity(
    @PrimaryKey val templateId: String,
    val emergencyType: String,
    val language: String, // "en" or "hi"
    val instructions: String
)
