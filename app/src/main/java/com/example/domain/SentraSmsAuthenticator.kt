package com.example.domain

import com.example.data.local.DeliveryLogEntity
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic integrity & authenticity verifier for SENTRA offline SIM SMS alerts.
 *
 * Security model:
 * - Prefix alone ("[SENTRA TEST]") is NEVER trusted as proof of authenticity.
 * - Every incoming SENTRA SMS must pass ALL four checks before triggering any alarm or state change:
 *   1. Sender phone number matches an explicitly allowlisted normalized Indian +91 number.
 *   2. A securely provisioned Offline SMS Auth Key is configured locally (never hardcoded).
 *   3. Timestamp (TS) is within the freshness window (<= 15 minutes old, <= 2 minutes future skew).
 *   4. Truncated HMAC-SHA256 signature (SIG) matches via constant-time MessageDigest.isEqual.
 * - Non-SENTRA personal SMS messages are immediately returned as [VerifiedSmsResult.Ignored]
 *   and must never be stored, logged, or uploaded.
 */
object SentraSmsAuthenticator {

    const val SENTRA_TEST_MARKER = "[SENTRA TEST]"
    const val SENTRA_ALERT_MARKER = "[SENTRA ALERT]"
    const val SENTRA_ALL_CLEAR_MARKER = "[SENTRA ALL CLEAR]"
    const val MAX_SMS_AGE_SECONDS = 15L * 60L // 15 minutes
    const val MAX_FUTURE_SKEW_SECONDS = 120L  // 2 minutes

    private const val KEY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val secureRandom = SecureRandom()

    private val EMERGENCY_REGEX = Regex(
        pattern = """^\[SENTRA (?:TEST\] EMERGENCY DRILL:|ALERT\])\s+(.+?)\s+at\s+(.+?)\s+\((\d{2}:\d{2})\)\..*?Alert ID:\s*([A-Z0-9_-]{3,24})\.\s*TS:(\d{9,13})\s+SIG:([A-F0-9]{12})$""",
        options = setOf(RegexOption.DOT_MATCHES_ALL)
    )

    private val ALL_CLEAR_REGEX = Regex(
        pattern = """^\[SENTRA (?:TEST\] EMERGENCY DRILL ALL CLEAR:|ALL CLEAR\])\s+(.+?)\s+at\s+(.+?)\..*?Alert ID:\s*([A-Z0-9_-]{3,24})\.\s*TS:(\d{9,13})\s+SIG:([A-F0-9]{12})$""",
        options = setOf(RegexOption.DOT_MATCHES_ALL)
    )

    private val SAFE_ACK_REGEX = Regex(
        pattern = """^\[SENTRA TEST\]\s+SAFE ACK\s+Alert ID:\s*([A-Z0-9_-]{3,24})\.\s*BY:([^\r\n]{1,32}?)\s+TS:(\d{9,13})\s+SIG:([A-F0-9]{12})$"""
    )

    sealed class VerifiedSmsResult {
        /** Unrelated personal/carrier SMS — ignore immediately without storing or logging. */
        data object Ignored : VerifiedSmsResult()

        /** Message carried a SENTRA marker but failed allowlist, key, freshness, format, or HMAC verification. */
        data class Rejected(val reason: String) : VerifiedSmsResult()

        data class EmergencyAlert(
            val emergencyId: String,
            val emergencyType: EmergencyType,
            val location: String,
            val timestampEpochSec: Long,
            val senderPhone: String,
            val isPrototypeTest: Boolean
        ) : VerifiedSmsResult()

        data class AllClear(
            val emergencyId: String,
            val emergencyType: EmergencyType,
            val location: String,
            val timestampEpochSec: Long,
            val senderPhone: String
        ) : VerifiedSmsResult()

        data class SafeAck(
            val emergencyId: String,
            val senderName: String,
            val timestampEpochSec: Long,
            val senderPhone: String
        ) : VerifiedSmsResult()
    }

    /**
     * Generates a 16-character high-entropy Offline SMS Auth Key formatted as XXXX-XXXX-XXXX-XXXX.
     * Generated at runtime using SecureRandom and stored in Android Keystore via SecureCredentialStore.
     */
    fun generateSmsAuthKey(): String {
        val sb = StringBuilder(19)
        for (i in 0 until 16) {
            if (i > 0 && i % 4 == 0) sb.append('-')
            sb.append(KEY_ALPHABET[secureRandom.nextInt(KEY_ALPHABET.length)])
        }
        return sb.toString()
    }

