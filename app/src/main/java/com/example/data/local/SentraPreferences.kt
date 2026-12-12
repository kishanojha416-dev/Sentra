package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.compose.runtime.Immutable
import com.example.domain.BackendMode
import com.example.domain.SentraDefaults
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.sentraDataStore: DataStore<Preferences> by preferencesDataStore(name = "sentra_settings")

@Immutable
data class SentraSettingsState(
    val isPrototypeMode: Boolean = true,
    val campusName: String = SentraDefaults.CAMPUS_NAME,
    val campusZones: List<String> = SentraDefaults.DEFAULT_CAMPUS_ZONES,
    val awsApiBaseUrl: String = "",
    val cognitoRegion: String = "ap-south-1",
    val cognitoClientId: String = "",
    val backendMode: BackendMode = BackendMode.AWS_CLOUD,
    val localServerIp: String = "",
    val localServerPort: Int = 8000,
    val localDeviceId: String = "",
    val deliveryTargetSeconds: Int = SentraDefaults.DEFAULT_DELIVERY_TARGET_SECONDS,
    val smsFallbackTimeoutSeconds: Int = SentraDefaults.DEFAULT_SMS_FALLBACK_TIMEOUT_SECONDS,
    val languageCode: String = "en",
    val customCampusMapUri: String = "",
    val lastSessionUserId: String = "",
    val lastSessionUserName: String = "",
    val lastSessionRole: String = "",
    val lastSessionZone: String = "IIST Block A",
    val lastSessionIsDemo: Boolean = true,
    val lastSmsResultSummary: String = "No SMS transmitted yet",
    val lastSentraSmsReceivedSummary: String = "No SENTRA SMS received yet",
    val lastCommunicationChannelUsed: String = "None yet",
    val authorizedAdminPhones: List<String> = emptyList(),
    val autoRecipientSmsFallbackEnabled: Boolean = true,
    val studentSmsAckConsent: Boolean = false,
    val preferredSmsSubscriptionId: Int = -1,
    val fcmToken: String = "",
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val soundAndVibrationEnabled: Boolean = true,
    val emergencyAlarmEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val lastSyncEpochMillis: Long = 0L
)

class SentraPreferences(private val context: Context) {

    private object Keys {
        val PROTOTYPE_MODE = booleanPreferencesKey("prototype_mode")
        val CAMPUS_NAME = stringPreferencesKey("campus_name")
        val CAMPUS_ZONES = stringPreferencesKey("campus_zones_csv")
        val AWS_API_BASE_URL = stringPreferencesKey("aws_api_base_url")
        val COGNITO_REGION = stringPreferencesKey("cognito_region")
        val COGNITO_CLIENT_ID = stringPreferencesKey("cognito_client_id")
        val BACKEND_MODE = stringPreferencesKey("backend_mode")
        val LOCAL_SERVER_IP = stringPreferencesKey("local_server_ip")
        val LOCAL_SERVER_PORT = intPreferencesKey("local_server_port")
        val LOCAL_DEVICE_ID = stringPreferencesKey("local_device_id")
        val DELIVERY_TARGET_SECONDS = intPreferencesKey("delivery_target_seconds")
        val SMS_FALLBACK_TIMEOUT_SECONDS = intPreferencesKey("sms_fallback_timeout_seconds")
        val LANGUAGE_CODE = stringPreferencesKey("language_code")
        val CUSTOM_CAMPUS_MAP_URI = stringPreferencesKey("custom_campus_map_uri")
        val LAST_SESSION_USER_ID = stringPreferencesKey("last_session_user_id")
        val LAST_SESSION_USER_NAME = stringPreferencesKey("last_session_user_name")
        val LAST_SESSION_ROLE = stringPreferencesKey("last_session_role")
        val LAST_SESSION_ZONE = stringPreferencesKey("last_session_zone")
        val LAST_SESSION_IS_DEMO = booleanPreferencesKey("last_session_is_demo")
        val LAST_SMS_RESULT_SUMMARY = stringPreferencesKey("last_sms_result_summary")
        val LAST_SENTRA_SMS_RECEIVED_SUMMARY = stringPreferencesKey("last_sentra_sms_received_summary")
        val LAST_COMMUNICATION_CHANNEL_USED = stringPreferencesKey("last_communication_channel_used")
        val AUTHORIZED_ADMIN_PHONES = stringPreferencesKey("authorized_admin_phones_csv")
        val AUTO_RECIPIENT_SMS_FALLBACK_ENABLED = booleanPreferencesKey("auto_recipient_sms_fallback_enabled")
        val STUDENT_SMS_ACK_CONSENT = booleanPreferencesKey("student_sms_ack_consent")
        val PREFERRED_SMS_SUBSCRIPTION_ID = intPreferencesKey("preferred_sms_subscription_id")
        val FCM_TOKEN = stringPreferencesKey("fcm_token")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SOUND_VIBRATION_ENABLED = booleanPreferencesKey("sound_vibration_enabled")
        val EMERGENCY_ALARM_ENABLED = booleanPreferencesKey("emergency_alarm_enabled")
        val VIBRATION_ENABLED = booleanPreferencesKey("vibration_enabled")
        val ALERTED_EMERGENCY_IDS = stringPreferencesKey("alerted_emergency_ids_csv")
        val LAST_SYNC_EPOCH_MILLIS = longPreferencesKey("last_sync_epoch_millis")
    }

