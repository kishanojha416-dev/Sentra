package com.example.domain

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.example.SentraApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Restricted BroadcastReceiver for incoming SENTRA emergency & acknowledgement SMS messages.
 *
 * Privacy & security guarantees:
 * - Only inspects SMS messages whose reassembled body starts with a SENTRA marker
 *   ([SENTRA TEST], [SENTRA ALERT], or [SENTRA ALL CLEAR]). All unrelated personal/carrier
 *   SMS messages are ignored immediately without ever storing, logging, or uploading them.
 * - Requires BOTH sender allowlist match AND constant-time HMAC-SHA256 cryptographic signature
 *   verification (using the locally provisioned Offline SMS Auth Key) AND timestamp freshness.
 * - Never auto-replies to incoming SMS (prevents SMS loops and unsolicited carrier charges).
 * - Deduplicates against FCM and Local Wi-Fi alerts via SentraRepository + EmergencyAlertSoundManager.
 */
class SentraSmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = runCatching {
            Telephony.Sms.Intents.getMessagesFromIntent(intent)
        }.getOrNull() ?: return
        if (messages.isEmpty()) return

        // Reassemble multipart SMS messages grouped by originating address
        val bodiesBySender = LinkedHashMap<String, StringBuilder>()
        for (sms in messages) {
            val sender = sms?.originatingAddress ?: continue
            val bodyPart = sms.messageBody ?: continue
            bodiesBySender.getOrPut(sender) { StringBuilder() }.append(bodyPart)
        }

        // Fast-path filter: completely ignore non-SENTRA personal SMS before touching disk/coroutines
        val sentraCandidates = bodiesBySender
            .mapValues { it.value.toString().trim() }
            .filterValues { SentraSmsAuthenticator.hasSentraMarker(it) }

        if (sentraCandidates.isEmpty()) return

        val app = context.applicationContext as? SentraApplication ?: return
        val pendingResult = goAsync()

        app.container.applicationScope.launch(Dispatchers.IO) {
            try {
                SentraNotificationHelper.ensureChannel(app)
                app.container.alertSoundManager.ensureHydrated()

                val settings = app.container.preferences.getSnapshot()
                val authKey = app.container.credentialStore.getSmsAuthKey()
                val authorizedAdminPhones = settings.authorizedAdminPhones
                    .mapNotNull { PhoneNumberValidator.normalizeIndianPhone(it) }
                    .toSet()
                val approvedRecipientPhones = app.container.database.recipientDao()
                    .getAllRecipientsOnce()
                    .filter { it.smsConsent && it.activeStatus }
                    .mapNotNull { PhoneNumberValidator.normalizeIndianPhone(it.phoneNumber) }
                    .toSet()

                for ((rawSender, fullBody) in sentraCandidates) {
                    when (
                        val verified = SentraSmsAuthenticator.verifyIncomingSms(
                            rawBody = fullBody,
                            rawSender = rawSender,
                            authorizedAdminPhones = authorizedAdminPhones,
                            authorizedRecipientPhones = approvedRecipientPhones,
                            authKey = authKey
                        )
                    ) {
                        is SentraSmsAuthenticator.VerifiedSmsResult.Ignored -> Unit

                        is SentraSmsAuthenticator.VerifiedSmsResult.Rejected -> {
                            app.container.preferences.setLastSentraSmsReceivedSummary(
                                "Rejected unverified SENTRA SMS: ${verified.reason}"
                            )
                        }

                        is SentraSmsAuthenticator.VerifiedSmsResult.EmergencyAlert -> {
                            app.container.repository.handleIncomingVerifiedSmsEmergency(verified)
                        }

                        is SentraSmsAuthenticator.VerifiedSmsResult.AllClear -> {
                            app.container.repository.handleIncomingVerifiedSmsAllClear(verified)
                        }

                        is SentraSmsAuthenticator.VerifiedSmsResult.SafeAck -> {
                            app.container.repository.handleIncomingVerifiedSmsAck(verified)
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
