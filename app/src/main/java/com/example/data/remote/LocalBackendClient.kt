package com.example.data.remote

import com.example.domain.LocalIncidentAckSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class LocalHealthResult(
    val reachable: Boolean,
    val firebaseReady: Boolean = false,
    val firebaseProjectId: String = "",
    val firebaseStatus: String = "",
    val registeredDevices: Int = 0,
    val registeredStudents: Int = 0,
    val maxTestDevices: Int = 5,
    val activeWsConnections: Int = 0,
    val error: String? = null
)

data class LocalRegisterResult(
    val success: Boolean,
    val role: String = "",
    val registeredDevices: Int = 0,
    val registeredStudents: Int = 0,
    val maxTestDevices: Int = 5,
    val message: String = ""
)

data class LocalCreateAlertResult(
    val accepted: Boolean,
    val incidentId: String = "",
    val deliveryChannel: String = "",
    val targetedStudentsCount: Int = 0,
    val fcmAcceptedCount: Int = 0,
    val fcmFailedCount: Int = 0,
    val wsDeliveredCount: Int = 0,
    val message: String = "",
    val httpCode: Int = 0
)

data class LocalAlertRecord(
    val incidentId: String,
    val emergencyType: String,
    val severity: String,
    val targetZones: List<String>,
    val instructions: String,
    val createdBy: String,
    val createdAt: Long,
    val status: String,
    val resolvedAt: Long?,
    val dispatchChannel: String,
    val isPrototypeTest: Boolean,
    val registeredStudents: Int,
    val acknowledgedSafe: Int,
    val awaitingResponse: Int
)

/**
 * Isolated HTTP client for SENTRA Local Prototype Mode (FastAPI on local Ubuntu laptop).
 *
 * Security boundaries:
 * - Completely isolated from AWS API Gateway and Amazon Cognito credentials.
 * - Restricts cleartext HTTP/WS strictly to private RFC1918 LAN IPv4 addresses or .local hosts
 *   (or HTTPS if an explicit https:// URL is provided). Never sends pairing codes over cleartext
 *   to public internet addresses.
 */