    fun normalizeAuthKey(rawKey: String?): String =
        rawKey.orEmpty().trim().uppercase(Locale.US).replace("-", "").replace(" ", "")

    fun hasSentraMarker(body: String): Boolean {
        val trimmed = body.trimStart()
        return trimmed.startsWith(SENTRA_TEST_MARKER) ||
            trimmed.startsWith(SENTRA_ALERT_MARKER) ||
            trimmed.startsWith(SENTRA_ALL_CLEAR_MARKER)
    }

    fun buildEmergencyAuthSuffix(
        emergencyId: String,
        emergencyType: EmergencyType,
        zonesText: String,
        timestampEpochSec: Long,
        authKey: String
    ): String = buildEmergencyAuthSuffixForTypeLabel(
        emergencyId = emergencyId,
        typeLabel = emergencyType.displayName,
        zonesText = zonesText,
        timestampEpochSec = timestampEpochSec,
        authKey = authKey
    )

    fun buildEmergencyAuthSuffixForTypeLabel(
        emergencyId: String,
        typeLabel: String,
        zonesText: String,
        timestampEpochSec: Long,
        authKey: String
    ): String {
        val normalizedKey = normalizeAuthKey(authKey)
        if (normalizedKey.isBlank()) return ""
        val canonical = canonicalAlertPayload(emergencyId, typeLabel, zonesText, timestampEpochSec)
        val sig = computeSignatureHex(canonical, normalizedKey)
        return " TS:$timestampEpochSec SIG:$sig"
    }

    fun buildAllClearAuthSuffix(
        emergencyId: String,
        emergencyType: EmergencyType,
        zonesText: String,
        timestampEpochSec: Long,
        authKey: String
    ): String {
        val normalizedKey = normalizeAuthKey(authKey)
        if (normalizedKey.isBlank()) return ""
        val canonical = canonicalAllClearPayload(emergencyId, emergencyType.displayName, zonesText, timestampEpochSec)
        val sig = computeSignatureHex(canonical, normalizedKey)
        return " TS:$timestampEpochSec SIG:$sig"
    }

    fun composeSignedSafeAckSms(
        emergencyId: String,
        senderName: String,
        authKey: String,
        timestampMillis: Long = System.currentTimeMillis()
    ): String? {
        val normalizedKey = normalizeAuthKey(authKey)
        val cleanId = emergencyId.trim().uppercase(Locale.US)
        if (normalizedKey.isBlank() || cleanId.isBlank()) return null
        val cleanName = senderName.trim()
            .replace(Regex("[^A-Za-z0-9 ._()-]"), "")
            .take(24)
            .ifBlank { "Student" }
        val tsSec = timestampMillis / 1000L
        val canonical = canonicalAckPayload(cleanId, cleanName, tsSec)
        val sig = computeSignatureHex(canonical, normalizedKey)
        return "$SENTRA_TEST_MARKER SAFE ACK Alert ID: $cleanId. BY:$cleanName TS:$tsSec SIG:$sig"
    }

