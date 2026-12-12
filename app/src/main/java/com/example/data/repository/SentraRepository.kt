package com.example.data.repository

import android.content.Context
import com.example.data.local.AcknowledgementEntity
import com.example.data.local.DeliveryLogEntity
import com.example.data.local.EmergencyEntity
import com.example.data.local.EmergencyTemplateEntity
import com.example.data.local.PendingSyncEntity
import com.example.data.local.RecipientEntity
import com.example.data.local.SecureCredentialStore
import com.example.data.local.SentraDatabase
import com.example.data.local.SentraPreferences
import com.example.data.local.SentraSettingsState
import com.example.data.local.UserEntity
import com.example.data.remote.AcknowledgeSafeRequest
import com.example.data.remote.AwsClientManager
import com.example.data.remote.BatchSyncRequest
import com.example.data.remote.CreateEmergencyRequest
import com.example.data.remote.DeviceRegistrationRequest
import com.example.data.remote.LocalBackendClient
import com.example.data.remote.ReceiptEventRequest
import com.example.data.remote.ResolveEmergencyRequest
import com.example.data.remote.SyncOperationDto
import com.example.domain.BackendMode
import com.example.domain.CloudConnectionState
import com.example.domain.ConnectivityMonitor
import com.example.domain.DeliveryChannel
import com.example.domain.DeliveryStatus
import com.example.domain.EmergencyAlertSoundManager
import com.example.domain.EmergencyChannelFormatter
import com.example.domain.EmergencyMessageComposer
import com.example.domain.EmergencySeverity
import com.example.domain.EmergencyStatus
import com.example.domain.EmergencyType
import com.example.domain.LocalIncidentAckSummary
import com.example.domain.LocalServerStatus
import com.example.domain.ManualTestChannel
import com.example.domain.OperatingMode
import com.example.domain.PhoneNumberValidator
import com.example.domain.SentraNotificationHelper
import com.example.domain.SentraSmsAuthenticator
import com.example.domain.SentraSmsManager
import com.example.domain.SmsDispatchOutcome
import com.example.domain.SyncStatus
import com.example.domain.SyncWorker
import com.example.domain.UserRole
import androidx.room.withTransaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

sealed class BroadcastExecutionResult {
    data class Dispatched(
        val emergencyId: String,
        val operatingMode: OperatingMode,
        val summary: String,
        val requiresManualSmsFallback: Boolean = false,
        val manualSmsPhones: List<String> = emptyList(),
        val manualSmsBody: String = ""
    ) : BroadcastExecutionResult()

    data class Blocked(val reason: String) : BroadcastExecutionResult()
}

