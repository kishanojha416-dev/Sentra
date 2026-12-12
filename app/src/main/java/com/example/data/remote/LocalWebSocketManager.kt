package com.example.data.remote

import com.example.data.local.EmergencyEntity
import com.example.domain.EmergencyStatus
import com.example.domain.EmergencyType
import com.example.domain.LocalIncidentAckSummary
import com.example.domain.OperatingMode
import com.example.domain.SentraDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

interface LocalWebSocketCallback {
    fun onIncomingEmergency(entity: EmergencyEntity, title: String, body: String)
    fun onIncomingAllClear(emergencyId: String, resolvedAt: Long, title: String, body: String)
    fun onAckSummaryUpdated(summary: LocalIncidentAckSummary)
}

/**
 * Foreground Local Wi-Fi WebSocket manager for SENTRA Local Prototype Mode.
 *
 * Maintains an authenticated WebSocket connection to the local Ubuntu FastAPI server
 * without requiring external internet access. Automatically reconnects with bounded
 * backoff while Local Prototype Mode is active in the foreground.
 */
class LocalWebSocketManager(
    baseOkHttpClient: OkHttpClient,
    private val scope: CoroutineScope
) {
    private val wsClient: OkHttpClient = baseOkHttpClient.newBuilder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val shouldStayConnected = AtomicBoolean(false)
    private val reconnectAttempts = AtomicInteger(0)

    @Volatile
    private var currentSocket: WebSocket? = null

    @Volatile
    private var activeUrl: String? = null

    @Volatile
    private var callback: LocalWebSocketCallback? = null

    private var reconnectJob: Job? = null

    fun connect(
        serverIp: String,
        serverPort: Int,
        pairingCode: String,
        deviceId: String,
        campusZone: String,
        cb: LocalWebSocketCallback
    ) {
        val wsUrl = LocalBackendClient.buildWebSocketUrl(
            rawIpOrUrl = serverIp,
            port = serverPort,
            pairingCode = pairingCode,
            deviceId = deviceId,
            campusZone = campusZone
        )
        if (wsUrl == null || pairingCode.isBlank() || deviceId.isBlank()) {
            disconnect()
            return
        }

        callback = cb
        if (shouldStayConnected.get() && wsUrl == activeUrl && currentSocket != null && _isConnected.value) {
            return
        }

        disconnectInternal()
        shouldStayConnected.set(true)
        activeUrl = wsUrl
        reconnectAttempts.set(0)
        openSocket(wsUrl)
    }

    fun disconnect() {
        shouldStayConnected.set(false)
        activeUrl = null
        disconnectInternal()
    }

    private fun disconnectInternal() {
        reconnectJob?.cancel()
        reconnectJob = null
        runCatching { currentSocket?.close(1000, "Client disconnected") }
        currentSocket = null
        _isConnected.value = false
    }

    private fun openSocket(url: String) {
        val req = Request.Builder().url(url).build()
        currentSocket = wsClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    reconnectAttempts.set(0)
                    _isConnected.value = true
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleMessage(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    _isConnected.value = false
                    currentSocket = null
                    // Code 4401 indicates invalid pairing credential — do not spin reconnect loop
                    if (code != 4401) {
                        scheduleReconnect()
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    _isConnected.value = false
                    currentSocket = null
                    if (response?.code != 401 && response?.code != 403) {
                        scheduleReconnect()
                    }
                }
            }
        )
    }

    private fun scheduleReconnect() {
        if (!shouldStayConnected.get()) return
        val url = activeUrl ?: return
        reconnectJob?.cancel()
        val attempt = reconnectAttempts.incrementAndGet()
        val delayMs = when (attempt) {
            1 -> 3_000L
            2 -> 6_000L
            3 -> 10_000L
            else -> 15_000L
        }
        reconnectJob = scope.launch {
            delay(delayMs)
            if (shouldStayConnected.get() && activeUrl == url && currentSocket == null) {
                openSocket(url)
            }
        }
    }

    private fun handleMessage(rawText: String) {
        val cb = callback ?: return
        val root = runCatching { JSONObject(rawText) }.getOrNull() ?: return
        val type = root.optString("type", "").uppercase()
        val payload = root.optJSONObject("payload") ?: return

        when (type) {
            "EMERGENCY" -> {
                val now = System.currentTimeMillis()
                val emergencyId = payload.optString("emergencyId").trim()
                if (emergencyId.isBlank()) return
                val emType = EmergencyType.fromCode(payload.optString("emergencyType", EmergencyType.OTHER.code))
                val targetZones = payload.optString("targetZones").ifBlank { SentraDefaults.ENTIRE_CAMPUS_ZONE }
                val instructions = payload.optString("instructions")
                    .ifBlank { "[SENTRA TEST] Campus emergency alert received over Local Wi-Fi." }
                val title = payload.optString("title")
                    .ifBlank { "[SENTRA TEST] SENTRA ALERT: ${emType.displayName} ($targetZones)" }

                val entity = EmergencyEntity(
                    emergencyId = emergencyId,
                    emergencyType = emType.code,
                    severity = payload.optString("severity").ifBlank { emType.defaultSeverity.name },
                    instructions = instructions,
                    createdAt = payload.optString("createdAt").toLongOrNull() ?: now,
                    createdBy = payload.optString("createdBy").ifBlank { "Campus Admin (Local Wi-Fi)" },
                    status = EmergencyStatus.ACTIVE.name,
                    targetZones = targetZones,
                    deliveryMode = OperatingMode.LOCAL_WIFI.name,
                    isPrototypeTest = true
                )
                cb.onIncomingEmergency(entity, title, "$instructions [ID: $emergencyId]")
            }

            "ALL_CLEAR" -> {
                val emergencyId = payload.optString("emergencyId").trim()
                if (emergencyId.isBlank()) return
                val resolvedAt = payload.optString("createdAt").toLongOrNull() ?: System.currentTimeMillis()
                val title = payload.optString("title").ifBlank { "[SENTRA TEST] ALL CLEAR — Alert $emergencyId" }
                val body = payload.optString("instructions").ifBlank { "Campus administrator has declared All Clear." }
                cb.onIncomingAllClear(emergencyId, resolvedAt, title, body)
            }

            "ACK_UPDATE" -> {
                val incidentId = payload.optString("incidentId").trim()
                if (incidentId.isBlank()) return
                cb.onAckSummaryUpdated(
                    LocalIncidentAckSummary(
                        incidentId = incidentId,
                        registeredStudents = payload.optInt("registeredStudents", 0),
                        acknowledgedSafe = payload.optInt("acknowledgedSafe", 0),
                        awaitingResponse = payload.optInt("awaitingResponse", 0)
                    )
                )
            }

            "CONNECTED" -> {
                // Hydrate any currently active local alerts upon WebSocket reconnect
                val activeArr = payload.optJSONArray("activeAlerts") ?: return
                for (i in 0 until activeArr.length()) {
                    val obj = activeArr.optJSONObject(i) ?: continue
                    val incidentId = obj.optString("incidentId").trim()
                    if (incidentId.isBlank()) continue
                    val zonesArr = obj.optJSONArray("targetZones")
                    val zones = if (zonesArr != null && zonesArr.length() > 0) {
                        (0 until zonesArr.length()).mapNotNull { idx ->
                            zonesArr.optString(idx).takeIf { it.isNotBlank() }
                        }.joinToString(", ")
                    } else {
                        SentraDefaults.ENTIRE_CAMPUS_ZONE
                    }
                    val emType = EmergencyType.fromCode(obj.optString("emergencyType", EmergencyType.OTHER.code))
                    val instructions = obj.optString("instructions")
                    val entity = EmergencyEntity(
                        emergencyId = incidentId,
                        emergencyType = emType.code,
                        severity = obj.optString("severity").ifBlank { emType.defaultSeverity.name },
                        instructions = instructions,
                        createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                        createdBy = obj.optString("createdBy", "Campus Admin"),
                        status = EmergencyStatus.ACTIVE.name,
                        targetZones = zones,
                        deliveryMode = OperatingMode.LOCAL_WIFI.name,
                        isPrototypeTest = true
                    )
                    cb.onIncomingEmergency(
                        entity,
                        "[SENTRA TEST] SENTRA ALERT: ${emType.displayName} ($zones)",
                        "$instructions [ID: $incidentId]"
                    )
                    cb.onAckSummaryUpdated(
                        LocalIncidentAckSummary(
                            incidentId = incidentId,
                            registeredStudents = obj.optInt("registeredStudents", 0),
                            acknowledgedSafe = obj.optInt("acknowledgedSafe", 0),
                            awaitingResponse = obj.optInt("awaitingResponse", 0)
                        )
                    )
                }
            }
        }
    }
}
