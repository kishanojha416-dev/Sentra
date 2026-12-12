package com.example.domain

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import com.example.data.local.DeliveryLogDao
import com.example.data.local.DeliveryLogEntity
import com.example.data.local.RecipientEntity
import com.example.data.local.SentraPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed class SmsDispatchOutcome {
    data class Initiated(
        val dispatchedCount: Int,
        val skippedDuplicateCount: Int,
        val skippedInvalidCount: Int
    ) : SmsDispatchOutcome()

    data class PermissionRequired(val message: String) : SmsDispatchOutcome()
    data class Unavailable(val reason: String) : SmsDispatchOutcome()
}

/**
 * Real Android SmsManager engine for SENTRA offline cellular emergency alerts.
 * - Uses physical device SIM & dual-SIM active SMS subscription
 * - Handles single-part and multipart SMS messages off the main thread
 * - Tracks real SENT and DELIVERED PendingIntent broadcast callbacks per recipient
 * - Releases completed tracking maps promptly to prevent unbounded memory growth
 * - Enforces duplicate-send prevention and never logs sensitive phone numbers
 */
class SentraSmsManager(
    private val context: Context,
    private val deliveryLogDao: DeliveryLogDao,
    private val preferences: SentraPreferences,
    private val connectivityMonitor: ConnectivityMonitor,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val requestCodeGen = AtomicInteger(10000)

    // Bounded active-send tracking maps (cleaned up after delivery/failure/timeout)
    private val inFlightKeys = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val logToDedupeKey = ConcurrentHashMap<String, String>()
    private val sentPartsTracker = ConcurrentHashMap<String, AtomicInteger>()
    private val deliveredPartsTracker = ConcurrentHashMap<String, AtomicInteger>()
    private val failureDetected = ConcurrentHashMap<String, Boolean>()

    private val receiversRegistered = AtomicBoolean(false)

    private val sentReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val logId = intent?.getStringExtra(EXTRA_LOG_ID) ?: return
            val result = resultCode
            scope.launch {
                if (result == Activity.RESULT_OK) {
                    val remaining = sentPartsTracker[logId]?.decrementAndGet() ?: 0
                    if (remaining <= 0 && failureDetected[logId] != true) {
                        sentPartsTracker.remove(logId)
                        val now = System.currentTimeMillis()
                        deliveryLogDao.updateLogStatus(
                            logId = logId,
                            status = DeliveryStatus.SMS_SENT.name,
                            sentAt = now,
                            failureReason = null
                        )
                        preferences.setLastSmsResultSummary("SMS Sent (awaiting carrier receipt)")
                        scheduleDeliveryConfirmationTimeout(logId)
                    }
                } else {
                    failureDetected[logId] = true
                    cleanupTracker(logId)
                    val reason = mapSmsErrorCode(result)
                    deliveryLogDao.updateLogStatus(
                        logId = logId,
                        status = DeliveryStatus.FAILED.name,
                        failureReason = reason
                    )
                    preferences.setLastSmsResultSummary("SMS Failed: $reason")
                }
            }
        }
    }

    private val deliveredReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val logId = intent?.getStringExtra(EXTRA_LOG_ID) ?: return
            val result = resultCode
            scope.launch {
                if (result == Activity.RESULT_OK) {
                    val remaining = deliveredPartsTracker[logId]?.decrementAndGet() ?: 0
                    if (remaining <= 0) {
                        cleanupTracker(logId)
                        deliveryLogDao.updateLogStatus(
                            logId = logId,
                            status = DeliveryStatus.SMS_DELIVERED_CONFIRMED.name,
                            deliveredAt = System.currentTimeMillis(),
                            failureReason = null
                        )
                        preferences.setLastSmsResultSummary("SMS Delivered — Carrier Confirmed")
                    }
                } else {
                    cleanupTracker(logId)
                    deliveryLogDao.updateLogStatus(
                        logId = logId,
                        status = DeliveryStatus.DELIVERY_UNCONFIRMED.name,
                        failureReason = "Carrier delivery confirmation unavailable (status $result)"
                    )
                    preferences.setLastSmsResultSummary("SMS Sent — Delivery Confirmation Unavailable")
                }
            }
        }
    }

    fun registerReceivers() {
        if (!receiversRegistered.compareAndSet(false, true)) return
        try {
            ContextCompat.registerReceiver(
                context,
                sentReceiver,
                IntentFilter(ACTION_SMS_SENT),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            ContextCompat.registerReceiver(
                context,
                deliveredReceiver,
                IntentFilter(ACTION_SMS_DELIVERED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (_: Exception) {
            receiversRegistered.set(false)
        }
    }

    fun unregisterReceivers() {
        if (!receiversRegistered.compareAndSet(true, false)) return
        runCatching { context.unregisterReceiver(sentReceiver) }
        runCatching { context.unregisterReceiver(deliveredReceiver) }
    }

    fun pruneCompletedTrackers() {
        if (sentPartsTracker.size > MAX_TRACKER_ENTRIES) sentPartsTracker.clear()
        if (deliveredPartsTracker.size > MAX_TRACKER_ENTRIES) deliveredPartsTracker.clear()
        if (failureDetected.size > MAX_TRACKER_ENTRIES) failureDetected.clear()
        if (inFlightKeys.size > MAX_TRACKER_ENTRIES) inFlightKeys.clear()
        if (logToDedupeKey.size > MAX_TRACKER_ENTRIES) logToDedupeKey.clear()
    }

    private fun cleanupTracker(logId: String) {
        sentPartsTracker.remove(logId)
        deliveredPartsTracker.remove(logId)
        failureDetected.remove(logId)
        logToDedupeKey.remove(logId)?.let { inFlightKeys.remove(it) }
    }

    suspend fun sendEmergencySmsBatch(
        emergencyId: String,
        recipients: List<RecipientEntity>,
        messageBody: String,
        tagSuffix: String = "ALERT"
    ): SmsDispatchOutcome = withContext(Dispatchers.IO) {
        if (!hasSendSmsPermission()) {
            return@withContext SmsDispatchOutcome.PermissionRequired(
                "SEND_SMS permission is required for direct SIM transmission. You may grant permission or open the native SMS app manually."
            )
        }

        val simStatus = connectivityMonitor.evaluateCurrentState().simStatus
        if (!simStatus.hasTelephonyHardware) {
            return@withContext SmsDispatchOutcome.Unavailable("Device does not have cellular telephony hardware.")
        }
        if (simStatus.isAirplaneMode) {
            return@withContext SmsDispatchOutcome.Unavailable("Airplane mode is enabled. Cellular SMS transmission is unavailable.")
        }
        if (!simStatus.simReady || !simStatus.cellularServiceAvailable) {
            return@withContext SmsDispatchOutcome.Unavailable("SIM or cellular service unavailable: ${simStatus.cellularStatusLabel}")
        }

        registerReceivers()

        val preferredSubId = preferences.getSnapshot().preferredSmsSubscriptionId
        val targetSubId = resolvePreferredSubscriptionId(preferredSubId, simStatus)
        val smsManager = resolveSmsManager(targetSubId)
            ?: return@withContext SmsDispatchOutcome.Unavailable("Unable to acquire Android SmsManager for active SIM.")

        var dispatched = 0
        var skippedDuplicate = 0
        var skippedInvalid = 0

        for (recipient in recipients) {
            val normalizedPhone = PhoneNumberValidator.normalizeIndianPhone(recipient.phoneNumber)
            if (normalizedPhone == null) {
                skippedInvalid++
                continue
            }

            val dedupeKey = "${emergencyId}_${recipient.recipientId}_$tagSuffix"
            val existing = deliveryLogDao.findExistingLog(
                emergencyId = emergencyId,
                recipientId = recipient.recipientId,
                channel = DeliveryChannel.SIM_SMS.name
            )
            if (tagSuffix == "ALERT" && existing != null &&
                existing.status != DeliveryStatus.FAILED.name &&
                existing.status != DeliveryStatus.PENDING.name
            ) {
                skippedDuplicate++
                continue
            }
            if (!inFlightKeys.add(dedupeKey)) {
                skippedDuplicate++
                continue
            }

            val logId = if (tagSuffix == "ALERT" && existing != null) {
                existing.logId
            } else {
                "sms_${emergencyId}_${recipient.recipientId}_${System.currentTimeMillis()}"
            }

            val now = System.currentTimeMillis()
            deliveryLogDao.upsertLog(
                DeliveryLogEntity(
                    logId = logId,
                    emergencyId = emergencyId,
                    recipientId = recipient.recipientId,
                    recipientName = recipient.name,
                    channel = DeliveryChannel.SIM_SMS.name,
                    status = DeliveryStatus.SENDING.name,
                    attemptedAt = now
                )
            )

            try {
                val parts = smsManager.divideMessage(messageBody)
                val partCount = parts.size.coerceAtLeast(1)
                logToDedupeKey[logId] = dedupeKey
                sentPartsTracker[logId] = AtomicInteger(partCount)
                deliveredPartsTracker[logId] = AtomicInteger(partCount)
                failureDetected[logId] = false

                if (partCount == 1) {
                    val sentPi = buildPendingIntent(ACTION_SMS_SENT, logId, 1, 0)
                    val deliveredPi = buildPendingIntent(ACTION_SMS_DELIVERED, logId, 1, 0)
                    smsManager.sendTextMessage(normalizedPhone, null, parts.first(), sentPi, deliveredPi)
                } else {
                    val sentIntents = ArrayList<PendingIntent>(partCount)
                    val deliveredIntents = ArrayList<PendingIntent>(partCount)
                    for (idx in 0 until partCount) {
                        sentIntents.add(buildPendingIntent(ACTION_SMS_SENT, logId, partCount, idx))
                        deliveredIntents.add(buildPendingIntent(ACTION_SMS_DELIVERED, logId, partCount, idx))
                    }
                    smsManager.sendMultipartTextMessage(
                        normalizedPhone,
                        null,
                        parts,
                        sentIntents,
                        deliveredIntents
                    )
                }
                dispatched++
            } catch (e: SecurityException) {
                cleanupTracker(logId)
                inFlightKeys.remove(dedupeKey)
                deliveryLogDao.updateLogStatus(
                    logId = logId,
                    status = DeliveryStatus.FAILED.name,
                    failureReason = "SMS permission revoked during send"
                )
                preferences.setLastSmsResultSummary("Failed: SEND_SMS permission denied")
            } catch (e: Exception) {
                cleanupTracker(logId)
                inFlightKeys.remove(dedupeKey)
                val err = e.localizedMessage ?: "SmsManager exception"
                deliveryLogDao.updateLogStatus(
                    logId = logId,
                    status = DeliveryStatus.FAILED.name,
                    failureReason = err
                )
                preferences.setLastSmsResultSummary("Failed: $err")
            }
        }

        SmsDispatchOutcome.Initiated(
            dispatchedCount = dispatched,
            skippedDuplicateCount = skippedDuplicate,
            skippedInvalidCount = skippedInvalid
        )
    }

    /**
     * Sends a single authenticated Student safety acknowledgement SMS back to an explicitly authorized
     * Admin phone number. Strictly deduplicated per incident ID so it can never loop or double-send.
     */
    suspend fun sendReturnSafeAckSms(
        emergencyId: String,
        adminPhone: String,
        messageBody: String
    ): SmsDispatchOutcome = withContext(Dispatchers.IO) {
        if (!hasSendSmsPermission()) {
            return@withContext SmsDispatchOutcome.PermissionRequired(
                "SEND_SMS permission is required to send a Safe acknowledgement SMS."
            )
        }
        val normalizedAdmin = PhoneNumberValidator.normalizeIndianPhone(adminPhone)
            ?: return@withContext SmsDispatchOutcome.Unavailable("Authorized Admin +91 phone number is invalid.")

        val simStatus = connectivityMonitor.evaluateCurrentState().simStatus
        if (!simStatus.hasTelephonyHardware || simStatus.isAirplaneMode || !simStatus.simReady || !simStatus.cellularServiceAvailable) {
            return@withContext SmsDispatchOutcome.Unavailable("Cellular SIM service unavailable: ${simStatus.cellularStatusLabel}")
        }

        val dedupeKey = "SAFE_ACK_${emergencyId.trim().uppercase()}"
        if (!inFlightKeys.add(dedupeKey)) {
            return@withContext SmsDispatchOutcome.Initiated(
                dispatchedCount = 0,
                skippedDuplicateCount = 1,
                skippedInvalidCount = 0
            )
        }

        registerReceivers()
        val preferredSubId = preferences.getSnapshot().preferredSmsSubscriptionId
        val targetSubId = resolvePreferredSubscriptionId(preferredSubId, simStatus)
        val smsManager = resolveSmsManager(targetSubId)
            ?: run {
                inFlightKeys.remove(dedupeKey)
                return@withContext SmsDispatchOutcome.Unavailable("Unable to acquire Android SmsManager for active SIM.")
            }

        val logId = "ack_sms_${emergencyId.trim().uppercase()}_${System.currentTimeMillis()}"
        return@withContext try {
            val parts = smsManager.divideMessage(messageBody)
            val partCount = parts.size.coerceAtLeast(1)
            logToDedupeKey[logId] = dedupeKey
            sentPartsTracker[logId] = AtomicInteger(partCount)
            deliveredPartsTracker[logId] = AtomicInteger(partCount)
            failureDetected[logId] = false

            if (partCount == 1) {
                val sentPi = buildPendingIntent(ACTION_SMS_SENT, logId, 1, 0)
                val deliveredPi = buildPendingIntent(ACTION_SMS_DELIVERED, logId, 1, 0)
                smsManager.sendTextMessage(normalizedAdmin, null, parts.first(), sentPi, deliveredPi)
            } else {
                val sentIntents = ArrayList<PendingIntent>(partCount)
                val deliveredIntents = ArrayList<PendingIntent>(partCount)
                for (idx in 0 until partCount) {
                    sentIntents.add(buildPendingIntent(ACTION_SMS_SENT, logId, partCount, idx))
                    deliveredIntents.add(buildPendingIntent(ACTION_SMS_DELIVERED, logId, partCount, idx))
                }
                smsManager.sendMultipartTextMessage(normalizedAdmin, null, parts, sentIntents, deliveredIntents)
            }
            preferences.setLastSmsResultSummary("Safe ACK SMS dispatched to ${PhoneNumberValidator.maskForLog(normalizedAdmin)}")
            SmsDispatchOutcome.Initiated(dispatchedCount = 1, skippedDuplicateCount = 0, skippedInvalidCount = 0)
        } catch (e: SecurityException) {
            cleanupTracker(logId)
            inFlightKeys.remove(dedupeKey)
            preferences.setLastSmsResultSummary("Safe ACK SMS Failed: SEND_SMS permission denied")
            SmsDispatchOutcome.PermissionRequired("SEND_SMS permission denied.")
        } catch (e: Exception) {
            cleanupTracker(logId)
            inFlightKeys.remove(dedupeKey)
            val err = e.localizedMessage ?: "SmsManager exception"
            preferences.setLastSmsResultSummary("Safe ACK SMS Failed: $err")
            SmsDispatchOutcome.Unavailable(err)
        }
    }

    private fun resolvePreferredSubscriptionId(preferredSubId: Int, simStatus: SimStatus): Int {
        if (preferredSubId > 0) {
            val available = simStatus.availableSubscriptions
            if (available.isEmpty() || available.any { it.subscriptionId == preferredSubId }) {
                return preferredSubId
            }
        }
        return simStatus.activeSmsSubscriptionId
    }

    fun buildManualSmsIntent(phoneNumbers: List<String>, messageBody: String): Intent {
        val validNumbers = phoneNumbers.mapNotNull { PhoneNumberValidator.normalizeIndianPhone(it) }
        val smstoUri = Uri.parse("smsto:${validNumbers.joinToString(";")}")
        return Intent(Intent.ACTION_SENDTO, smstoUri).apply {
            putExtra("sms_body", messageBody)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun scheduleDeliveryConfirmationTimeout(logId: String) {
        scope.launch {
            delay(DELIVERY_REPORT_TIMEOUT_MS)
            val current = deliveryLogDao.getLogById(logId)
            cleanupTracker(logId)
            if (current != null && current.status == DeliveryStatus.SMS_SENT.name) {
                deliveryLogDao.updateLogStatus(
                    logId = logId,
                    status = DeliveryStatus.DELIVERY_UNCONFIRMED.name,
                    failureReason = "Carrier delivery confirmation unavailable within 45s"
                )
                preferences.setLastSmsResultSummary("SMS Sent — Delivery Confirmation Unavailable")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveSmsManager(subscriptionId: Int): SmsManager? {
        return try {
            val base = context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
                subscriptionId > 0
            ) {
                base.createForSubscriptionId(subscriptionId)
            } else if (subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && subscriptionId > 0) {
                SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            } else {
                base
            }
        } catch (_: Exception) {
            try {
                context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun buildPendingIntent(
        action: String,
        logId: String,
        totalParts: Int,
        partIndex: Int
    ): PendingIntent {
        val intent = Intent(action).apply {
            setPackage(context.packageName)
            putExtra(EXTRA_LOG_ID, logId)
            putExtra(EXTRA_TOTAL_PARTS, totalParts)
            putExtra(EXTRA_PART_INDEX, partIndex)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(
            context,
            requestCodeGen.incrementAndGet(),
            intent,
            flags
        )
    }

    private fun hasSendSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    private fun mapSmsErrorCode(resultCode: Int): String = when (resultCode) {
        SmsManager.RESULT_ERROR_GENERIC_FAILURE -> "Carrier generic failure (check SIM balance/network)"
        SmsManager.RESULT_ERROR_NO_SERVICE -> "No cellular service available"
        SmsManager.RESULT_ERROR_NULL_PDU -> "Invalid SMS PDU"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "Cellular radio is off / Airplane Mode"
        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "Carrier SMS rate limit exceeded"
        SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED -> "Short code blocked by carrier"
        SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED -> "Short code permanently blocked"
        else -> "SMS send failed (code $resultCode)"
    }

    companion object {
        const val ACTION_SMS_SENT = "com.sentinelsquad.sentra.SMS_SENT"
        const val ACTION_SMS_DELIVERED = "com.sentinelsquad.sentra.SMS_DELIVERED"
        private const val EXTRA_LOG_ID = "extra_log_id"
        private const val EXTRA_TOTAL_PARTS = "extra_total_parts"
        private const val EXTRA_PART_INDEX = "extra_part_index"
        private const val DELIVERY_REPORT_TIMEOUT_MS = 45_000L
        private const val MAX_TRACKER_ENTRIES = 200
    }
}