    /**
     * Parses and cryptographically verifies an incoming SMS body.
     *
     * @param rawBody Full reassembled SMS message body.
     * @param rawSender Originating address from Android Telephony PDU.
     * @param authorizedAdminPhones Normalized +91 phone numbers permitted to send Emergency / All Clear SMS.
     * @param authorizedRecipientPhones Normalized +91 phone numbers permitted to send Student SAFE ACK SMS.
     * @param authKey Locally provisioned Offline SMS Auth Key from SecureCredentialStore.
     * @param nowEpochSec Current Unix epoch in seconds (injectable for deterministic testing).
     */
    fun verifyIncomingSms(
        rawBody: String,
        rawSender: String,
        authorizedAdminPhones: Set<String>,
        authorizedRecipientPhones: Set<String>,
        authKey: String?,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): VerifiedSmsResult {
        val body = rawBody.trim()
        if (!hasSentraMarker(body)) {
            return VerifiedSmsResult.Ignored
        }

        val normalizedSender = PhoneNumberValidator.normalizeIndianPhone(rawSender)
            ?: return VerifiedSmsResult.Rejected("Unrecognized or non-+91 sender address")

        val normalizedKey = normalizeAuthKey(authKey)
        if (normalizedKey.isBlank()) {
            return VerifiedSmsResult.Rejected("Offline SMS Auth Key not configured on this device")
        }

        // 1. Check SAFE ACK format (Student -> Admin)
        val ackMatch = SAFE_ACK_REGEX.matchEntire(body)
        if (ackMatch != null) {
            if (normalizedSender !in authorizedRecipientPhones) {
                return VerifiedSmsResult.Rejected("Sender not in approved test recipient list")
            }
            val emergencyId = ackMatch.groupValues[1].trim().uppercase(Locale.US)
            val senderName = ackMatch.groupValues[2].trim()
            val tsSec = ackMatch.groupValues[3].toLongOrNull()
                ?: return VerifiedSmsResult.Rejected("Invalid ACK timestamp")
            val providedSig = ackMatch.groupValues[4].trim().uppercase(Locale.US)

            if (!isTimestampFresh(tsSec, nowEpochSec)) {
                return VerifiedSmsResult.Rejected("Expired or future-dated SAFE ACK SMS")
            }
            val expectedSig = computeSignatureHex(canonicalAckPayload(emergencyId, senderName, tsSec), normalizedKey)
            if (!constantTimeEquals(expectedSig, providedSig)) {
                return VerifiedSmsResult.Rejected("Invalid SAFE ACK cryptographic signature")
            }
            return VerifiedSmsResult.SafeAck(
                emergencyId = emergencyId,
                senderName = senderName,
                timestampEpochSec = tsSec,
                senderPhone = normalizedSender
            )
        }

        // 2. Check ALL CLEAR format (Admin -> Student/Faculty)
        val allClearMatch = ALL_CLEAR_REGEX.matchEntire(body)
        if (allClearMatch != null) {
            if (normalizedSender !in authorizedAdminPhones) {
                return VerifiedSmsResult.Rejected("Sender not in authorized Admin phone allowlist")
            }
            val typeText = allClearMatch.groupValues[1].trim()
            val location = allClearMatch.groupValues[2].trim()
            val emergencyId = allClearMatch.groupValues[3].trim().uppercase(Locale.US)
            val tsSec = allClearMatch.groupValues[4].toLongOrNull()
                ?: return VerifiedSmsResult.Rejected("Invalid All Clear timestamp")
            val providedSig = allClearMatch.groupValues[5].trim().uppercase(Locale.US)

            if (!isTimestampFresh(tsSec, nowEpochSec)) {
                return VerifiedSmsResult.Rejected("Expired or future-dated All Clear SMS")
            }
            val expectedSig = computeSignatureHex(canonicalAllClearPayload(emergencyId, typeText, location, tsSec), normalizedKey)
            if (!constantTimeEquals(expectedSig, providedSig)) {
                return VerifiedSmsResult.Rejected("Invalid All Clear cryptographic signature")
            }
            return VerifiedSmsResult.AllClear(
                emergencyId = emergencyId,
                emergencyType = EmergencyType.fromCode(typeText),
                location = location,
                timestampEpochSec = tsSec,
                senderPhone = normalizedSender
            )
        }

        // 3. Check EMERGENCY format (Admin -> Student/Faculty)
        val emergencyMatch = EMERGENCY_REGEX.matchEntire(body)
        if (emergencyMatch != null) {
            if (normalizedSender !in authorizedAdminPhones) {
                return VerifiedSmsResult.Rejected("Sender not in authorized Admin phone allowlist")
            }
            val typeText = emergencyMatch.groupValues[1].trim()
            val location = emergencyMatch.groupValues[2].trim()
            val emergencyId = emergencyMatch.groupValues[4].trim().uppercase(Locale.US)
            val tsSec = emergencyMatch.groupValues[5].toLongOrNull()
                ?: return VerifiedSmsResult.Rejected("Invalid Emergency timestamp")
            val providedSig = emergencyMatch.groupValues[6].trim().uppercase(Locale.US)

            if (!isTimestampFresh(tsSec, nowEpochSec)) {
                return VerifiedSmsResult.Rejected("Expired or future-dated Emergency SMS")
            }
            val expectedSig = computeSignatureHex(canonicalAlertPayload(emergencyId, typeText, location, tsSec), normalizedKey)
            if (!constantTimeEquals(expectedSig, providedSig)) {
                return VerifiedSmsResult.Rejected("Invalid Emergency cryptographic signature")
            }
            return VerifiedSmsResult.EmergencyAlert(
                emergencyId = emergencyId,
                emergencyType = EmergencyType.fromCode(typeText),
                location = location,
                timestampEpochSec = tsSec,
                senderPhone = normalizedSender,
                isPrototypeTest = body.startsWith(SENTRA_TEST_MARKER)
            )
        }

        return VerifiedSmsResult.Rejected("Malformed or unsigned SENTRA SMS payload")
    }