    val settingsFlow: Flow<SentraSettingsState> = context.sentraDataStore.data.map { prefs ->
        val zonesRaw = prefs[Keys.CAMPUS_ZONES]
        val zones = if (zonesRaw.isNullOrBlank()) {
            SentraDefaults.DEFAULT_CAMPUS_ZONES
        } else {
            zonesRaw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { SentraDefaults.DEFAULT_CAMPUS_ZONES }
        }
        val themeMode = runCatching {
            ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.LIGHT.name)
        }.getOrDefault(ThemeMode.LIGHT)
        val backendMode = runCatching {
            BackendMode.valueOf(prefs[Keys.BACKEND_MODE] ?: BackendMode.AWS_CLOUD.name)
        }.getOrDefault(BackendMode.AWS_CLOUD)

            val legacySoundEnabled = prefs[Keys.SOUND_VIBRATION_ENABLED] ?: true
            SentraSettingsState(
                isPrototypeMode = prefs[Keys.PROTOTYPE_MODE] ?: true,
                campusName = prefs[Keys.CAMPUS_NAME] ?: SentraDefaults.CAMPUS_NAME,
                campusZones = zones,
                awsApiBaseUrl = prefs[Keys.AWS_API_BASE_URL] ?: "",
                cognitoRegion = prefs[Keys.COGNITO_REGION] ?: "ap-south-1",
                cognitoClientId = prefs[Keys.COGNITO_CLIENT_ID] ?: "",
                backendMode = backendMode,
                localServerIp = prefs[Keys.LOCAL_SERVER_IP] ?: "",
                localServerPort = prefs[Keys.LOCAL_SERVER_PORT] ?: 8000,
                localDeviceId = prefs[Keys.LOCAL_DEVICE_ID] ?: "",
                deliveryTargetSeconds = prefs[Keys.DELIVERY_TARGET_SECONDS] ?: SentraDefaults.DEFAULT_DELIVERY_TARGET_SECONDS,
                smsFallbackTimeoutSeconds = prefs[Keys.SMS_FALLBACK_TIMEOUT_SECONDS] ?: SentraDefaults.DEFAULT_SMS_FALLBACK_TIMEOUT_SECONDS,
                languageCode = prefs[Keys.LANGUAGE_CODE] ?: "en",
                customCampusMapUri = prefs[Keys.CUSTOM_CAMPUS_MAP_URI] ?: "",
                lastSessionUserId = prefs[Keys.LAST_SESSION_USER_ID] ?: "",
                lastSessionUserName = prefs[Keys.LAST_SESSION_USER_NAME] ?: "",
                lastSessionRole = prefs[Keys.LAST_SESSION_ROLE] ?: "",
                lastSessionZone = prefs[Keys.LAST_SESSION_ZONE] ?: "IIST Block A",
                lastSessionIsDemo = prefs[Keys.LAST_SESSION_IS_DEMO] ?: true,
                lastSmsResultSummary = prefs[Keys.LAST_SMS_RESULT_SUMMARY] ?: "No SMS transmitted yet",
                lastSentraSmsReceivedSummary = prefs[Keys.LAST_SENTRA_SMS_RECEIVED_SUMMARY] ?: "No SENTRA SMS received yet",
                lastCommunicationChannelUsed = prefs[Keys.LAST_COMMUNICATION_CHANNEL_USED] ?: "None yet",
                authorizedAdminPhones = prefs[Keys.AUTHORIZED_ADMIN_PHONES]
                    .orEmpty()
                    .split("|")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() },
                autoRecipientSmsFallbackEnabled = prefs[Keys.AUTO_RECIPIENT_SMS_FALLBACK_ENABLED] ?: true,
                studentSmsAckConsent = prefs[Keys.STUDENT_SMS_ACK_CONSENT] ?: false,
                preferredSmsSubscriptionId = prefs[Keys.PREFERRED_SMS_SUBSCRIPTION_ID] ?: -1,
                fcmToken = prefs[Keys.FCM_TOKEN] ?: "",
                themeMode = themeMode,
                soundAndVibrationEnabled = legacySoundEnabled,
                emergencyAlarmEnabled = prefs[Keys.EMERGENCY_ALARM_ENABLED] ?: legacySoundEnabled,
                vibrationEnabled = prefs[Keys.VIBRATION_ENABLED] ?: legacySoundEnabled,
                lastSyncEpochMillis = prefs[Keys.LAST_SYNC_EPOCH_MILLIS] ?: 0L
            )
        }.distinctUntilChanged()

    suspend fun getSnapshot(): SentraSettingsState = settingsFlow.first()

    suspend fun setPrototypeMode(enabled: Boolean) {
        context.sentraDataStore.edit { it[Keys.PROTOTYPE_MODE] = enabled }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.sentraDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setSoundAndVibrationEnabled(enabled: Boolean) {
        context.sentraDataStore.edit {
            it[Keys.SOUND_VIBRATION_ENABLED] = enabled
            it[Keys.EMERGENCY_ALARM_ENABLED] = enabled
            it[Keys.VIBRATION_ENABLED] = enabled
        }
    }

    suspend fun setEmergencyAlarmEnabled(enabled: Boolean) {
        context.sentraDataStore.edit {
            it[Keys.EMERGENCY_ALARM_ENABLED] = enabled
            val vib = it[Keys.VIBRATION_ENABLED] ?: true
            it[Keys.SOUND_VIBRATION_ENABLED] = enabled || vib
        }
    }

    suspend fun setVibrationEnabled(enabled: Boolean) {
        context.sentraDataStore.edit {
            it[Keys.VIBRATION_ENABLED] = enabled
            val alarm = it[Keys.EMERGENCY_ALARM_ENABLED] ?: true
            it[Keys.SOUND_VIBRATION_ENABLED] = alarm || enabled
        }
    }

    suspend fun getAlertedEmergencyIdsSnapshot(): List<String> {
        val raw = context.sentraDataStore.data.first()[Keys.ALERTED_EMERGENCY_IDS].orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
    }

    suspend fun saveAlertedEmergencyIds(ids: List<String>) {
        val bounded = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct().takeLast(100)
        context.sentraDataStore.edit {
            it[Keys.ALERTED_EMERGENCY_IDS] = bounded.joinToString("|")
        }
    }

    suspend fun setLastSyncEpochMillis(epochMillis: Long) {
        context.sentraDataStore.edit { it[Keys.LAST_SYNC_EPOCH_MILLIS] = epochMillis }
    }

    suspend fun setCampusZones(zones: List<String>) {
        val cleaned = zones.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val finalZones = if (cleaned.any { it.equals(SentraDefaults.ENTIRE_CAMPUS_ZONE, ignoreCase = true) }) {
            cleaned
        } else {
            cleaned + SentraDefaults.ENTIRE_CAMPUS_ZONE
        }
        context.sentraDataStore.edit { it[Keys.CAMPUS_ZONES] = finalZones.joinToString("|") }
    }

    suspend fun setAwsConfiguration(baseUrl: String, cognitoRegion: String, cognitoClientId: String) {
        context.sentraDataStore.edit {
            it[Keys.AWS_API_BASE_URL] = baseUrl.trim()
            it[Keys.COGNITO_REGION] = cognitoRegion.trim().ifEmpty { "ap-south-1" }
            it[Keys.COGNITO_CLIENT_ID] = cognitoClientId.trim()
        }
    }

    suspend fun setBackendMode(mode: BackendMode) {
        context.sentraDataStore.edit { it[Keys.BACKEND_MODE] = mode.name }
    }

    suspend fun setLocalBackendConfiguration(ip: String, port: Int) {
        context.sentraDataStore.edit {
            it[Keys.LOCAL_SERVER_IP] = ip.trim()
            it[Keys.LOCAL_SERVER_PORT] = port.coerceIn(1, 65535)
        }
    }

    suspend fun getOrCreateLocalDeviceId(): String {
        val current = getSnapshot().localDeviceId
        if (current.isNotBlank()) return current
        val generated = "dev_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        context.sentraDataStore.edit { it[Keys.LOCAL_DEVICE_ID] = generated }
        return generated
    }

    suspend fun setLanguage(languageCode: String) {
        context.sentraDataStore.edit { it[Keys.LANGUAGE_CODE] = if (languageCode == "hi") "hi" else "en" }
    }

    suspend fun setCustomCampusMapUri(uri: String) {
        context.sentraDataStore.edit { it[Keys.CUSTOM_CAMPUS_MAP_URI] = uri }
    }

    suspend fun setDeliveryThresholds(targetSeconds: Int, smsFallbackSeconds: Int) {
        context.sentraDataStore.edit {
            it[Keys.DELIVERY_TARGET_SECONDS] = targetSeconds.coerceIn(30, 300)
            it[Keys.SMS_FALLBACK_TIMEOUT_SECONDS] = smsFallbackSeconds.coerceIn(10, 120)
        }
    }

    suspend fun saveSession(userId: String, name: String, role: String, zone: String, isDemo: Boolean) {
        context.sentraDataStore.edit {
            it[Keys.LAST_SESSION_USER_ID] = userId
            it[Keys.LAST_SESSION_USER_NAME] = name
            it[Keys.LAST_SESSION_ROLE] = role
            it[Keys.LAST_SESSION_ZONE] = zone
            it[Keys.LAST_SESSION_IS_DEMO] = isDemo
        }
    }

    suspend fun updateSessionZone(zone: String) {
        context.sentraDataStore.edit { it[Keys.LAST_SESSION_ZONE] = zone }
    }

    suspend fun clearSession() {
        context.sentraDataStore.edit {
            it[Keys.LAST_SESSION_USER_ID] = ""
            it[Keys.LAST_SESSION_USER_NAME] = ""
            it[Keys.LAST_SESSION_ROLE] = ""
            it[Keys.LAST_SESSION_IS_DEMO] = true
        }
    }

    suspend fun setLastSmsResultSummary(summary: String) {
        context.sentraDataStore.edit { it[Keys.LAST_SMS_RESULT_SUMMARY] = summary }
    }

    suspend fun setLastSentraSmsReceivedSummary(summary: String) {
        context.sentraDataStore.edit { it[Keys.LAST_SENTRA_SMS_RECEIVED_SUMMARY] = summary }
    }

    suspend fun setLastCommunicationChannelUsed(channelLabel: String) {
        context.sentraDataStore.edit { it[Keys.LAST_COMMUNICATION_CHANNEL_USED] = channelLabel }
    }

    suspend fun setAuthorizedAdminPhones(phones: List<String>) {
        val cleaned = phones.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(5)
        context.sentraDataStore.edit { it[Keys.AUTHORIZED_ADMIN_PHONES] = cleaned.joinToString("|") }
    }

    suspend fun setAutoRecipientSmsFallbackEnabled(enabled: Boolean) {
        context.sentraDataStore.edit { it[Keys.AUTO_RECIPIENT_SMS_FALLBACK_ENABLED] = enabled }
    }

    suspend fun setStudentSmsAckConsent(enabled: Boolean) {
        context.sentraDataStore.edit { it[Keys.STUDENT_SMS_ACK_CONSENT] = enabled }
    }

    suspend fun setPreferredSmsSubscriptionId(subscriptionId: Int) {
        context.sentraDataStore.edit { it[Keys.PREFERRED_SMS_SUBSCRIPTION_ID] = subscriptionId }
    }

    suspend fun setFcmToken(token: String) {
        context.sentraDataStore.edit { it[Keys.FCM_TOKEN] = token }
    }
}
