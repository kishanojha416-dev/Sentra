package com.example.domain

import com.example.data.local.RecipientEntity
import java.security.SecureRandom

/**
 * Pure domain utility for composing emergency alerts, SMS fallback texts,
 * All-Clear messages, alert IDs, and zone-based recipient targeting.
 */
object EmergencyMessageComposer {

    private val secureRandom = SecureRandom()
    private const val ID_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun generateEmergencyId(): String {
        val sb = StringBuilder("SNT")
        repeat(5) {
            sb.append(ID_CHARS[secureRandom.nextInt(ID_CHARS.length)])
        }
        return sb.toString()
    }

    fun formatTemplateInstructions(
        rawTemplate: String,
        targetZones: List<String>
    ): String {
        val locationText = if (targetZones.isEmpty()) {
            SentraDefaults.ENTIRE_CAMPUS_ZONE
        } else {
            targetZones.joinToString(", ")
        }
        return rawTemplate.replace("{location}", locationText)
    }

    fun composeEmergencySms(
        emergencyId: String,
        emergencyType: EmergencyType,
        targetZones: List<String>,
        instructions: String,
        isPrototypeMode: Boolean,
        timestampMillis: Long = System.currentTimeMillis(),
        smsAuthKey: String? = null
    ): String {
        val zonesText = targetZones.ifEmpty { listOf(SentraDefaults.ENTIRE_CAMPUS_ZONE) }.joinToString(", ")
        val timeText = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
            .format(java.util.Date(timestampMillis))
        val authSuffix = if (!smsAuthKey.isNullOrBlank()) {
            SentraSmsAuthenticator.buildEmergencyAuthSuffix(
                emergencyId = emergencyId,
                emergencyType = emergencyType,
                zonesText = zonesText,
                timestampEpochSec = timestampMillis / 1000L,
                authKey = smsAuthKey
            )
        } else {
            ""
        }
        if (isPrototypeMode) {
            return "[SENTRA TEST] EMERGENCY DRILL: ${emergencyType.displayName} at $zonesText ($timeText). No emergency action is required. Alert ID: $emergencyId.$authSuffix"
        }
        val cleanInstructions = instructions.trim().replace(Regex("\\s+"), " ")
        return "[SENTRA ALERT] ${emergencyType.displayName} at $zonesText ($timeText). $cleanInstructions Alert ID: $emergencyId.$authSuffix"
    }

    fun composeDiagnosticTestSms(
        emergencyId: String,
        campusZone: String,
        timestampMillis: Long = System.currentTimeMillis(),
        smsAuthKey: String? = null
    ): String {
        val timeText = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
            .format(java.util.Date(timestampMillis))
        val zone = campusZone.ifBlank { SentraDefaults.ENTIRE_CAMPUS_ZONE }
        val authSuffix = if (!smsAuthKey.isNullOrBlank()) {
            SentraSmsAuthenticator.buildEmergencyAuthSuffixForTypeLabel(
                emergencyId = emergencyId,
                typeLabel = "System Verification",
                zonesText = zone,
                timestampEpochSec = timestampMillis / 1000L,
                authKey = smsAuthKey
            )
        } else {
            ""
        }
        return "[SENTRA TEST] EMERGENCY DRILL: System Verification at $zone ($timeText). No emergency action is required. Alert ID: $emergencyId.$authSuffix"
    }

    fun composeAllClearSms(
        emergencyId: String,
        emergencyType: EmergencyType,
        targetZones: List<String>,
        isPrototypeMode: Boolean,
        timestampMillis: Long = System.currentTimeMillis(),
        smsAuthKey: String? = null
    ): String {
        val zonesText = targetZones.ifEmpty { listOf(SentraDefaults.ENTIRE_CAMPUS_ZONE) }.joinToString(", ")
        val authSuffix = if (!smsAuthKey.isNullOrBlank()) {
            SentraSmsAuthenticator.buildAllClearAuthSuffix(
                emergencyId = emergencyId,
                emergencyType = emergencyType,
                zonesText = zonesText,
                timestampEpochSec = timestampMillis / 1000L,
                authKey = smsAuthKey
            )
        } else {
            ""
        }
        if (isPrototypeMode) {
            return "[SENTRA TEST] EMERGENCY DRILL ALL CLEAR: ${emergencyType.displayName} at $zonesText. Drill ended. No emergency action is required. Alert ID: $emergencyId.$authSuffix"
        }
        return "[SENTRA ALL CLEAR] ${emergencyType.displayName} at $zonesText. Official emergency resolved. Normal campus operations may resume. Alert ID: $emergencyId.$authSuffix"
    }

    /**
     * Filters active recipients belonging to any selected campus zone (or all zones when Entire Campus is selected).
     */
    fun filterTargetedRecipients(
        allRecipients: List<RecipientEntity>,
        targetZones: List<String>
    ): List<RecipientEntity> {
        if (targetZones.isEmpty()) return emptyList()
        val isEntireCampus = targetZones.any { it.equals(SentraDefaults.ENTIRE_CAMPUS_ZONE, ignoreCase = true) }
        val normalizedZones = targetZones.map { it.trim().lowercase() }.toSet()
        return allRecipients.filter { recipient ->
            recipient.activeStatus && (
                isEntireCampus || normalizedZones.contains(recipient.campusZone.trim().lowercase())
            )
        }
    }

    /**
     * Filters recipients eligible for SIM SMS fallback:
     * - Must match target zone & activeStatus
     * - Must have smsConsent = true
     * - Must have a valid normalized Indian +91 phone number
     * - Deduplicates by normalized phone number to prevent duplicate sends
     * - In prototype mode, enforces maximum 5 consenting test recipients
     */
    fun filterSmsEligibleRecipients(
        allRecipients: List<RecipientEntity>,
        targetZones: List<String>,
        isPrototypeMode: Boolean
    ): List<RecipientEntity> {
        val targeted = filterTargetedRecipients(allRecipients, targetZones)
        val eligible = targeted
            .filter { it.smsConsent && PhoneNumberValidator.isValidIndianPhone(it.phoneNumber) }
            .distinctBy { PhoneNumberValidator.normalizeIndianPhone(it.phoneNumber) ?: it.recipientId }
        return if (isPrototypeMode) {
            eligible.take(SentraDefaults.PROTOTYPE_MAX_SMS_RECIPIENTS)
        } else {
            eligible
        }
    }

    fun estimateSmsSegmentCount(message: String): Int {
        val hasUnicode = message.any { it.code > 127 }
        val singleLimit = if (hasUnicode) 70 else 160
        val multiLimit = if (hasUnicode) 67 else 153
        return if (message.length <= singleLimit) {
            1
        } else {
            ((message.length - 1) / multiLimit) + 1
        }
    }
}