    private fun isTimestampFresh(tsSec: Long, nowEpochSec: Long): Boolean {
        val age = nowEpochSec - tsSec
        return age <= MAX_SMS_AGE_SECONDS && age >= -MAX_FUTURE_SKEW_SECONDS
    }

    private fun canonicalAlertPayload(id: String, typeText: String, location: String, tsSec: Long): String =
        "ALERT|${id.trim().uppercase(Locale.US)}|${typeText.trim().uppercase(Locale.US)}|${location.trim().uppercase(Locale.US)}|$tsSec"

    private fun canonicalAllClearPayload(id: String, typeText: String, location: String, tsSec: Long): String =
        "ALLCLEAR|${id.trim().uppercase(Locale.US)}|${typeText.trim().uppercase(Locale.US)}|${location.trim().uppercase(Locale.US)}|$tsSec"

    private fun canonicalAckPayload(id: String, senderName: String, tsSec: Long): String =
        "ACK|${id.trim().uppercase(Locale.US)}|${senderName.trim().uppercase(Locale.US)}|$tsSec"

    internal fun computeSignatureHex(canonicalPayload: String, normalizedKey: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(normalizedKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(canonicalPayload.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(12)
        for (i in 0 until 6) {
            sb.append(String.format(Locale.US, "%02X", digest[i].toInt() and 0xFF))
        }
        return sb.toString()
    }

    private fun constantTimeEquals(expected: String, actual: String): Boolean {
        val a = expected.toByteArray(Charsets.UTF_8)
        val b = actual.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(a, b)
    }
}

/**
 * Formats an alert's recorded delivery mode and logs into a clear, honest communication channel label
 * for Emergency History, Alert Details, and Diagnostics screens.
 */
object EmergencyChannelFormatter {
    const val LABEL_FIREBASE_PUSH = "Firebase Push"
    const val LABEL_LOCAL_WIFI = "Local Wi-Fi"
    const val LABEL_SIM_SMS = "SIM SMS"
    const val LABEL_LOCAL_QUEUE = "Local Queue"

    fun toDisplayLabel(
        deliveryMode: String,
        logs: List<DeliveryLogEntity> = emptyList()
    ): String {
        val hasRealSimSms = logs.any {
            it.channel == DeliveryChannel.SIM_SMS.name &&
                (it.status == DeliveryStatus.SMS_SENT.name ||
                    it.status == DeliveryStatus.SMS_DELIVERED_CONFIRMED.name ||
                    it.status == DeliveryStatus.SENDING.name ||
                    it.status == DeliveryStatus.DELIVERY_UNCONFIRMED.name)
        }
        val modeUpper = deliveryMode.trim().uppercase(Locale.US)
        return when {
            modeUpper == OperatingMode.OFFLINE_CELLULAR_SMS.name ||
                modeUpper.contains("SMS") -> LABEL_SIM_SMS
            modeUpper == OperatingMode.LOCAL_WIFI.name ||
                modeUpper.contains("WEBSOCKET") ||
                modeUpper.contains("LOCAL_WIFI") -> {
                if (hasRealSimSms) "$LABEL_LOCAL_WIFI + $LABEL_SIM_SMS" else LABEL_LOCAL_WIFI
            }
            modeUpper == OperatingMode.ONLINE.name ||
                modeUpper.contains("FCM") ||
                modeUpper.contains("FIREBASE") ||
                modeUpper.contains("AUTO") -> {
                if (hasRealSimSms) "$LABEL_FIREBASE_PUSH + $LABEL_SIM_SMS" else LABEL_FIREBASE_PUSH
            }
            hasRealSimSms -> LABEL_SIM_SMS
            else -> LABEL_LOCAL_QUEUE
        }
    }
}
