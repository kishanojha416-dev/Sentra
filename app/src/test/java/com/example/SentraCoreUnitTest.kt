package com.example

import com.example.data.local.DeliveryLogEntity
import com.example.data.local.RecipientEntity
import com.example.data.remote.LocalBackendClient
import com.example.domain.AlarmDeduplicationTracker
import com.example.domain.BackendMode
import com.example.domain.DeliveryChannel
import com.example.domain.DeliveryStatus
import com.example.domain.EmergencyAlertSoundManager
import com.example.domain.EmergencyChannelFormatter
import com.example.domain.EmergencyMessageComposer
import com.example.domain.EmergencyType
import com.example.domain.ManualTestChannel
import com.example.domain.OperatingMode
import com.example.domain.PhoneNumberValidator
import com.example.domain.SentraDefaults
import com.example.domain.SentraNotificationHelper
import com.example.domain.SentraSmsAuthenticator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SentraCoreUnitTest {

    @Test
    fun `indian phone validation normalizes 10 digit, 0-prefixed, and +91 formats`() {
        assertEquals("+919876543210", PhoneNumberValidator.normalizeIndianPhone("9876543210"))
        assertEquals("+919876543210", PhoneNumberValidator.normalizeIndianPhone("09876543210"))
        assertEquals("+919876543210", PhoneNumberValidator.normalizeIndianPhone("+91 98765-43210"))
        assertEquals("+919876543210", PhoneNumberValidator.normalizeIndianPhone("919876543210"))

        assertNull(PhoneNumberValidator.normalizeIndianPhone("1234567890")) // Invalid starting digit
        assertNull(PhoneNumberValidator.normalizeIndianPhone("98765"))      // Too short
        assertNull(PhoneNumberValidator.normalizeIndianPhone(""))
    }

    @Test
    fun `phone masking protects private numbers in logs`() {
        assertEquals("+91 ******3210", PhoneNumberValidator.maskForLog("+919876543210"))
    }

    @Test
    fun `prototype SMS composition adds SENTRA TEST EMERGENCY DRILL prefix and Alert ID`() {
        val sms = EmergencyMessageComposer.composeEmergencySms(
            emergencyId = "SNT123",
            emergencyType = EmergencyType.FIRE,
            targetZones = listOf("IIST Block A"),
            instructions = "Follow approved evacuation instructions.",
            isPrototypeMode = true
        )
        assertTrue(sms.startsWith("[SENTRA TEST] EMERGENCY DRILL"))
        assertTrue(sms.contains("IIST Block A"))
        assertTrue(sms.contains("No emergency action is required."))
        assertTrue(sms.contains("Alert ID: SNT123."))
    }

    @Test
    fun `diagnostic test SMS strictly uses SENTRA TEST EMERGENCY DRILL format`() {
        val sms = EmergencyMessageComposer.composeDiagnosticTestSms("SNTTEST1", "IIST Block A")
        assertTrue(sms.startsWith("[SENTRA TEST] EMERGENCY DRILL"))
        assertTrue(sms.contains("IIST Block A"))
        assertTrue(sms.contains("No emergency action is required."))
        assertTrue(sms.contains("Alert ID: SNTTEST1."))
    }

    @Test
    fun `all clear SMS links directly to original emergency ID`() {
        val sms = EmergencyMessageComposer.composeAllClearSms(
            emergencyId = "SNT9988A",
            emergencyType = EmergencyType.GAS_LEAK,
            targetZones = listOf("Block B"),
            isPrototypeMode = true
        )
        assertTrue(sms.contains("ALL CLEAR"))
        assertTrue(sms.contains("Alert ID: SNT9988A."))
    }

    @Test
    fun `zone filtering targets matching zone and excludes non-matching zones (Test Case 2)`() {
        val recipients = listOf(
            RecipientEntity("r1", "Test Student 1", "+919876543211", "STUDENT", "IIST Block A", smsConsent = true),
            RecipientEntity("r2", "Test Student 2", "+919876543212", "STUDENT", "IIST Block A", smsConsent = true),
            RecipientEntity("r3", "Test Faculty 1", "+919876543213", "FACULTY", "Block B", smsConsent = true)
        )

        val targeted = EmergencyMessageComposer.filterSmsEligibleRecipients(
            allRecipients = recipients,
            targetZones = listOf("IIST Block A"),
            isPrototypeMode = true
        )

        assertEquals(2, targeted.size)
        assertTrue(targeted.any { it.recipientId == "r1" })
        assertTrue(targeted.any { it.recipientId == "r2" })
        assertFalse(targeted.any { it.recipientId == "r3" })
    }

    @Test
    fun `entire campus targets all active consenting recipients up to prototype 5-recipient cap`() {
        val recipients = (1..7).map { i ->
            RecipientEntity(
                recipientId = "r$i",
                name = "User $i",
                phoneNumber = "+91987654321$i",
                role = "STUDENT",
                campusZone = "Block $i",
                smsConsent = true
            )
        }

        val prototypeSelected = EmergencyMessageComposer.filterSmsEligibleRecipients(
            allRecipients = recipients,
            targetZones = listOf(SentraDefaults.ENTIRE_CAMPUS_ZONE),
            isPrototypeMode = true
        )
        assertEquals(SentraDefaults.PROTOTYPE_MAX_SMS_RECIPIENTS, prototypeSelected.size)

        val productionSelected = EmergencyMessageComposer.filterSmsEligibleRecipients(
            allRecipients = recipients,
            targetZones = listOf(SentraDefaults.ENTIRE_CAMPUS_ZONE),
            isPrototypeMode = false
        )
        assertEquals(7, productionSelected.size)
    }

    @Test
    fun `duplicate phone numbers are deduplicated to prevent double SMS`() {
        val recipients = listOf(
            RecipientEntity("r1", "Student A", "+919876543210", "STUDENT", "Block A", smsConsent = true),
            RecipientEntity("r2", "Student A Duplicate", "9876543210", "STUDENT", "Block A", smsConsent = true),
            RecipientEntity("r3", "No Consent", "+919876543219", "STUDENT", "Block A", smsConsent = false)
        )

        val eligible = EmergencyMessageComposer.filterSmsEligibleRecipients(
            allRecipients = recipients,
            targetZones = listOf("Block A"),
            isPrototypeMode = true
        )

        assertEquals(1, eligible.size)
        assertEquals("r1", eligible.first().recipientId)
    }

    @Test
    fun `emergency ID generator creates unique SNT-prefixed identifiers`() {
        val id1 = EmergencyMessageComposer.generateEmergencyId()
        val id2 = EmergencyMessageComposer.generateEmergencyId()
        assertTrue(id1.startsWith("SNT"))
        assertEquals(8, id1.length)
        assertNotEquals(id1, id2)
    }

    @Test
    fun `cloud connection states distinguish sign-in required from authenticated connected`() {
        val states = com.example.domain.CloudConnectionState.entries
        assertTrue(states.contains(com.example.domain.CloudConnectionState.NOT_CONFIGURED))
        assertTrue(states.contains(com.example.domain.CloudConnectionState.AUTH_REQUIRED))
        assertTrue(states.contains(com.example.domain.CloudConnectionState.CONNECTED))
        assertTrue(states.contains(com.example.domain.CloudConnectionState.UNREACHABLE))
        assertNotEquals(
            com.example.domain.CloudConnectionState.AUTH_REQUIRED,
            com.example.domain.CloudConnectionState.CONNECTED
        )
        assertEquals("Sign In Required", com.example.domain.CloudConnectionState.AUTH_REQUIRED.label)
    }

    @Test
    fun `local backend client permits only private LAN hosts for cleartext HTTP and WebSocket`() {
        assertTrue(LocalBackendClient.isPrivateLanHost("192.168.1.25"))
        assertTrue(LocalBackendClient.isPrivateLanHost("10.0.2.2"))
        assertTrue(LocalBackendClient.isPrivateLanHost("172.16.10.5"))
        assertTrue(LocalBackendClient.isPrivateLanHost("127.0.0.1"))
        assertTrue(LocalBackendClient.isPrivateLanHost("sentra-laptop.local"))

        // Public IPs and arbitrary public domains must be rejected for cleartext local mode
        assertFalse(LocalBackendClient.isPrivateLanHost("8.8.8.8"))
        assertFalse(LocalBackendClient.isPrivateLanHost("172.32.0.1"))
        assertFalse(LocalBackendClient.isPrivateLanHost("example.com"))

        assertEquals("http://192.168.1.25:8000", LocalBackendClient.buildHttpBaseUrl("192.168.1.25", 8000))
        assertNull(LocalBackendClient.buildHttpBaseUrl("8.8.8.8", 8000))
        assertEquals("https://sentra.example.edu", LocalBackendClient.buildHttpBaseUrl("https://sentra.example.edu/", 8000))

        val wsUrl = LocalBackendClient.buildWebSocketUrl("192.168.1.25", 8000, "ADM-1234", "dev1", "IIST Block A")
        assertTrue(wsUrl != null && wsUrl.startsWith("ws://192.168.1.25:8000/ws?"))
        assertNull(LocalBackendClient.buildWebSocketUrl("8.8.8.8", 8000, "ADM-1234", "dev1", "IIST Block A"))
    }

    @Test
    fun `backend mode and manual test channel enums expose expected options`() {
        assertTrue(BackendMode.entries.contains(BackendMode.AWS_CLOUD))
        assertTrue(BackendMode.entries.contains(BackendMode.LOCAL_PROTOTYPE))
        assertEquals(3, ManualTestChannel.entries.size)
    }

    @Test
    fun `emergency notification channel IDs and vibration cadence match specification`() {
        assertEquals("sentra_emergency_alerts_v2", SentraNotificationHelper.CHANNEL_ID)
        assertNotEquals(SentraNotificationHelper.CHANNEL_ID, SentraNotificationHelper.ALL_CLEAR_CHANNEL_ID)
        assertNotEquals(SentraNotificationHelper.CHANNEL_ID, SentraNotificationHelper.SILENT_CHANNEL_ID)
        assertArrayEquals(
            longArrayOf(0, 500, 200, 500, 200, 800, 500, 500, 200, 500, 200, 800),
            EmergencyAlertSoundManager.EMERGENCY_VIBRATION_PATTERN
        )
    }

    @Test
    fun `alarm deduplication tracker prevents duplicate alarms across channels and reconnects`() {
        val tracker = AlarmDeduplicationTracker(maxEntries = 3)
        assertTrue(tracker.tryClaim("SNT1001A"))
        // Duplicate via second channel (e.g. FCM after WebSocket) or case/whitespace variant must not re-alert
        assertFalse(tracker.tryClaim("SNT1001A"))
        assertFalse(tracker.tryClaim("  snt1001a "))

        // Marking history / own broadcast as seen prevents alerting later
        tracker.markSeen("SNT1002B")
        assertFalse(tracker.tryClaim("SNT1002B"))
        assertTrue(tracker.hasSeen("SNT1002B"))

        // Persisted hydration restores seen IDs across app restarts
        val restored = AlarmDeduplicationTracker(maxEntries = 3)
        restored.hydrate(tracker.snapshot())
        assertFalse(restored.tryClaim("SNT1001A"))
        assertFalse(restored.tryClaim("SNT1002B"))
        assertTrue(restored.tryClaim("SNT1003C"))
        // Bounded LRU evicts oldest once capacity exceeded
        assertTrue(restored.tryClaim("SNT1004D"))
        assertEquals(3, restored.snapshot().size)
    }

    @Test
    fun `authenticated offline SMS signs and verifies emergency, all clear, and safe ack messages`() {
        val key = SentraSmsAuthenticator.generateSmsAuthKey()
        assertEquals(19, key.length) // XXXX-XXXX-XXXX-XXXX
        val nowMs = 1_760_000_000_000L
        val nowSec = nowMs / 1000L
        val adminPhones = setOf("+919876543210")
        val studentPhones = setOf("+919876543211")

        // 1. Authenticated Emergency SMS
        val emergencySms = EmergencyMessageComposer.composeEmergencySms(
            emergencyId = "SNT7788A",
            emergencyType = EmergencyType.FIRE,
            targetZones = listOf("IIST Block A"),
            instructions = "Evacuate immediately.",
            isPrototypeMode = true,
            timestampMillis = nowMs,
            smsAuthKey = key
        )
        val parsedEmergency = SentraSmsAuthenticator.verifyIncomingSms(
            rawBody = emergencySms,
            rawSender = "+91 98765-43210",
            authorizedAdminPhones = adminPhones,
            authorizedRecipientPhones = studentPhones,
            authKey = key,
            nowEpochSec = nowSec + 5
        )
        assertTrue(parsedEmergency is SentraSmsAuthenticator.VerifiedSmsResult.EmergencyAlert)
        val alert = parsedEmergency as SentraSmsAuthenticator.VerifiedSmsResult.EmergencyAlert
        assertEquals("SNT7788A", alert.emergencyId)
        assertEquals(EmergencyType.FIRE, alert.emergencyType)
        assertEquals("IIST Block A", alert.location)
        assertTrue(alert.isPrototypeTest)

        // 2. Authenticated All-Clear SMS
        val allClearSms = EmergencyMessageComposer.composeAllClearSms(
            emergencyId = "SNT7788A",
            emergencyType = EmergencyType.FIRE,
            targetZones = listOf("IIST Block A"),
            isPrototypeMode = true,
            timestampMillis = nowMs,
            smsAuthKey = key
        )
        val parsedAllClear = SentraSmsAuthenticator.verifyIncomingSms(
            rawBody = allClearSms,
            rawSender = "9876543210",
            authorizedAdminPhones = adminPhones,
            authorizedRecipientPhones = studentPhones,
            authKey = key,
            nowEpochSec = nowSec + 10
        )
        assertTrue(parsedAllClear is SentraSmsAuthenticator.VerifiedSmsResult.AllClear)
        assertEquals("SNT7788A", (parsedAllClear as SentraSmsAuthenticator.VerifiedSmsResult.AllClear).emergencyId)

        // 3. Authenticated Student Safe ACK SMS
        val ackSms = SentraSmsAuthenticator.composeSignedSafeAckSms(
            emergencyId = "SNT7788A",
            senderName = "Test Student 1",
            authKey = key,
            timestampMillis = nowMs
        )!!
        val parsedAck = SentraSmsAuthenticator.verifyIncomingSms(
            rawBody = ackSms,
            rawSender = "+919876543211",
            authorizedAdminPhones = adminPhones,
            authorizedRecipientPhones = studentPhones,
            authKey = key,
            nowEpochSec = nowSec + 15
        )
        assertTrue(parsedAck is SentraSmsAuthenticator.VerifiedSmsResult.SafeAck)
        val safeAck = parsedAck as SentraSmsAuthenticator.VerifiedSmsResult.SafeAck
        assertEquals("SNT7788A", safeAck.emergencyId)
        assertEquals("Test Student 1", safeAck.senderName)
    }

    @Test
    fun `sms authenticator ignores personal sms and rejects spoofed, tampered, unauthorized, or expired messages`() {
        val key = SentraSmsAuthenticator.generateSmsAuthKey()
        val nowMs = 1_760_000_000_000L
        val nowSec = nowMs / 1000L
        val adminPhones = setOf("+919876543210")
        val studentPhones = setOf("+919876543211")

        // Personal SMS must be completely ignored
        val personal = SentraSmsAuthenticator.verifyIncomingSms(
            rawBody = "Hey, are we meeting at Block A canteen at 4pm?",
            rawSender = "+919876543210",
            authorizedAdminPhones = adminPhones,
            authorizedRecipientPhones = studentPhones,
            authKey = key,
            nowEpochSec = nowSec
        )
        assertTrue(personal is SentraSmsAuthenticator.VerifiedSmsResult.Ignored)

        // Prefix-only unsigned spoof must be rejected
        val unsignedSms = EmergencyMessageComposer.composeEmergencySms(
            emergencyId = "SNTFAKE1",
            emergencyType = EmergencyType.FIRE,
            targetZones = listOf("IIST Block A"),
            instructions = "Test",
            isPrototypeMode = true,
            timestampMillis = nowMs,
            smsAuthKey = null
        )
        assertTrue(
            SentraSmsAuthenticator.verifyIncomingSms(
                rawBody = unsignedSms,
                rawSender = "+919876543210",
                authorizedAdminPhones = adminPhones,
                authorizedRecipientPhones = studentPhones,
                authKey = key,
                nowEpochSec = nowSec
            ) is SentraSmsAuthenticator.VerifiedSmsResult.Rejected
        )

        // Valid signed SMS
        val validSms = EmergencyMessageComposer.composeEmergencySms(
            emergencyId = "SNTREAL1",
            emergencyType = EmergencyType.GAS_LEAK,
            targetZones = listOf("IIST Block B"),
            instructions = "Test",
            isPrototypeMode = true,
            timestampMillis = nowMs,
            smsAuthKey = key
        )

        // Tampered location must fail HMAC verification
        val tamperedSms = validSms.replace("IIST Block B", "Hostel")
        assertTrue(
            SentraSmsAuthenticator.verifyIncomingSms(
                rawBody = tamperedSms,
                rawSender = "+919876543210",
                authorizedAdminPhones = adminPhones,
                authorizedRecipientPhones = studentPhones,
                authKey = key,
                nowEpochSec = nowSec
            ) is SentraSmsAuthenticator.VerifiedSmsResult.Rejected
        )

        // Unauthorized sender must be rejected even with valid signature
        assertTrue(
            SentraSmsAuthenticator.verifyIncomingSms(
                rawBody = validSms,
                rawSender = "+919999999999",
                authorizedAdminPhones = adminPhones,
                authorizedRecipientPhones = studentPhones,
                authKey = key,
                nowEpochSec = nowSec
            ) is SentraSmsAuthenticator.VerifiedSmsResult.Rejected
        )

        // Missing/wrong key must be rejected
        assertTrue(
            SentraSmsAuthenticator.verifyIncomingSms(
                rawBody = validSms,
                rawSender = "+919876543210",
                authorizedAdminPhones = adminPhones,
                authorizedRecipientPhones = studentPhones,
                authKey = "",
                nowEpochSec = nowSec
            ) is SentraSmsAuthenticator.VerifiedSmsResult.Rejected
        )

        // Expired message (> 15 minutes old) must be rejected
        assertTrue(
            SentraSmsAuthenticator.verifyIncomingSms(
                rawBody = validSms,
                rawSender = "+919876543210",
                authorizedAdminPhones = adminPhones,
                authorizedRecipientPhones = studentPhones,
                authKey = key,
                nowEpochSec = nowSec + SentraSmsAuthenticator.MAX_SMS_AGE_SECONDS + 30
            ) is SentraSmsAuthenticator.VerifiedSmsResult.Rejected
        )
    }

    @Test
    fun `emergency channel formatter outputs honest channel labels for history`() {
        assertEquals("Firebase Push", EmergencyChannelFormatter.toDisplayLabel(OperatingMode.ONLINE.name))
        assertEquals("Local Wi-Fi", EmergencyChannelFormatter.toDisplayLabel(OperatingMode.LOCAL_WIFI.name))
        assertEquals("SIM SMS", EmergencyChannelFormatter.toDisplayLabel(OperatingMode.OFFLINE_CELLULAR_SMS.name))
        assertEquals("Local Queue", EmergencyChannelFormatter.toDisplayLabel(OperatingMode.NO_NETWORK.name))

        val fallbackLog = DeliveryLogEntity(
            logId = "sms_1",
            emergencyId = "SNT1",
            recipientId = "r1",
            recipientName = "Student 1",
            channel = DeliveryChannel.SIM_SMS.name,
            status = DeliveryStatus.SMS_SENT.name,
            attemptedAt = 1000L
        )
        assertEquals(
            "Firebase Push + SIM SMS",
            EmergencyChannelFormatter.toDisplayLabel(OperatingMode.ONLINE.name, listOf(fallbackLog))
        )
    }
}