class SentraRepository(
    private val context: Context,
    private val database: SentraDatabase,
    val preferences: SentraPreferences,
    val credentialStore: SecureCredentialStore,
    val connectivityMonitor: ConnectivityMonitor,
    val smsManager: SentraSmsManager,
    val awsClientManager: AwsClientManager,
    val localBackendClient: LocalBackendClient,
    val alertSoundManager: EmergencyAlertSoundManager,
    private val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val lastBroadcastEpochMs = AtomicLong(0L)
    private val isSeeded = AtomicBoolean(false)
    private val autoFallbackTriggeredIds = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    val recipientsFlow: Flow<List<RecipientEntity>> = database.recipientDao().observeAllRecipients()
    val emergenciesFlow: Flow<List<EmergencyEntity>> = database.emergencyDao().observeAllEmergencies()
    val activeEmergenciesFlow: Flow<List<EmergencyEntity>> = database.emergencyDao().observeActiveEmergencies()
    val deliveryLogsFlow: Flow<List<DeliveryLogEntity>> = database.deliveryLogDao().observeAllLogs()
    val acknowledgementsFlow: Flow<List<AcknowledgementEntity>> = database.acknowledgementDao().observeAllAcknowledgements()
    val pendingSyncFlow: Flow<List<PendingSyncEntity>> = database.pendingSyncDao().observePendingSync()
    val unsyncedCountFlow: Flow<Int> = database.pendingSyncDao().observeUnsyncedCount()
    val templatesFlow: Flow<List<EmergencyTemplateEntity>> = database.emergencyTemplateDao().observeAllTemplates()
    val settingsFlow: Flow<SentraSettingsState> = preferences.settingsFlow

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        if (!isSeeded.compareAndSet(false, true)) return@withContext
        try {
            database.withTransaction {
                database.emergencyTemplateDao().insertTemplatesIfAbsent(SentraDatabase.defaultTemplates())
                if (database.recipientDao().getAllRecipientsOnce().isEmpty()) {
                    database.recipientDao().insertRecipientsIfAbsent(SentraDatabase.defaultPrototypeRecipients())
                }
            }
        } catch (e: Exception) {
            isSeeded.set(false)
            throw e
        }
    }

    private fun isCognitoAuthenticated(settings: SentraSettingsState): Boolean =
        !settings.lastSessionIsDemo && !credentialStore.getCognitoIdToken().isNullOrBlank()

    suspend fun refreshCloudHealth(forceRefresh: Boolean = false): CloudConnectionState {
        val settings = preferences.getSnapshot()
        val state = if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE) {
            if (settings.localServerIp.isBlank()) {
                CloudConnectionState.NOT_CONFIGURED
            } else {
                val health = localBackendClient.checkHealth(settings.localServerIp, settings.localServerPort)
                when {
                    !health.reachable -> CloudConnectionState.UNREACHABLE
                    credentialStore.getLocalPairingCode().isNullOrBlank() -> CloudConnectionState.AUTH_REQUIRED
                    else -> CloudConnectionState.CONNECTED
                }
            }
        } else {
            awsClientManager.probeCloudHealth(settings.awsApiBaseUrl, forceRefresh = forceRefresh)
        }
        connectivityMonitor.updateCloudState(state)
        return state
    }

    suspend fun testAndRegisterLocalServer(
        serverIp: String,
        serverPort: Int,
        pairingCode: String,
        userName: String,
        campusZone: String,
        fcmToken: String,
        isWsConnected: Boolean
    ): LocalServerStatus {
        val now = System.currentTimeMillis()
        val health = localBackendClient.checkHealth(serverIp, serverPort)
        if (!health.reachable) {
            return LocalServerStatus(
                isReachable = false,
                isRegistered = false,
                isWebSocketConnected = false,
                statusMessage = health.error ?: "Local server unreachable",
                lastCheckedMillis = now
            )
        }

        if (pairingCode.isBlank()) {
            return LocalServerStatus(
                isReachable = true,
                isRegistered = false,
                isWebSocketConnected = isWsConnected,
                firebaseReady = health.firebaseReady,
                registeredDevicesCount = health.registeredDevices,
                registeredStudentsCount = health.registeredStudents,
                maxTestDevices = health.maxTestDevices,
                statusMessage = "Server reachable — enter pairing code to register device",
                lastCheckedMillis = now
            )
        }

        val deviceId = preferences.getOrCreateLocalDeviceId()
        val reg = localBackendClient.registerDevice(
            rawIp = serverIp,
            port = serverPort,
            pairingCode = pairingCode,
            deviceId = deviceId,
            userName = userName,
            campusZone = campusZone,
            fcmToken = fcmToken
        )
        return if (reg.success) {
            LocalServerStatus(
                isReachable = true,
                isRegistered = true,
                isWebSocketConnected = isWsConnected,
                firebaseReady = health.firebaseReady,
                registeredDevicesCount = reg.registeredDevices,
                registeredStudentsCount = reg.registeredStudents,
                maxTestDevices = reg.maxTestDevices,
                authenticatedRole = reg.role,
                statusMessage = "Connected & Registered (${reg.role})",
                lastCheckedMillis = now
            )
        } else {
            LocalServerStatus(
                isReachable = true,
                isRegistered = false,
                isWebSocketConnected = false,
                firebaseReady = health.firebaseReady,
                registeredDevicesCount = health.registeredDevices,
                registeredStudentsCount = health.registeredStudents,
                maxTestDevices = health.maxTestDevices,
                statusMessage = "Registration failed: ${reg.message}",
                lastCheckedMillis = now
            )
        }
    }

    suspend fun fetchLocalAckSummaries(): Pair<Int, Map<String, LocalIncidentAckSummary>> {
        val settings = preferences.getSnapshot()
        if (settings.backendMode != BackendMode.LOCAL_PROTOTYPE || settings.localServerIp.isBlank()) {
            return 0 to emptyMap()
        }
        val code = credentialStore.getLocalPairingCode() ?: return 0 to emptyMap()
        val result = localBackendClient.fetchAlertHistory(settings.localServerIp, settings.localServerPort, code)
            ?: return 0 to emptyMap()

        val (registeredStudents, alerts) = result
        val summaries = LinkedHashMap<String, LocalIncidentAckSummary>(alerts.size)
        for (a in alerts) {
            summaries[a.incidentId] = LocalIncidentAckSummary(
                incidentId = a.incidentId,
                registeredStudents = a.registeredStudents,
                acknowledgedSafe = a.acknowledgedSafe,
                awaitingResponse = a.awaitingResponse
            )
            // Mark historical incidents as already handled so loading history never triggers alarms
            alertSoundManager.markEmergencyAlreadyHandled(a.incidentId)
            // Keep local Room history synchronized without duplicating existing alerts
            val existing = database.emergencyDao().getEmergencyById(a.incidentId)
            if (existing == null) {
                database.emergencyDao().insertEmergencyIfAbsent(
                    EmergencyEntity(
                        emergencyId = a.incidentId,
                        emergencyType = a.emergencyType,
                        severity = a.severity,
                        instructions = a.instructions,
                        createdAt = a.createdAt,
                        createdBy = a.createdBy,
                        status = a.status,
                        targetZones = a.targetZones.joinToString(", "),
                        deliveryMode = a.dispatchChannel,
                        resolvedAt = a.resolvedAt,
                        isPrototypeTest = a.isPrototypeTest
                    )
                )
            } else if (a.status == EmergencyStatus.RESOLVED.name && existing.status != EmergencyStatus.RESOLVED.name) {
                database.emergencyDao().updateStatus(a.incidentId, EmergencyStatus.RESOLVED.name, a.resolvedAt ?: System.currentTimeMillis())
            }
        }
        return registeredStudents to summaries
    }

    // --- Recipient Management ---

    suspend fun upsertRecipient(
        recipientId: String?,
        name: String,
        rawPhone: String,
        role: String,
        campusZone: String,
        smsConsent: Boolean,
        activeStatus: Boolean = true
    ): Result<RecipientEntity> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("Recipient name is required."))

        val cleanPhone = if (rawPhone.isBlank()) {
            ""
        } else {
            PhoneNumberValidator.normalizeIndianPhone(rawPhone)
                ?: return Result.failure(
                    IllegalArgumentException("Enter a valid 10-digit Indian mobile number (normalized to +91).")
                )
        }

        if (smsConsent && cleanPhone.isEmpty()) {
            return Result.failure(
                IllegalArgumentException("A valid +91 phone number is required to enable SMS participation.")
            )
        }

        val entity = RecipientEntity(
            recipientId = recipientId ?: "rec_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            phoneNumber = cleanPhone,
            role = role.uppercase(),
            campusZone = campusZone.trim(),
            smsConsent = smsConsent,
            activeStatus = activeStatus
        )
        database.recipientDao().upsertRecipient(entity)
        return Result.success(entity)
    }

    suspend fun deleteRecipient(recipient: RecipientEntity) {
        database.recipientDao().deleteRecipient(recipient)
    }

    // --- Core Connectivity-Resilient Emergency Broadcast Engine ---

    suspend fun broadcastEmergency(
        emergencyType: EmergencyType,
        severity: EmergencySeverity,
        targetZones: List<String>,
        instructions: String,
        createdBy: String,
        forceSmsFallback: Boolean = false,
        manualTestChannel: ManualTestChannel? = null
    ): BroadcastExecutionResult {
        // Button debounce (3 seconds) to prevent accidental duplicate broadcasts
        val now = System.currentTimeMillis()
        val prev = lastBroadcastEpochMs.get()
        if (manualTestChannel == null && now - prev < 3000L) {
            return BroadcastExecutionResult.Blocked("Duplicate broadcast prevented. Please wait a moment.")
        }
        if (targetZones.isEmpty()) {
            return BroadcastExecutionResult.Blocked("Select at least one affected campus location.")
        }
        if (instructions.isBlank()) {
            return BroadcastExecutionResult.Blocked("Emergency instructions cannot be empty.")
        }
        lastBroadcastEpochMs.set(now)

        val settings = preferences.getSnapshot()
        val emergencyId = EmergencyMessageComposer.generateEmergencyId()
        // Prevent the originating Admin device from triggering an incoming student alarm for its own alert
        alertSoundManager.markEmergencyAlreadyHandled(emergencyId)
        val allRecipients = database.recipientDao().getAllRecipientsOnce()
        val targetedRecipients = EmergencyMessageComposer.filterTargetedRecipients(allRecipients, targetZones)
        val smsEligibleRecipients = EmergencyMessageComposer.filterSmsEligibleRecipients(
            allRecipients = allRecipients,
            targetZones = targetZones,
            isPrototypeMode = settings.isPrototypeMode
        )

        // Manual SMS test bypasses cloud/local servers directly
        if (manualTestChannel == ManualTestChannel.SIM_SMS) {
            val emergency = EmergencyEntity(
                emergencyId = emergencyId,
                emergencyType = emergencyType.code,
                severity = severity.name,
                instructions = instructions.trim(),
                createdAt = now,
                createdBy = createdBy,
                status = EmergencyStatus.ACTIVE.name,
                targetZones = targetZones.joinToString(", "),
                deliveryMode = OperatingMode.OFFLINE_CELLULAR_SMS.name,
                isPrototypeTest = true
            )
            database.emergencyDao().insertEmergencyIfAbsent(emergency)
            return executeModeBSimSms(emergency, smsEligibleRecipients, settings.copy(isPrototypeMode = true))
        }

        // LOCAL PROTOTYPE MODE ROUTING (strict priority: Firebase Push -> Local Wi-Fi WebSocket -> SIM SMS -> Local Queue)
        if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE || manualTestChannel != null) {
            val conn = connectivityMonitor.evaluateCurrentState()
            val pairingCode = credentialStore.getLocalPairingCode().orEmpty()
            val localHealth = if (settings.localServerIp.isNotBlank()) {
                localBackendClient.checkHealth(settings.localServerIp, settings.localServerPort)
            } else {
                null
            }
            val localReachable = localHealth?.reachable == true && pairingCode.isNotBlank()

            if (localReachable && !forceSmsFallback) {
                val deliveryPref = when (manualTestChannel) {
                    ManualTestChannel.FIREBASE_PUSH -> "FCM_ONLY"
                    ManualTestChannel.LOCAL_WIFI -> "WEBSOCKET_ONLY"
                    else -> if (conn.isInternetAvailable && localHealth?.firebaseReady == true) "AUTO" else "WEBSOCKET_ONLY"
                }
                val opMode = if (deliveryPref == "WEBSOCKET_ONLY") OperatingMode.LOCAL_WIFI else OperatingMode.ONLINE
                val emergency = EmergencyEntity(
                    emergencyId = emergencyId,
                    emergencyType = emergencyType.code,
                    severity = severity.name,
                    instructions = instructions.trim(),
                    createdAt = now,
                    createdBy = createdBy,
                    status = EmergencyStatus.ACTIVE.name,
                    targetZones = targetZones.joinToString(", "),
                    deliveryMode = opMode.name,
                    isPrototypeTest = true
                )
                database.emergencyDao().insertEmergencyIfAbsent(emergency)
                return executeLocalBackendDispatch(
                    emergency = emergency,
                    settings = settings,
                    pairingCode = pairingCode,
                    deliveryPreference = deliveryPref,
                    smsEligibleRecipients = smsEligibleRecipients,
                    cellularAvailable = conn.simStatus.cellularServiceAvailable,
                    allowSmsFallbackOnFailure = manualTestChannel == null
                )
            }

            // Local server unreachable or not paired -> fall back to SIM SMS if available, else local queue
            if (manualTestChannel != null) {
                return BroadcastExecutionResult.Blocked(
                    if (settings.localServerIp.isBlank() || pairingCode.isBlank()) {
                        "Configure Local Prototype Server IP and Admin pairing code in Settings first."
                    } else {
                        "Local server (${settings.localServerIp}:${settings.localServerPort}) is unreachable."
                    }
                )
            }

            val fallbackMode = if (conn.simStatus.cellularServiceAvailable) {
                OperatingMode.OFFLINE_CELLULAR_SMS
            } else {
                OperatingMode.NO_NETWORK
            }
            val emergency = EmergencyEntity(
                emergencyId = emergencyId,
                emergencyType = emergencyType.code,
                severity = severity.name,
                instructions = instructions.trim(),
                createdAt = now,
                createdBy = createdBy,
                status = if (fallbackMode == OperatingMode.NO_NETWORK) EmergencyStatus.PENDING_NETWORK.name else EmergencyStatus.ACTIVE.name,
                targetZones = targetZones.joinToString(", "),
                deliveryMode = fallbackMode.name,
                isPrototypeTest = settings.isPrototypeMode
            )
            database.emergencyDao().insertEmergencyIfAbsent(emergency)
            return when (fallbackMode) {
                OperatingMode.OFFLINE_CELLULAR_SMS -> executeModeBSimSms(emergency, smsEligibleRecipients, settings)
                else -> executeModeCNoNetwork(emergency, targetedRecipients)
            }
        }

        // EXISTING AWS CLOUD MODE ROUTING (Preserved intact)
        val cloudState = if (settings.awsApiBaseUrl.isNotBlank()) {
            awsClientManager.probeCloudHealth(settings.awsApiBaseUrl)
        } else {
            CloudConnectionState.NOT_CONFIGURED
        }
        connectivityMonitor.updateCloudState(cloudState)
        val conn = connectivityMonitor.evaluateCurrentState(cloudState)

        val canUseAwsCloud = isCognitoAuthenticated(settings) &&
            conn.isInternetAvailable &&
            cloudState == CloudConnectionState.CONNECTED

        val chosenMode = when {
            forceSmsFallback && conn.simStatus.cellularServiceAvailable -> OperatingMode.OFFLINE_CELLULAR_SMS
            canUseAwsCloud -> OperatingMode.ONLINE
            conn.simStatus.cellularServiceAvailable -> OperatingMode.OFFLINE_CELLULAR_SMS
            else -> OperatingMode.NO_NETWORK
        }

        val initialStatus = if (chosenMode == OperatingMode.NO_NETWORK) {
            EmergencyStatus.PENDING_NETWORK.name
        } else {
            EmergencyStatus.ACTIVE.name
        }

        val emergency = EmergencyEntity(
            emergencyId = emergencyId,
            emergencyType = emergencyType.code,
            severity = severity.name,
            instructions = instructions.trim(),
            createdAt = now,
            createdBy = createdBy,
            status = initialStatus,
            targetZones = targetZones.joinToString(", "),
            deliveryMode = chosenMode.name,
            isPrototypeTest = settings.isPrototypeMode
        )

        // Step 1: Persist locally first so data survives crashes and offline periods
        database.emergencyDao().insertEmergencyIfAbsent(emergency)

        return when (chosenMode) {
            OperatingMode.ONLINE -> executeModeAOnline(emergency, targetedRecipients, settings)
            OperatingMode.OFFLINE_CELLULAR_SMS -> executeModeBSimSms(emergency, smsEligibleRecipients, settings)
            else -> executeModeCNoNetwork(emergency, targetedRecipients)
        }
    }

    private suspend fun executeLocalBackendDispatch(
        emergency: EmergencyEntity,
        settings: SentraSettingsState,
        pairingCode: String,
        deliveryPreference: String,
        smsEligibleRecipients: List<RecipientEntity>,
        cellularAvailable: Boolean,
        allowSmsFallbackOnFailure: Boolean
    ): BroadcastExecutionResult {
        val now = System.currentTimeMillis()
        val res = localBackendClient.createAlert(
            rawIp = settings.localServerIp,
            port = settings.localServerPort,
            pairingCode = pairingCode,
            incidentId = emergency.emergencyId,
            emergencyType = emergency.emergencyType,
            severity = emergency.severity,
            targetZones = emergency.zoneList(),
            instructions = emergency.instructions,
            createdBy = emergency.createdBy,
            createdAt = emergency.createdAt,
            deliveryPreference = deliveryPreference
        )

        if (!res.accepted) {
            if (res.httpCode == 401 || res.httpCode == 403) {
                database.emergencyDao().updateStatus(emergency.emergencyId, EmergencyStatus.PENDING_NETWORK.name)
                return BroadcastExecutionResult.Blocked(
                    "Admin pairing code required on Local Server (${res.message})."
                )
            }
            if (allowSmsFallbackOnFailure && cellularAvailable) {
                return executeModeBSimSms(emergency, smsEligibleRecipients, settings)
            }
            database.emergencyDao().updateStatus(emergency.emergencyId, EmergencyStatus.PENDING_NETWORK.name)
            return BroadcastExecutionResult.Dispatched(
                emergencyId = emergency.emergencyId,
                operatingMode = OperatingMode.NO_NETWORK,
                summary = "Local server dispatch failed (${res.message}). Alert ${emergency.emergencyId} retained locally."
            )
        }

        val logs = mutableListOf<DeliveryLogEntity>()
        if (deliveryPreference != "WEBSOCKET_ONLY") {
            val fcmStatus = when {
                res.fcmAcceptedCount > 0 -> DeliveryStatus.CLOUD_ACCEPTED.name
                res.targetedStudentsCount == 0 -> DeliveryStatus.PENDING.name
                else -> DeliveryStatus.FAILED.name
            }
            logs.add(
                DeliveryLogEntity(
                    logId = "local_fcm_${emergency.emergencyId}",
                    emergencyId = emergency.emergencyId,
                    recipientId = "local_fcm_students",
                    recipientName = "Firebase Push (${res.fcmAcceptedCount}/${res.targetedStudentsCount} accepted)",
                    channel = DeliveryChannel.CLOUD_PUSH.name,
                    status = fcmStatus,
                    attemptedAt = now,
                    sentAt = if (res.fcmAcceptedCount > 0) now else null,
                    failureReason = if (res.fcmFailedCount > 0) "${res.fcmFailedCount} token(s) failed" else null
                )
            )
        }
        if (deliveryPreference != "FCM_ONLY") {
            logs.add(
                DeliveryLogEntity(
                    logId = "local_ws_${emergency.emergencyId}",
                    emergencyId = emergency.emergencyId,
                    recipientId = "local_ws_students",
                    recipientName = "Local Wi-Fi WebSocket (${res.wsDeliveredCount} connected)",
                    channel = DeliveryChannel.LOCAL_WIFI.name,
                    status = if (res.wsDeliveredCount > 0) DeliveryStatus.CLOUD_ACCEPTED.name else DeliveryStatus.DELIVERY_UNCONFIRMED.name,
                    attemptedAt = now,
                    sentAt = if (res.wsDeliveredCount > 0) now else null
                )
            )
        }
        if (logs.isNotEmpty()) {
            database.withTransaction {
                database.deliveryLogDao().upsertLogs(logs)
            }
        }

        val opMode = if (deliveryPreference == "WEBSOCKET_ONLY") OperatingMode.LOCAL_WIFI else OperatingMode.ONLINE
        val channelLabel = if (opMode == OperatingMode.LOCAL_WIFI) {
            EmergencyChannelFormatter.LABEL_LOCAL_WIFI
        } else {
            EmergencyChannelFormatter.LABEL_FIREBASE_PUSH
        }
        preferences.setLastCommunicationChannelUsed(channelLabel)

        if (allowSmsFallbackOnFailure &&
            settings.autoRecipientSmsFallbackEnabled &&
            cellularAvailable &&
            smsEligibleRecipients.isNotEmpty()
        ) {
            scheduleRecipientSpecificSmsFallback(
                emergencyId = emergency.emergencyId,
                timeoutSeconds = settings.smsFallbackTimeoutSeconds
            )
        }

        return BroadcastExecutionResult.Dispatched(
            emergencyId = emergency.emergencyId,
            operatingMode = opMode,
            summary = res.message
        )
    }

    private suspend fun executeModeAOnline(
        emergency: EmergencyEntity,
        targetedRecipients: List<RecipientEntity>,
        settings: SentraSettingsState
    ): BroadcastExecutionResult {
        val api = awsClientManager.getApiService(settings.awsApiBaseUrl)
        val now = System.currentTimeMillis()
        if (api == null) {
            // Queue locally if API client became unavailable
            return executeModeCNoNetwork(emergency, targetedRecipients)
        }

        val req = CreateEmergencyRequest(
            emergencyId = emergency.emergencyId,
            emergencyType = emergency.emergencyType,
            severity = emergency.severity,
            instructions = emergency.instructions,
            targetZones = emergency.zoneList(),
            createdBy = emergency.createdBy,
            createdAt = emergency.createdAt,
            deliveryMode = OperatingMode.ONLINE.name,
            isPrototypeTest = emergency.isPrototypeTest
        )

        return try {
            val response = withTimeoutOrNull(CLOUD_DISPATCH_TIMEOUT_MS) {
                api.createEmergency(req)
            }
            if (response == null) {
                queueEmergencyForSync(emergency)
                return BroadcastExecutionResult.Dispatched(
                    emergencyId = emergency.emergencyId,
                    operatingMode = OperatingMode.ONLINE,
                    summary = "Cloud request exceeded ${CLOUD_DISPATCH_TIMEOUT_MS / 1000}s timeout. Retained Alert ID ${emergency.emergencyId} in local queue for retry or SIM SMS fallback."
                )
            }
            if (response.isSuccessful && response.body()?.accepted == true) {
                // Record per-recipient CLOUD_ACCEPTED in a single SQLite transaction
                // (NOT delivered until app receipt arrives!)
                val logs = targetedRecipients.map { rec ->
                    DeliveryLogEntity(
                        logId = "push_${emergency.emergencyId}_${rec.recipientId}",
                        emergencyId = emergency.emergencyId,
                        recipientId = rec.recipientId,
                        recipientName = rec.name,
                        channel = DeliveryChannel.CLOUD_PUSH.name,
                        status = DeliveryStatus.CLOUD_ACCEPTED.name,
                        attemptedAt = now,
                        sentAt = now
                    )
                }
                if (logs.isNotEmpty()) {
                    database.withTransaction {
                        database.deliveryLogDao().upsertLogs(logs)
                    }
                }
                preferences.setLastCommunicationChannelUsed(EmergencyChannelFormatter.LABEL_FIREBASE_PUSH)
                if (settings.autoRecipientSmsFallbackEnabled) {
                    scheduleRecipientSpecificSmsFallback(
                        emergencyId = emergency.emergencyId,
                        timeoutSeconds = settings.smsFallbackTimeoutSeconds
                    )
                }
                BroadcastExecutionResult.Dispatched(
                    emergencyId = emergency.emergencyId,
                    operatingMode = OperatingMode.ONLINE,
                    summary = "Cloud request accepted by AWS (${targetedRecipients.size} targeted). Monitoring app receipts; SMS fallback available if unconfirmed after ${settings.smsFallbackTimeoutSeconds}s."
                )
            } else {
                queueEmergencyForSync(emergency)
                val code = response.code()
                BroadcastExecutionResult.Dispatched(
                    emergencyId = emergency.emergencyId,
                    operatingMode = OperatingMode.ONLINE,
                    summary = "AWS API returned HTTP $code. Retained Alert ID ${emergency.emergencyId} in local sync queue for retry or SIM SMS fallback."
                )
            }
        } catch (e: Exception) {
            queueEmergencyForSync(emergency)
            BroadcastExecutionResult.Dispatched(
                emergencyId = emergency.emergencyId,
                operatingMode = OperatingMode.ONLINE,
                summary = "Cloud request timed out (${e.localizedMessage ?: "network error"}). Retained Alert ID ${emergency.emergencyId} in local queue for retry or SMS fallback."
            )
        }
    }

    private suspend fun executeModeBSimSms(
        emergency: EmergencyEntity,
        smsEligibleRecipients: List<RecipientEntity>,
        settings: SentraSettingsState
    ): BroadcastExecutionResult {
        // Queue for automatic AWS synchronization once internet returns (never resends SMS during sync)
        queueEmergencyForSync(emergency)

        val smsBody = EmergencyMessageComposer.composeEmergencySms(
            emergencyId = emergency.emergencyId,
            emergencyType = EmergencyType.fromCode(emergency.emergencyType),
            targetZones = emergency.zoneList(),
            instructions = emergency.instructions,
            isPrototypeMode = settings.isPrototypeMode,
            timestampMillis = emergency.createdAt,
            smsAuthKey = credentialStore.getSmsAuthKey()
        )

        if (smsEligibleRecipients.isEmpty()) {
            database.emergencyDao().updateStatus(emergency.emergencyId, EmergencyStatus.PENDING_NETWORK.name)
            return BroadcastExecutionResult.Dispatched(
                emergencyId = emergency.emergencyId,
                operatingMode = OperatingMode.OFFLINE_CELLULAR_SMS,
                summary = "Alert ${emergency.emergencyId} saved locally, but 0 consenting recipients with valid +91 phone numbers matched ${emergency.targetZones}. Add consenting phone numbers in Recipients."
            )
        }

        val outcome = smsManager.sendEmergencySmsBatch(
            emergencyId = emergency.emergencyId,
            recipients = smsEligibleRecipients,
            messageBody = smsBody,
            tagSuffix = "ALERT"
        )

        return when (outcome) {
            is SmsDispatchOutcome.Initiated -> {
                if (outcome.dispatchedCount > 0) {
                    preferences.setLastCommunicationChannelUsed(EmergencyChannelFormatter.LABEL_SIM_SMS)
                }
                BroadcastExecutionResult.Dispatched(
                    emergencyId = emergency.emergencyId,
                    operatingMode = OperatingMode.OFFLINE_CELLULAR_SMS,
                    summary = "SIM SMS transmission initiated to ${outcome.dispatchedCount} consenting recipient(s) via physical SIM. Tracking live sent/carrier delivery callbacks."
                )
            }
            is SmsDispatchOutcome.PermissionRequired -> {
                val now = System.currentTimeMillis()
                val manualLogs = smsEligibleRecipients.map { rec ->
                    DeliveryLogEntity(
                        logId = "manual_${emergency.emergencyId}_${rec.recipientId}",
                        emergencyId = emergency.emergencyId,
                        recipientId = rec.recipientId,
                        recipientName = rec.name,
                        channel = DeliveryChannel.MANUAL_SMS.name,
                        status = DeliveryStatus.PENDING.name,
                        attemptedAt = now,
                        failureReason = "SEND_SMS permission denied — manual SMS composer required"
                    )
                }
                if (manualLogs.isNotEmpty()) {
                    database.withTransaction {
                        database.deliveryLogDao().upsertLogs(manualLogs)
                    }
                }
                BroadcastExecutionResult.Dispatched(
                    emergencyId = emergency.emergencyId,
                    operatingMode = OperatingMode.OFFLINE_CELLULAR_SMS,
                    summary = "SEND_SMS permission unavailable. Use Manual SMS Fallback to open your SMS app with prefilled recipients and press Send manually.",
                    requiresManualSmsFallback = true,
                    manualSmsPhones = smsEligibleRecipients.map { it.phoneNumber },
                    manualSmsBody = smsBody
                )
            }
            is SmsDispatchOutcome.Unavailable -> {
                database.emergencyDao().updateStatus(emergency.emergencyId, EmergencyStatus.PENDING_NETWORK.name)
                BroadcastExecutionResult.Dispatched(
                    emergencyId = emergency.emergencyId,
                    operatingMode = OperatingMode.NO_NETWORK,
                    summary = "SMS unavailable: ${outcome.reason}. Alert ${emergency.emergencyId} preserved in local pending queue."
                )
            }
        }
    }

    private suspend fun executeModeCNoNetwork(
        emergency: EmergencyEntity,
        targetedRecipients: List<RecipientEntity>
    ): BroadcastExecutionResult {
        val now = System.currentTimeMillis()
        database.withTransaction {
            database.emergencyDao().updateStatus(emergency.emergencyId, EmergencyStatus.PENDING_NETWORK.name)
            val queueLogs = targetedRecipients.map { rec ->
                DeliveryLogEntity(
                    logId = "queue_${emergency.emergencyId}_${rec.recipientId}",
                    emergencyId = emergency.emergencyId,
                    recipientId = rec.recipientId,
                    recipientName = rec.name,
                    channel = DeliveryChannel.LOCAL_QUEUE.name,
                    status = DeliveryStatus.PENDING.name,
                    attemptedAt = now,
                    failureReason = "Communication network unavailable (no internet and no cellular SMS)"
                )
            }
            if (queueLogs.isNotEmpty()) {
                database.deliveryLogDao().upsertLogs(queueLogs)
            }
        }
        queueEmergencyForSync(emergency)

        return BroadcastExecutionResult.Dispatched(
            emergencyId = emergency.emergencyId,
            operatingMode = OperatingMode.NO_NETWORK,
            summary = "Communication network unavailable. Alert ${emergency.emergencyId} saved in local pending queue. Use physical campus emergency procedures (alarm/PA/runners) and retry once connectivity returns."
        )
    }

    /**
     * Bounded single-shot recipient-specific SMS fallback timer.
     * Fires AT MOST ONCE per emergencyId after [timeoutSeconds] if the emergency is still active,
     * not expired (<= 15 minutes), cellular SIM is available, SEND_SMS permission is granted,
     * and one or more explicitly consenting approved recipients still have no genuine receipt/ACK.
     */
    private fun scheduleRecipientSpecificSmsFallback(
        emergencyId: String,
        timeoutSeconds: Int
    ) {
        val waitMs = timeoutSeconds.coerceIn(10, 120) * 1000L
        applicationScope.launch(Dispatchers.IO) {
            delay(waitMs)
            if (!autoFallbackTriggeredIds.add(emergencyId)) return@launch

            val emergency = database.emergencyDao().getEmergencyById(emergencyId) ?: return@launch
            if (emergency.status == EmergencyStatus.RESOLVED.name) return@launch
            val ageMs = System.currentTimeMillis() - emergency.createdAt
            if (ageMs > MAX_FALLBACK_AGE_MS) return@launch

            val settings = preferences.getSnapshot()
            if (!settings.autoRecipientSmsFallbackEnabled) return@launch
            if (!connectivityMonitor.hasSendSmsPermission()) return@launch
            if (!connectivityMonitor.evaluateCurrentState().simStatus.cellularServiceAvailable) return@launch

            // In Local Prototype Mode, check fresh server acknowledgement counts before falling back
            if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE) {
                val (_, summaries) = fetchLocalAckSummaries()
                val summary = summaries[emergencyId]
                if (summary != null && summary.registeredStudents > 0 && summary.awaitingResponse <= 0) {
                    return@launch
                }
            }

            // Bounded single-SMS per unconfirmed consenting recipient using the SAME emergencyId
            sendSmsFallbackForUnconfirmed(emergencyId)
        }
    }

    /**
     * Trigger SMS fallback specifically for unconfirmed recipients of an existing active alert
     * (e.g., when online push receipts haven't arrived after timeout or when retrying a queued alert).
     */
    suspend fun sendSmsFallbackForUnconfirmed(emergencyId: String): BroadcastExecutionResult {
        val emergency = database.emergencyDao().getEmergencyById(emergencyId)
            ?: return BroadcastExecutionResult.Blocked("Emergency $emergencyId not found.")
        if (emergency.status == EmergencyStatus.RESOLVED.name) {
            return BroadcastExecutionResult.Blocked("Emergency $emergencyId is already resolved (All Clear).")
        }
        val settings = preferences.getSnapshot()
        val allRecipients = database.recipientDao().getAllRecipientsOnce()
        val existingLogs = database.deliveryLogDao().getLogsForEmergencyOnce(emergencyId)
        val existingAcks = database.acknowledgementDao().getAcknowledgementsForEmergencyOnce(emergencyId)

        val confirmedIds = existingLogs
            .filter {
                it.status == DeliveryStatus.PUSH_RECEIPT_CONFIRMED.name ||
                    it.status == DeliveryStatus.SMS_SENT.name ||
                    it.status == DeliveryStatus.SMS_DELIVERED_CONFIRMED.name ||
                    it.status == DeliveryStatus.SENDING.name
            }
            .map { it.recipientId }
            .toMutableSet()
        existingAcks.forEach { ack ->
            confirmedIds.add(ack.userId)
        }

        val eligibleUnconfirmed = EmergencyMessageComposer.filterSmsEligibleRecipients(
            allRecipients = allRecipients,
            targetZones = emergency.zoneList(),
            isPrototypeMode = settings.isPrototypeMode
        ).filter { rec ->
            rec.recipientId !in confirmedIds &&
                existingAcks.none { it.userName.equals(rec.name, ignoreCase = true) }
        }

        if (eligibleUnconfirmed.isEmpty()) {
            return BroadcastExecutionResult.Blocked("No unconfirmed consenting recipients with valid +91 numbers remaining.")
        }

        val smsBody = EmergencyMessageComposer.composeEmergencySms(
            emergencyId = emergency.emergencyId,
            emergencyType = EmergencyType.fromCode(emergency.emergencyType),
            targetZones = emergency.zoneList(),
            instructions = emergency.instructions,
            isPrototypeMode = settings.isPrototypeMode,
            timestampMillis = System.currentTimeMillis(),
            smsAuthKey = credentialStore.getSmsAuthKey()
        )

        val outcome = smsManager.sendEmergencySmsBatch(
            emergencyId = emergency.emergencyId,
            recipients = eligibleUnconfirmed,
            messageBody = smsBody,
            tagSuffix = "FALLBACK"
        )

        return when (outcome) {
            is SmsDispatchOutcome.Initiated -> {
                database.emergencyDao().updateStatus(emergencyId, EmergencyStatus.ACTIVE.name)
                if (outcome.dispatchedCount > 0) {
                    preferences.setLastCommunicationChannelUsed(EmergencyChannelFormatter.LABEL_SIM_SMS)
                }
                BroadcastExecutionResult.Dispatched(
                    emergencyId = emergencyId,
                    operatingMode = OperatingMode.OFFLINE_CELLULAR_SMS,
                    summary = "SMS fallback initiated for ${outcome.dispatchedCount} unconfirmed recipient(s) (ID $emergencyId)."
                )
            }
            is SmsDispatchOutcome.PermissionRequired -> BroadcastExecutionResult.Dispatched(
                emergencyId = emergencyId,
                operatingMode = OperatingMode.OFFLINE_CELLULAR_SMS,
                summary = outcome.message,
                requiresManualSmsFallback = true,
                manualSmsPhones = eligibleUnconfirmed.map { it.phoneNumber },
                manualSmsBody = smsBody
            )
            is SmsDispatchOutcome.Unavailable -> BroadcastExecutionResult.Blocked(outcome.reason)
        }
    }

    // --- All-Clear Resolution ---

    suspend fun resolveEmergency(
        emergencyId: String,
        resolvedBy: String,
        sendSmsFallbackIfOffline: Boolean
    ): BroadcastExecutionResult {
        val emergency = database.emergencyDao().getEmergencyById(emergencyId)
            ?: return BroadcastExecutionResult.Blocked("Emergency not found.")
        val now = System.currentTimeMillis()
        database.emergencyDao().updateStatus(emergencyId, EmergencyStatus.RESOLVED.name, resolvedAt = now)

        val settings = preferences.getSnapshot()
        val conn = connectivityMonitor.evaluateCurrentState()

        var cloudSynced = false
        var localSummary: String? = null

        if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE) {
            val code = credentialStore.getLocalPairingCode().orEmpty()
            if (settings.localServerIp.isNotBlank() && code.isNotBlank()) {
                val (ok, msg) = localBackendClient.resolveAlert(
                    rawIp = settings.localServerIp,
                    port = settings.localServerPort,
                    pairingCode = code,
                    incidentId = emergencyId,
                    resolvedBy = resolvedBy,
                    resolvedAt = now
                )
                cloudSynced = ok
                localSummary = msg
            }
        } else {
            val api = if (conn.isInternetAvailable && isCognitoAuthenticated(settings)) {
                awsClientManager.getApiService(settings.awsApiBaseUrl)
            } else {
                null
            }
            if (api != null) {
                try {
                    val resp = api.resolveEmergency(
                        emergencyId,
                        ResolveEmergencyRequest(emergencyId, resolvedBy, now)
                    )
                    cloudSynced = resp.isSuccessful
                } catch (_: Exception) {
                    cloudSynced = false
                }
            }
        }

        if (!cloudSynced && settings.backendMode == BackendMode.AWS_CLOUD) {
            val payload = JSONObject().apply {
                put("emergencyId", emergencyId)
                put("resolvedBy", resolvedBy)
                put("resolvedAt", now)
            }.toString()
            enqueueSync("RESOLVE_EMERGENCY", emergencyId, payload)
        }

        if (sendSmsFallbackIfOffline && conn.simStatus.cellularServiceAvailable) {
            val smsRecipients = EmergencyMessageComposer.filterSmsEligibleRecipients(
                allRecipients = database.recipientDao().getAllRecipientsOnce(),
                targetZones = emergency.zoneList(),
                isPrototypeMode = settings.isPrototypeMode
            )
            if (smsRecipients.isNotEmpty()) {
                val allClearSms = EmergencyMessageComposer.composeAllClearSms(
                    emergencyId = emergencyId,
                    emergencyType = EmergencyType.fromCode(emergency.emergencyType),
                    targetZones = emergency.zoneList(),
                    isPrototypeMode = settings.isPrototypeMode,
                    timestampMillis = now,
                    smsAuthKey = credentialStore.getSmsAuthKey()
                )
                smsManager.sendEmergencySmsBatch(
                    emergencyId = emergencyId,
                    recipients = smsRecipients,
                    messageBody = allClearSms,
                    tagSuffix = "ALL_CLEAR"
                )
            }
        }

        val syncText = when {
            localSummary != null && cloudSynced -> localSummary
            cloudSynced -> "All-Clear pushed via AWS."
            settings.backendMode == BackendMode.LOCAL_PROTOTYPE -> "All-Clear saved locally (local server unreachable)."
            else -> "All-Clear saved locally & queued for AWS sync."
        }
        return BroadcastExecutionResult.Dispatched(
            emergencyId = emergencyId,
            operatingMode = conn.operatingMode,
            summary = "Emergency $emergencyId declared ALL CLEAR. $syncText"
        )
    }

    // --- Student & Faculty Safety Acknowledgements ---

    suspend fun acknowledgeSafe(
        emergencyId: String,
        userId: String,
        userName: String
    ): Pair<AcknowledgementEntity, LocalIncidentAckSummary?> {
        // Immediately stop any active emergency alarm when user acknowledges safety
        alertSoundManager.stopActiveAlarm()
        val now = System.currentTimeMillis()
        val cleanId = emergencyId.trim().uppercase()
        val ackId = "ack_${cleanId}_$userId"
        val settings = preferences.getSnapshot()
        val conn = connectivityMonitor.evaluateCurrentState()

        var syncStatus = SyncStatus.PENDING.name
        var localSummary: LocalIncidentAckSummary? = null

        if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE) {
            val code = credentialStore.getLocalPairingCode().orEmpty()
            if (settings.localServerIp.isNotBlank() && code.isNotBlank()) {
                val deviceId = preferences.getOrCreateLocalDeviceId()
                localSummary = localBackendClient.acknowledgeAlert(
                    rawIp = settings.localServerIp,
                    port = settings.localServerPort,
                    pairingCode = code,
                    incidentId = cleanId,
                    deviceId = deviceId,
                    userName = userName,
                    acknowledgedAt = now
                )
                if (localSummary != null) {
                    syncStatus = SyncStatus.SYNCED.name
                }
            }
        } else {
            val api = if (conn.isInternetAvailable && isCognitoAuthenticated(settings)) {
                awsClientManager.getApiService(settings.awsApiBaseUrl)
            } else {
                null
            }
            if (api != null) {
                try {
                    val resp = api.acknowledgeSafe(
                        cleanId,
                        AcknowledgeSafeRequest(
                            acknowledgementId = ackId,
                            emergencyId = cleanId,
                            userId = userId,
                            userName = userName,
                            status = "SAFE",
                            acknowledgedAt = now
                        )
                    )
                    if (resp.isSuccessful) {
                        syncStatus = SyncStatus.SYNCED.name
                    }
                } catch (_: Exception) {
                    syncStatus = SyncStatus.PENDING.name
                }
            }
        }

        val ack = AcknowledgementEntity(
            acknowledgementId = ackId,
            emergencyId = cleanId,
            userId = userId,
            userName = userName,
            status = "SAFE",
            acknowledgedAt = now,
            syncStatus = syncStatus
        )
        database.acknowledgementDao().upsertAcknowledgement(ack)

        if (syncStatus != SyncStatus.SYNCED.name && settings.backendMode == BackendMode.AWS_CLOUD) {
            val payload = JSONObject().apply {
                put("acknowledgementId", ack.acknowledgementId)
                put("emergencyId", ack.emergencyId)
                put("userId", ack.userId)
                put("userName", ack.userName)
                put("status", ack.status)
                put("acknowledgedAt", ack.acknowledgedAt)
            }.toString()
            enqueueSync("ACKNOWLEDGE_SAFE", ack.acknowledgementId, payload)
        }

        return ack to localSummary
    }

    /**
     * Optional return-SMS safety acknowledgement sent by a Student/Faculty device when offline.
     * Requires explicit user consent, authorized Admin +91 number, configured Offline SMS Auth Key,
     * and SEND_SMS permission. Strictly deduplicated once per incident ID to prevent loops/charges.
     */
    suspend fun sendStudentSafeAckViaSms(
        emergencyId: String,
        userId: String,
        userName: String
    ): Result<String> = withContext(Dispatchers.IO) {
        alertSoundManager.stopActiveAlarm()
        val settings = preferences.getSnapshot()
        if (!settings.studentSmsAckConsent) {
            return@withContext Result.failure(
                IllegalStateException("Enable 'Return Safe SMS Consent' in Settings -> Offline SMS Security first.")
            )
        }
        val adminPhone = settings.authorizedAdminPhones
            .mapNotNull { PhoneNumberValidator.normalizeIndianPhone(it) }
            .firstOrNull()
            ?: return@withContext Result.failure(
                IllegalStateException("Configure an Authorized Admin +91 phone number in Settings -> Offline SMS Security first.")
            )
        val authKey = credentialStore.getSmsAuthKey()
            ?: return@withContext Result.failure(
                IllegalStateException("Configure the shared Offline SMS Auth Key in Settings -> Offline SMS Security first.")
            )

        val cleanId = emergencyId.trim().uppercase()
        val now = System.currentTimeMillis()
        val smsBody = SentraSmsAuthenticator.composeSignedSafeAckSms(
            emergencyId = cleanId,
            senderName = userName,
            authKey = authKey,
            timestampMillis = now
        ) ?: return@withContext Result.failure(IllegalStateException("Unable to compose authenticated Safe ACK SMS."))

        when (val outcome = smsManager.sendReturnSafeAckSms(cleanId, adminPhone, smsBody)) {
            is SmsDispatchOutcome.Initiated -> {
                val ackId = "ack_${cleanId}_$userId"
                database.acknowledgementDao().upsertAcknowledgement(
                    AcknowledgementEntity(
                        acknowledgementId = ackId,
                        emergencyId = cleanId,
                        userId = userId,
                        userName = userName,
                        status = "SAFE",
                        acknowledgedAt = now,
                        syncStatus = SyncStatus.SMS_CONFIRMED.name
                    )
                )
                if (outcome.dispatchedCount > 0) {
                    preferences.setLastCommunicationChannelUsed(EmergencyChannelFormatter.LABEL_SIM_SMS)
                    Result.success("Authenticated Safe SMS sent to Admin (${PhoneNumberValidator.maskForLog(adminPhone)}).")
                } else {
                    Result.success("Safe SMS already sent for alert $cleanId (duplicate prevented).")
                }
            }
            is SmsDispatchOutcome.PermissionRequired -> Result.failure(IllegalStateException(outcome.message))
            is SmsDispatchOutcome.Unavailable -> Result.failure(IllegalStateException(outcome.reason))
        }
    }

    // --- Incoming Verified SIM SMS Handling ---

    suspend fun handleIncomingVerifiedSmsEmergency(
        verified: SentraSmsAuthenticator.VerifiedSmsResult.EmergencyAlert
    ): Boolean = withContext(Dispatchers.IO) {
        val maskedSender = PhoneNumberValidator.maskForLog(verified.senderPhone)
        preferences.setLastSentraSmsReceivedSummary(
            "Verified Alert ${verified.emergencyId} (${verified.emergencyType.displayName}) from $maskedSender"
        )
        preferences.setLastCommunicationChannelUsed(EmergencyChannelFormatter.LABEL_SIM_SMS)

        val entity = EmergencyEntity(
            emergencyId = verified.emergencyId,
            emergencyType = verified.emergencyType.code,
            severity = verified.emergencyType.defaultSeverity.name,
            instructions = "Offline SIM SMS alert from Campus Admin for ${verified.location}. Follow official campus safety instructions immediately.",
            createdAt = verified.timestampEpochSec * 1000L,
            createdBy = "Campus Admin (SIM SMS)",
            status = EmergencyStatus.ACTIVE.name,
            targetZones = verified.location,
            deliveryMode = OperatingMode.OFFLINE_CELLULAR_SMS.name,
            isPrototypeTest = verified.isPrototypeTest
        )
        dispatchIncomingEmergencyAlert(
            entity = entity,
            title = "SENTRA Emergency (SIM SMS): ${verified.emergencyType.displayName}",
            body = "${verified.location} · Alert ID ${verified.emergencyId}",
            reportAwsReceipt = false
        )
    }

    suspend fun handleIncomingVerifiedSmsAllClear(
        verified: SentraSmsAuthenticator.VerifiedSmsResult.AllClear
    ) = withContext(Dispatchers.IO) {
        val maskedSender = PhoneNumberValidator.maskForLog(verified.senderPhone)
        preferences.setLastSentraSmsReceivedSummary(
            "Verified All Clear ${verified.emergencyId} from $maskedSender"
        )
        dispatchIncomingAllClearAlert(
            emergencyId = verified.emergencyId,
            resolvedAt = verified.timestampEpochSec * 1000L,
            title = "SENTRA All Clear (SIM SMS)",
            body = "${verified.emergencyType.displayName} at ${verified.location} resolved."
        )
    }

    suspend fun handleIncomingVerifiedSmsAck(
        verified: SentraSmsAuthenticator.VerifiedSmsResult.SafeAck
    ) = withContext(Dispatchers.IO) {
        val settings = preferences.getSnapshot()
        if (!settings.lastSessionRole.equals(UserRole.ADMIN.name, ignoreCase = true)) {
            return@withContext
        }
        val emergency = database.emergencyDao().getEmergencyById(verified.emergencyId) ?: return@withContext
        if ((System.currentTimeMillis() - emergency.createdAt) > STALE_EMERGENCY_EXPIRATION_MS) {
            preferences.setLastSentraSmsReceivedSummary(
                "Ignored expired Safe ACK SMS for ${verified.emergencyId}"
            )
            return@withContext
        }

        val matchingRecipient = database.recipientDao().getAllRecipientsOnce().firstOrNull { rec ->
            rec.smsConsent && PhoneNumberValidator.normalizeIndianPhone(rec.phoneNumber) == verified.senderPhone
        } ?: return@withContext

        val ackId = "ack_${verified.emergencyId}_sms_${matchingRecipient.recipientId}"
        val ack = AcknowledgementEntity(
            acknowledgementId = ackId,
            emergencyId = verified.emergencyId,
            userId = matchingRecipient.recipientId,
            userName = matchingRecipient.name.ifBlank { verified.senderName },
            status = "SAFE",
            acknowledgedAt = verified.timestampEpochSec * 1000L,
            syncStatus = SyncStatus.SMS_CONFIRMED.name
        )
        database.acknowledgementDao().upsertAcknowledgement(ack)
        preferences.setLastSentraSmsReceivedSummary(
            "Verified Safe ACK (${verified.emergencyId}) from ${ack.userName} via SIM SMS"
        )
    }

    // --- Incoming FCM Push Handling ---

    suspend fun handleIncomingEmergencyPush(entity: EmergencyEntity): Boolean {
        val rowId = database.emergencyDao().insertEmergencyIfAbsent(entity)
        if (rowId == -1L) return false // Duplicate push ignored

        val settings = preferences.getSnapshot()
        val userId = settings.lastSessionUserId.ifBlank { "device_user" }
        val api = if (isCognitoAuthenticated(settings)) {
            awsClientManager.getApiService(settings.awsApiBaseUrl)
        } else {
            null
        }
        val now = System.currentTimeMillis()
        if (api != null) {
            try {
                val resp = api.reportReceipt(
                    entity.emergencyId,
                    ReceiptEventRequest(entity.emergencyId, userId, now, DeliveryChannel.CLOUD_PUSH.name)
                )
                if (!resp.isSuccessful) {
                    val payload = JSONObject().apply {
                        put("emergencyId", entity.emergencyId)
                        put("userId", userId)
                        put("receivedAt", now)
                    }.toString()
                    enqueueSync("DELIVERY_RECEIPT", "${entity.emergencyId}_$userId", payload)
                }
            } catch (_: Exception) {
                val payload = JSONObject().apply {
                    put("emergencyId", entity.emergencyId)
                    put("userId", userId)
                    put("receivedAt", now)
                }.toString()
                enqueueSync("DELIVERY_RECEIPT", "${entity.emergencyId}_$userId", payload)
            }
        }
        return true
    }

    suspend fun handleIncomingAllClearPush(emergencyId: String, resolvedAt: Long) {
        alertSoundManager.stopActiveAlarm()
        val existing = database.emergencyDao().getEmergencyById(emergencyId)
        if (existing != null) {
            database.emergencyDao().updateStatus(emergencyId, EmergencyStatus.RESOLVED.name, resolvedAt)
        }
    }

    /**
     * Unified incoming emergency handler shared by Firebase Cloud Messaging and Local Wi-Fi WebSocket.
     * Guarantees strict per-emergencyId deduplication so receiving the same incident over both channels,
     * reconnecting, rotating screens, or loading history triggers the alarm at most once, and guarantees
     * in-app audio and system notification sound never play simultaneously.
     */
    suspend fun dispatchIncomingEmergencyAlert(
        entity: EmergencyEntity,
        title: String,
        body: String,
        reportAwsReceipt: Boolean = false
    ): Boolean {
        val inserted = if (reportAwsReceipt) {
            handleIncomingEmergencyPush(entity)
        } else {
            database.emergencyDao().insertEmergencyIfAbsent(entity) != -1L
        }

        preferences.setLastCommunicationChannelUsed(
            EmergencyChannelFormatter.toDisplayLabel(entity.deliveryMode)
        )

        val claimedForSound = alertSoundManager.tryClaimEmergencyAlert(entity.emergencyId)
        if (!claimedForSound) {
            return inserted
        }

        val settings = preferences.getSnapshot()
        val isForeground = alertSoundManager.isAppInForeground()
        if (isForeground) {
            alertSoundManager.triggerForegroundEmergencyAlarm(
                emergencyId = entity.emergencyId,
                alarmEnabled = settings.emergencyAlarmEnabled,
                vibrationEnabled = settings.vibrationEnabled
            )
            // Post silent visual status-bar record only so OS notification sound never overlaps in-app alarm
            SentraNotificationHelper.showEmergencyNotification(
                context = context,
                emergencyId = entity.emergencyId,
                title = title,
                body = body,
                isAllClear = false,
                alarmEnabled = false,
                vibrationEnabled = false,
                suppressSystemSoundAndVibration = true
            )
        } else {
            SentraNotificationHelper.showEmergencyNotification(
                context = context,
                emergencyId = entity.emergencyId,
                title = title,
                body = body,
                isAllClear = false,
                alarmEnabled = settings.emergencyAlarmEnabled,
                vibrationEnabled = settings.vibrationEnabled,
                suppressSystemSoundAndVibration = false
            )
        }
        return true
    }

    /**
     * Unified incoming All Clear handler shared by Firebase Cloud Messaging and Local Wi-Fi WebSocket.
     * Stops any active emergency alarm immediately and plays only the short All Clear confirmation sound.
     */
    suspend fun dispatchIncomingAllClearAlert(
        emergencyId: String,
        resolvedAt: Long,
        title: String,
        body: String
    ) {
        alertSoundManager.stopActiveAlarm()
        handleIncomingAllClearPush(emergencyId, resolvedAt)

        val claimed = alertSoundManager.tryClaimAllClearAlert(emergencyId)
        if (!claimed) return

        val settings = preferences.getSnapshot()
        val isForeground = alertSoundManager.isAppInForeground()
        if (isForeground) {
            alertSoundManager.handleForegroundAllClear(
                emergencyId = emergencyId,
                alarmEnabled = settings.emergencyAlarmEnabled
            )
            SentraNotificationHelper.showEmergencyNotification(
                context = context,
                emergencyId = emergencyId,
                title = title,
                body = body,
                isAllClear = true,
                alarmEnabled = false,
                vibrationEnabled = false,
                suppressSystemSoundAndVibration = true
            )
        } else {
            SentraNotificationHelper.showEmergencyNotification(
                context = context,
                emergencyId = emergencyId,
                title = title,
                body = body,
                isAllClear = true,
                alarmEnabled = settings.emergencyAlarmEnabled,
                vibrationEnabled = settings.vibrationEnabled,
                suppressSystemSoundAndVibration = false
            )
        }
    }

    /**
     * Registers the current authenticated Cognito device and its live FCM token with AWS
     * immediately via POST /devices/register, falling back to the WorkManager sync queue
     * if temporarily offline. Local Demo Mode sessions never transmit tokens to AWS.
     */
    suspend fun registerDeviceWithBackend(
        userId: String,
        fcmToken: String,
        role: String,
        campusZone: String
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanToken = fcmToken.trim()
        if (cleanToken.isBlank() || userId.isBlank()) return@withContext false

        preferences.setFcmToken(cleanToken)
        database.userDao().updateFcmToken(userId, cleanToken)

        val settings = preferences.getSnapshot()
        if (!isCognitoAuthenticated(settings)) return@withContext false

        val api = awsClientManager.getApiService(settings.awsApiBaseUrl) ?: return@withContext false
        val registered = try {
            val resp = withTimeoutOrNull(CLOUD_DISPATCH_TIMEOUT_MS) {
                api.registerDevice(
                    DeviceRegistrationRequest(
                        userId = userId,
                        fcmToken = cleanToken,
                        role = role,
                        campusZone = campusZone
                    )
                )
            }
            resp != null && resp.isSuccessful
        } catch (_: Exception) {
            false
        }

        if (!registered) {
            val payload = JSONObject().apply {
                put("userId", userId)
                put("fcmToken", cleanToken)
                put("role", role)
                put("campusZone", campusZone)
            }.toString()
            enqueueSync("REGISTER_DEVICE", userId, payload)
        }
        registered
    }

    /**
     * Best-effort device token deactivation on sign-out BEFORE Cognito tokens are wiped,
     * preventing signed-out or switched accounts from receiving alerts for the previous user.
     */
    suspend fun unregisterDeviceFromBackend() = withContext(Dispatchers.IO) {
        val settings = preferences.getSnapshot()
        if (!isCognitoAuthenticated(settings)) return@withContext
        val api = awsClientManager.getApiService(settings.awsApiBaseUrl) ?: return@withContext
        runCatching {
            withTimeoutOrNull(4_000L) {
                api.unregisterDevice()
            }
        }
    }

    suspend fun handleIncomingLocalWebSocketAlert(
        entity: EmergencyEntity,
        title: String,
        body: String
    ): Boolean {
        return dispatchIncomingEmergencyAlert(
            entity = entity,
            title = title,
            body = body,
            reportAwsReceipt = false
        )
    }

    suspend fun handleIncomingLocalAllClear(
        emergencyId: String,
        resolvedAt: Long,
        title: String,
        body: String
    ) {
        dispatchIncomingAllClearAlert(
            emergencyId = emergencyId,
            resolvedAt = resolvedAt,
            title = title,
            body = body
        )
    }

    suspend fun onFcmTokenRefreshed(token: String) {
        preferences.setFcmToken(token)
        val settings = preferences.getSnapshot()
        if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE && settings.localServerIp.isNotBlank()) {
            val code = credentialStore.getLocalPairingCode().orEmpty()
            if (code.isNotBlank()) {
                val deviceId = preferences.getOrCreateLocalDeviceId()
                localBackendClient.registerDevice(
                    rawIp = settings.localServerIp,
                    port = settings.localServerPort,
                    pairingCode = code,
                    deviceId = deviceId,
                    userName = settings.lastSessionUserName.ifBlank { "SENTRA Device" },
                    campusZone = settings.lastSessionZone,
                    fcmToken = token
                )
            }
        }
        if (settings.lastSessionUserId.isNotBlank()) {
            registerDeviceWithBackend(
                userId = settings.lastSessionUserId,
                fcmToken = token,
                role = settings.lastSessionRole,
                campusZone = settings.lastSessionZone
            )
        }
    }

    suspend fun upsertCurrentUser(user: UserEntity) {
        database.userDao().upsertUser(user)
    }

    // --- Synchronization Queue ---

    private suspend fun queueEmergencyForSync(emergency: EmergencyEntity) {
        val payload = JSONObject().apply {
            put("emergencyId", emergency.emergencyId)
            put("emergencyType", emergency.emergencyType)
            put("severity", emergency.severity)
            put("instructions", emergency.instructions)
            put("targetZones", JSONArray(emergency.zoneList()))
            put("createdBy", emergency.createdBy)
            put("createdAt", emergency.createdAt)
            put("deliveryMode", emergency.deliveryMode)
            put("isPrototypeTest", emergency.isPrototypeTest)
        }.toString()
        enqueueSync("CREATE_EMERGENCY", emergency.emergencyId, payload)
    }

    private suspend fun enqueueSync(operationType: String, entityId: String, payload: String) {
        // Deterministic operationId prevents duplicate sync operations for the same entity & action
        val operationId = "${operationType}_$entityId"
        database.pendingSyncDao().upsertOperation(
            PendingSyncEntity(
                operationId = operationId,
                operationType = operationType,
                entityId = entityId,
                payload = payload,
                retryCount = 0,
                lastAttempt = null,
                syncStatus = SyncStatus.PENDING.name
            )
        )
        SyncWorker.enqueue(context)
    }

    suspend fun processPendingSyncQueue(): Boolean = withContext(Dispatchers.IO) {
        val settings = preferences.getSnapshot()
        if (!isCognitoAuthenticated(settings)) return@withContext false
        val api = awsClientManager.getApiService(settings.awsApiBaseUrl) ?: return@withContext true
        val rawUnsynced = database.pendingSyncDao().getUnsyncedOperations()
        if (rawUnsynced.isEmpty()) return@withContext true

        val now = System.currentTimeMillis()
        // Prune synced operations older than 7 days to keep SQLite compact
        database.pendingSyncDao().deleteStaleSyncedOperations(now - SYNC_RETENTION_MS)

        // Filter out expired emergency broadcasts (>24h old) and exhausted retry operations
        val expiredOps = mutableListOf<PendingSyncEntity>()
        val eligibleOps = mutableListOf<PendingSyncEntity>()
        for (op in rawUnsynced) {
            if (isOperationExpiredOrExhausted(op, now)) {
                expiredOps.add(op)
            } else {
                eligibleOps.add(op)
            }
        }

        if (expiredOps.isNotEmpty()) {
            database.withTransaction {
                expiredOps.forEach { op ->
                    database.pendingSyncDao().updateSyncAttempt(
                        op.operationId,
                        SyncStatus.FAILED.name,
                        op.retryCount,
                        now
                    )
                }
            }
        }

        if (eligibleOps.isEmpty()) return@withContext true

        return@withContext try {
            val batchReq = BatchSyncRequest(
                operations = eligibleOps.map {
                    SyncOperationDto(
                        operationId = it.operationId,
                        operationType = it.operationType,
                        entityId = it.entityId,
                        payloadJson = it.payload,
                        createdAt = it.lastAttempt ?: now
                    )
                }
            )
            val resp = withTimeoutOrNull(CLOUD_DISPATCH_TIMEOUT_MS) {
                api.syncPendingOperations(batchReq)
            }
            if (resp != null && resp.isSuccessful) {
                val processed = resp.body()?.processedIds.orEmpty().toSet()
                database.withTransaction {
                    for (op in eligibleOps) {
                        if (op.operationId in processed) {
                            database.pendingSyncDao().updateSyncAttempt(
                                op.operationId,
                                SyncStatus.SYNCED.name,
                                op.retryCount + 1,
                                now
                            )
                            if (op.operationType == "ACKNOWLEDGE_SAFE") {
                                database.acknowledgementDao().updateSyncStatus(op.entityId, SyncStatus.SYNCED.name)
                            }
                        } else {
                            database.pendingSyncDao().updateSyncAttempt(
                                op.operationId,
                                SyncStatus.FAILED.name,
                                op.retryCount + 1,
                                now
                            )
                        }
                    }
                }
                true
            } else {
                database.withTransaction {
                    eligibleOps.forEach { op ->
                        database.pendingSyncDao().updateSyncAttempt(
                            op.operationId,
                            SyncStatus.FAILED.name,
                            op.retryCount + 1,
                            now
                        )
                    }
                }
                false
            }
        } catch (_: Exception) {
            database.withTransaction {
                eligibleOps.forEach { op ->
                    database.pendingSyncDao().updateSyncAttempt(
                        op.operationId,
                        SyncStatus.PENDING.name,
                        op.retryCount + 1,
                        now
                    )
                }
            }
            false
        }
    }

    // --- Prototype Reset & Diagnostic Test SMS ---

    suspend fun sendDiagnosticTestSms(recipient: RecipientEntity): SmsDispatchOutcome {
        val emergencyId = EmergencyMessageComposer.generateEmergencyId()
        val body = EmergencyMessageComposer.composeDiagnosticTestSms(
            emergencyId = emergencyId,
            campusZone = recipient.campusZone,
            smsAuthKey = credentialStore.getSmsAuthKey()
        )
        val outcome = smsManager.sendEmergencySmsBatch(
            emergencyId = emergencyId,
            recipients = listOf(recipient),
            messageBody = body,
            tagSuffix = "DIAG"
        )
        if (outcome is SmsDispatchOutcome.Initiated && outcome.dispatchedCount > 0) {
            preferences.setLastCommunicationChannelUsed(EmergencyChannelFormatter.LABEL_SIM_SMS)
        }
        return outcome
    }

    suspend fun resetPrototypeData() = withContext(Dispatchers.IO) {
        database.withTransaction {
            database.deliveryLogDao().deleteAllLogs()
            database.acknowledgementDao().deleteAllAcknowledgements()
            database.pendingSyncDao().deleteAllPendingSync()
            database.emergencyDao().deleteAllEmergencies()
            database.recipientDao().deleteAllRecipients()
            database.recipientDao().insertRecipientsIfAbsent(SentraDatabase.defaultPrototypeRecipients())
        }
        preferences.setLastSmsResultSummary("Prototype data reset — no SMS sent yet")
        preferences.setLastSentraSmsReceivedSummary("No SENTRA SMS received yet")
        preferences.setLastCommunicationChannelUsed("None yet")
    }

    companion object {
        const val CLOUD_DISPATCH_TIMEOUT_MS = 12_000L
        const val MAX_SYNC_RETRIES = 6
        const val STALE_EMERGENCY_EXPIRATION_MS = 24L * 60L * 60L * 1000L
        const val MAX_FALLBACK_AGE_MS = 15L * 60L * 1000L
        private const val SYNC_RETENTION_MS = 7L * 24L * 60L * 60L * 1000L

        private val CREATED_AT_REGEX = Regex("\"createdAt\"\\s*:\\s*(\\d+)")

        /**
         * Pure helper for checking retry ceiling and stale emergency expiration (>24h).
         * Prevents ancient offline alerts from being erroneously re-broadcast or draining battery.
         */
        fun isOperationExpiredOrExhausted(op: PendingSyncEntity, nowMillis: Long): Boolean {
            if (op.retryCount >= MAX_SYNC_RETRIES) return true
            if (op.operationType == "CREATE_EMERGENCY") {
                val createdAt = CREATED_AT_REGEX.find(op.payload)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                if (createdAt > 0L && (nowMillis - createdAt) > STALE_EMERGENCY_EXPIRATION_MS) {
                    return true
                }
            }
            return false
        }
    }
}
