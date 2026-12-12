package com.example.domain

import android.util.Log
import com.example.SentraApplication
import com.example.data.local.EmergencyEntity
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Real FirebaseMessagingService receiving live FCM emergency push notifications
 * (both structured AWS SNS -> FCM data payloads and Firebase Console notification/data messages).
 *
 * Handles:
 * - Foreground & background data messages
 * - Firebase Console test push notifications with or without custom data keys
 * - Deduplication by emergencyId
 * - Expired alert filtering
 * - All-Clear resolution alerts
 * - Saving incoming alert locally to Room Database & reporting receipt to AWS
 * - Live FCM registration token refresh persistence
 */
class SentraMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.i(TAG, "FCM registration token refreshed")
        val app = applicationContext as? SentraApplication ?: return
        app.container.fcmTokenManager.onTokenReceivedFromService(token)
        serviceScope.launch {
            app.container.repository.onFcmTokenRefreshed(token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val app = applicationContext as? SentraApplication ?: return
        val data = message.data
        val notif = message.notification

        // Ignore completely empty messages with neither data nor notification payload
        if (data.isEmpty() && notif == null) return

        val now = System.currentTimeMillis()
        val expiresAt = data["expiresAt"]?.toLongOrNull()
        if (expiresAt != null && expiresAt < now) {
            return
        }

        val eventType = data["eventType"] ?: "EMERGENCY"
        val rawId = data["emergencyId"]?.trim().takeIf { !it.isNullOrBlank() }
        val emergencyId = rawId
            ?: message.messageId?.filter { it.isLetterOrDigit() }?.takeLast(8)?.uppercase()
                ?.takeIf { it.isNotBlank() }?.let { "FCM-$it" }
            ?: EmergencyMessageComposer.generateEmergencyId()

        serviceScope.launch {
            val repo = app.container.repository

            if (eventType.equals("ALL_CLEAR", ignoreCase = true)) {
                val title = notif?.title?.takeIf { it.isNotBlank() }
                    ?: data["title"]?.takeIf { it.isNotBlank() }
                    ?: "ALL CLEAR — Alert $emergencyId Resolved"
                val body = data["instructions"]?.takeIf { it.isNotBlank() }
                    ?: notif?.body?.takeIf { it.isNotBlank() }
                    ?: data["body"]?.takeIf { it.isNotBlank() }
                    ?: "Campus administrator has declared All Clear."

                repo.dispatchIncomingAllClearAlert(
                    emergencyId = emergencyId,
                    resolvedAt = now,
                    title = title,
                    body = body
                )
            } else {
                val typeCode = data["emergencyType"] ?: EmergencyType.OTHER.code
                val emergencyType = EmergencyType.fromCode(typeCode)
                val targetZones = data["targetZones"]?.takeIf { it.isNotBlank() }
                    ?: SentraDefaults.ENTIRE_CAMPUS_ZONE
                val instructions = data["instructions"]?.takeIf { it.isNotBlank() }
                    ?: notif?.body?.takeIf { it.isNotBlank() }
                    ?: data["body"]?.takeIf { it.isNotBlank() }
                    ?: "Follow official campus emergency safety instructions immediately."
                val customTitle = notif?.title?.takeIf { it.isNotBlank() }
                    ?: data["title"]?.takeIf { it.isNotBlank() }

                val entity = EmergencyEntity(
                    emergencyId = emergencyId,
                    emergencyType = emergencyType.code,
                    severity = data["severity"]?.takeIf { it.isNotBlank() }
                        ?: emergencyType.defaultSeverity.name,
                    instructions = instructions,
                    createdAt = data["createdAt"]?.toLongOrNull() ?: now,
                    createdBy = data["createdBy"]?.takeIf { it.isNotBlank() } ?: "Campus Control (FCM)",
                    status = EmergencyStatus.ACTIVE.name,
                    targetZones = targetZones,
                    deliveryMode = OperatingMode.ONLINE.name,
                    isPrototypeTest = data["isPrototypeTest"]?.toBooleanStrictOrNull() ?: false
                )

                val displayTitle = customTitle
                    ?: "SENTRA ALERT: ${emergencyType.displayName} ($targetZones)"
                val displayBody = if (rawId != null) {
                    "$instructions [ID: $emergencyId]"
                } else {
                    instructions
                }

                repo.dispatchIncomingEmergencyAlert(
                    entity = entity,
                    title = displayTitle,
                    body = displayBody,
                    reportAwsReceipt = true
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    companion object {
        private const val TAG = "SentraMessagingService"
    }
}