class LocalBackendClient(
    baseOkHttpClient: OkHttpClient
) {
    private val client: OkHttpClient = baseOkHttpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun checkHealth(rawIp: String, port: Int): LocalHealthResult = withContext(Dispatchers.IO) {
        val baseUrl = buildHttpBaseUrl(rawIp, port)
            ?: return@withContext LocalHealthResult(
                reachable = false,
                error = "Enter a valid private LAN IP (e.g., 192.168.1.42)"
            )
        try {
            val req = Request.Builder()
                .url("$baseUrl/health")
                .get()
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext LocalHealthResult(reachable = false, error = "Server returned HTTP ${resp.code}")
                }
                val json = JSONObject(bodyStr)
                LocalHealthResult(
                    reachable = json.optString("status").equals("OK", ignoreCase = true),
                    firebaseReady = json.optBoolean("firebaseReady", false),
                    firebaseProjectId = json.optString("firebaseProjectId", ""),
                    firebaseStatus = json.optString("firebaseStatus", ""),
                    registeredDevices = json.optInt("registeredDevices", 0),
                    registeredStudents = json.optInt("registeredStudents", 0),
                    maxTestDevices = json.optInt("maxTestDevices", 5),
                    activeWsConnections = json.optInt("activeWsConnections", 0)
                )
            }
        } catch (e: Exception) {
            LocalHealthResult(reachable = false, error = e.localizedMessage ?: "Local server unreachable")
        }
    }

    suspend fun registerDevice(
        rawIp: String,
        port: Int,
        pairingCode: String,
        deviceId: String,
        userName: String,
        campusZone: String,
        fcmToken: String
    ): LocalRegisterResult = withContext(Dispatchers.IO) {
        val baseUrl = buildHttpBaseUrl(rawIp, port)
            ?: return@withContext LocalRegisterResult(false, message = "Invalid private LAN server IP")
        if (pairingCode.isBlank()) {
            return@withContext LocalRegisterResult(false, message = "Enter Admin or Student pairing code from laptop terminal.")
        }
        try {
            val payload = JSONObject().apply {
                put("deviceId", deviceId)
                put("userName", userName)
                put("campusZone", campusZone)
                put("fcmToken", fcmToken)
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/devices/register")
                .post(payload.toRequestBody(jsonMediaType))
                .header("X-Sentra-Pairing-Code", pairingCode.trim())
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                if (!resp.isSuccessful) {
                    val detail = json?.optString("detail")?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"
                    return@withContext LocalRegisterResult(false, message = detail)
                }
                LocalRegisterResult(
                    success = true,
                    role = json?.optString("role", "") ?: "",
                    registeredDevices = json?.optInt("registeredDevices", 0) ?: 0,
                    registeredStudents = json?.optInt("registeredStudents", 0) ?: 0,
                    maxTestDevices = json?.optInt("maxTestDevices", 5) ?: 5,
                    message = json?.optString("message", "Device registered") ?: "Device registered"
                )
            }
        } catch (e: Exception) {
            LocalRegisterResult(false, message = e.localizedMessage ?: "Unable to register device")
        }
    }

    suspend fun createAlert(
        rawIp: String,
        port: Int,
        pairingCode: String,
        incidentId: String,
        emergencyType: String,
        severity: String,
        targetZones: List<String>,
        instructions: String,
        createdBy: String,
        createdAt: Long,
        deliveryPreference: String = "AUTO"
    ): LocalCreateAlertResult = withContext(Dispatchers.IO) {
        val baseUrl = buildHttpBaseUrl(rawIp, port)
            ?: return@withContext LocalCreateAlertResult(false, message = "Invalid local server IP")
        try {
            val payload = JSONObject().apply {
                put("incidentId", incidentId)
                put("emergencyType", emergencyType)
                put("severity", severity)
                put("targetZones", JSONArray(targetZones))
                put("instructions", instructions)
                put("createdBy", createdBy)
                put("createdAt", createdAt)
                put("deliveryPreference", deliveryPreference)
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/alerts/create")
                .post(payload.toRequestBody(jsonMediaType))
                .header("X-Sentra-Pairing-Code", pairingCode.trim())
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                if (!resp.isSuccessful) {
                    val detail = json?.optString("detail")?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"
                    return@withContext LocalCreateAlertResult(false, message = detail, httpCode = resp.code)
                }
                LocalCreateAlertResult(
                    accepted = json?.optBoolean("accepted", true) ?: true,
                    incidentId = json?.optString("incidentId", incidentId) ?: incidentId,
                    deliveryChannel = json?.optString("deliveryChannel", deliveryPreference) ?: deliveryPreference,
                    targetedStudentsCount = json?.optInt("targetedStudentsCount", 0) ?: 0,
                    fcmAcceptedCount = json?.optInt("fcmAcceptedCount", 0) ?: 0,
                    fcmFailedCount = json?.optInt("fcmFailedCount", 0) ?: 0,
                    wsDeliveredCount = json?.optInt("wsDeliveredCount", 0) ?: 0,
                    message = json?.optString("message", "Alert dispatched") ?: "Alert dispatched",
                    httpCode = resp.code
                )
            }
        } catch (e: Exception) {
            LocalCreateAlertResult(false, message = e.localizedMessage ?: "Local server unreachable")
        }
    }

    suspend fun acknowledgeAlert(
        rawIp: String,
        port: Int,
        pairingCode: String,
        incidentId: String,
        deviceId: String,
        userName: String,
        acknowledgedAt: Long
    ): LocalIncidentAckSummary? = withContext(Dispatchers.IO) {
        val baseUrl = buildHttpBaseUrl(rawIp, port) ?: return@withContext null
        try {
            val payload = JSONObject().apply {
                put("incidentId", incidentId)
                put("deviceId", deviceId)
                put("userName", userName)
                put("acknowledgedAt", acknowledgedAt)
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/alerts/acknowledge")
                .post(payload.toRequestBody(jsonMediaType))
                .header("X-Sentra-Pairing-Code", pairingCode.trim())
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = JSONObject(resp.body?.string().orEmpty())
                LocalIncidentAckSummary(
                    incidentId = json.optString("incidentId", incidentId),
                    registeredStudents = json.optInt("registeredStudents", 0),
                    acknowledgedSafe = json.optInt("acknowledgedSafe", 0),
                    awaitingResponse = json.optInt("awaitingResponse", 0)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun resolveAlert(
        rawIp: String,
        port: Int,
        pairingCode: String,
        incidentId: String,
        resolvedBy: String,
        resolvedAt: Long
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val baseUrl = buildHttpBaseUrl(rawIp, port) ?: return@withContext false to "Invalid local server IP"
        try {
            val payload = JSONObject().apply {
                put("incidentId", incidentId)
                put("resolvedBy", resolvedBy)
                put("resolvedAt", resolvedAt)
            }.toString()
            val req = Request.Builder()
                .url("$baseUrl/alerts/resolve")
                .post(payload.toRequestBody(jsonMediaType))
                .header("X-Sentra-Pairing-Code", pairingCode.trim())
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                if (!resp.isSuccessful) {
                    val detail = json?.optString("detail")?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}"
                    return@withContext false to detail
                }
                true to (json?.optString("message", "All Clear sent") ?: "All Clear sent")
            }
        } catch (e: Exception) {
            false to (e.localizedMessage ?: "Local server unreachable")
        }
    }

    suspend fun fetchAlertHistory(
        rawIp: String,
        port: Int,
        pairingCode: String
    ): Pair<Int, List<LocalAlertRecord>>? = withContext(Dispatchers.IO) {
        val baseUrl = buildHttpBaseUrl(rawIp, port) ?: return@withContext null
        if (pairingCode.isBlank()) return@withContext null
        try {
            val req = Request.Builder()
                .url("$baseUrl/alerts/history?limit=30")
                .get()
                .header("X-Sentra-Pairing-Code", pairingCode.trim())
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val json = JSONObject(resp.body?.string().orEmpty())
                val regStudents = json.optInt("registeredStudents", 0)
                val arr = json.optJSONArray("alerts") ?: JSONArray()
                val list = buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val zonesArr = obj.optJSONArray("targetZones") ?: JSONArray()
                        val zones = buildList {
                            for (z in 0 until zonesArr.length()) {
                                val v = zonesArr.optString(z).trim()
                                if (v.isNotEmpty()) add(v)
                            }
                        }
                        add(
                            LocalAlertRecord(
                                incidentId = obj.optString("incidentId"),
                                emergencyType = obj.optString("emergencyType", "OTHER"),
                                severity = obj.optString("severity", "HIGH"),
                                targetZones = zones.ifEmpty { listOf("Entire Campus") },
                                instructions = obj.optString("instructions", ""),
                                createdBy = obj.optString("createdBy", "Campus Admin"),
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                status = obj.optString("status", "ACTIVE"),
                                resolvedAt = if (obj.isNull("resolvedAt")) null else obj.optLong("resolvedAt"),
                                dispatchChannel = obj.optString("dispatchChannel", "LOCAL_WIFI"),
                                isPrototypeTest = obj.optBoolean("isPrototypeTest", true),
                                registeredStudents = obj.optInt("registeredStudents", regStudents),
                                acknowledgedSafe = obj.optInt("acknowledgedSafe", 0),
                                awaitingResponse = obj.optInt("awaitingResponse", 0)
                            )
                        )
                    }
                }
                regStudents to list
            }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /**
         * Validates that a cleartext LAN target is strictly a private RFC1918 IPv4 address,
         * loopback, or .local mDNS hostname so pairing codes are never sent cleartext over the internet.
         */
        fun isPrivateLanHost(rawHost: String): Boolean {
            val host = rawHost.trim().lowercase()
            if (host.isEmpty()) return false
            if (host == "localhost" || host == "127.0.0.1" || host.endsWith(".local")) return true

            val parts = host.split(".")
            if (parts.size != 4) return false
            val octets = parts.map { it.toIntOrNull() ?: return false }
            if (octets.any { it !in 0..255 }) return false

            val a = octets[0]
            val b = octets[1]
            return when {
                a == 10 -> true // 10.0.0.0/8
                a == 192 && b == 168 -> true // 192.168.0.0/16
                a == 172 && b in 16..31 -> true // 172.16.0.0/12
                else -> false
            }
        }

        fun buildHttpBaseUrl(rawIpOrUrl: String, port: Int): String? {
            val trimmed = rawIpOrUrl.trim().trimEnd('/')
            if (trimmed.isBlank()) return null
            if (trimmed.startsWith("https://", ignoreCase = true)) {
                return trimmed
            }
            val cleanHost = trimmed
                .removePrefix("http://")
                .removePrefix("HTTP://")
                .substringBefore("/")
                .substringBefore(":")
            if (!isPrivateLanHost(cleanHost)) return null
            val safePort = port.coerceIn(1, 65535)
            return "http://$cleanHost:$safePort"
        }

        fun buildWebSocketUrl(
            rawIpOrUrl: String,
            port: Int,
            pairingCode: String,
            deviceId: String,
            campusZone: String
        ): String? {
            val httpBase = buildHttpBaseUrl(rawIpOrUrl, port) ?: return null
            val wsBase = when {
                httpBase.startsWith("https://") -> "wss://" + httpBase.removePrefix("https://")
                httpBase.startsWith("http://") -> "ws://" + httpBase.removePrefix("http://")
                else -> return null
            }
            val encCode = URLEncoder.encode(pairingCode.trim(), "UTF-8")
            val encDev = URLEncoder.encode(deviceId.trim(), "UTF-8")
            val encZone = URLEncoder.encode(campusZone.trim(), "UTF-8")
            return "$wsBase/ws?code=$encCode&deviceId=$encDev&campusZone=$encZone"
        }
    }
}
