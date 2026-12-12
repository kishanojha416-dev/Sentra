package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.AcknowledgementEntity
import com.example.data.local.DeliveryLogEntity
import com.example.data.local.EmergencyEntity
import com.example.data.local.RecipientEntity
import com.example.data.local.SentraSettingsState
import com.example.domain.ConnectivitySnapshot
import com.example.domain.DeliveryStatus
import com.example.domain.EmergencyChannelFormatter
import com.example.domain.EmergencyMessageComposer
import com.example.domain.EmergencyStatus
import com.example.domain.EmergencyType
import com.example.domain.LocalIncidentAckSummary
import com.example.domain.PhoneNumberValidator
import com.example.domain.SyncStatus
import com.example.ui.components.StatusPill
import com.example.ui.components.formatElapsed
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.LocalSentraColors
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SafeGreen
import kotlinx.coroutines.delay

@Composable
fun LiveMonitoringScreen(
    selectedEmergencyId: String?,
    isAdmin: Boolean,
    currentUserId: String,
    emergencies: List<EmergencyEntity>,
    recipients: List<RecipientEntity>,
    deliveryLogs: List<DeliveryLogEntity>,
    acknowledgements: List<AcknowledgementEntity>,
    settings: SentraSettingsState,
    connectivity: ConnectivitySnapshot,
    localAckSummary: LocalIncidentAckSummary? = null,
    isLocalPrototypeMode: Boolean = false,
    isAlarmPlaying: Boolean = false,
    onMuteAlarm: () -> Unit = {},
    onRefreshLocalStats: () -> Unit = {},
    onBack: () -> Unit,
    onTriggerSmsFallback: (String) -> Unit,
    onDeclareAllClear: (String, Boolean) -> Unit,
    onMarkSafe: (String) -> Unit
) {
    val ext = LocalSentraColors.current
    val emergency = remember(selectedEmergencyId, emergencies) {
        emergencies.firstOrNull { it.emergencyId == selectedEmergencyId }
            ?: emergencies.firstOrNull()
    }

    var showAllClearDialog by remember { mutableStateOf(false) }
    var sendSmsForAllClear by remember {
        mutableStateOf(!connectivity.isInternetAvailable && connectivity.simStatus.cellularServiceAvailable)
    }

    if (emergency == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Alert not found.", color = ext.secondaryText)
        }
        return
    }

    LaunchedEffect(emergency.emergencyId, isLocalPrototypeMode) {
        if (isLocalPrototypeMode) {
            onRefreshLocalStats()
        }
    }

    val type = remember(emergency.emergencyType) { EmergencyType.fromCode(emergency.emergencyType) }
    val recipientsById = remember(recipients) {
        recipients.associateBy { it.recipientId }
    }
    val targeted = remember(recipients, emergency.targetZones) {
        EmergencyMessageComposer.filterTargetedRecipients(recipients, emergency.zoneList())
    }
    val logsForAlert = remember(deliveryLogs, emergency.emergencyId) {
        deliveryLogs.filter { it.emergencyId == emergency.emergencyId }
    }
    val acksForAlert = remember(acknowledgements, emergency.emergencyId) {
        acknowledgements.filter { it.emergencyId == emergency.emergencyId }
    }

    // Single-pass summary aggregation remembered per alert logs
    val stats = remember(logsForAlert) {
        var sent = 0
        var confirmed = 0
        var unconfirmed = 0
        var failed = 0
        for (log in logsForAlert) {
            when (log.status) {
                DeliveryStatus.SMS_SENT.name -> sent++
                DeliveryStatus.SMS_DELIVERED_CONFIRMED.name -> {
                    sent++
                    confirmed++
                }
                DeliveryStatus.PUSH_RECEIPT_CONFIRMED.name -> confirmed++
                DeliveryStatus.DELIVERY_UNCONFIRMED.name -> unconfirmed++
                DeliveryStatus.FAILED.name -> failed++
            }
        }
        intArrayOf(sent, confirmed, unconfirmed, failed)
    }
    val smsSentCount = stats[0]
    val deliveredConfirmedCount = stats[1]
    val unconfirmedCount = stats[2]
    val failedCount = stats[3]
    val safeAcks = acksForAlert.size
    val smsAckCount = remember(acksForAlert) {
        acksForAlert.count { it.syncStatus == SyncStatus.SMS_CONFIRMED.name }
    }
    val formattedChannel = remember(emergency.deliveryMode, logsForAlert) {
        EmergencyChannelFormatter.toDisplayLabel(emergency.deliveryMode, logsForAlert)
    }
    val isResolved = emergency.status == EmergencyStatus.RESOLVED.name

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("alert_detail_back_button")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                    Spacer(Modifier.width(4.dp))
                    Column {
                        Text("Alert Details", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = emergency.emergencyId,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = MonoFontFamily,
                            color = ext.secondaryText
                        )
                    }
                }
            }

            // Summary Header
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ext.subtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = type.displayName,
                                style = MaterialTheme.typography.headlineSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            StatusPill(
                                text = if (isResolved) "All Clear" else emergency.status,
                                bgColor = if (isResolved) ext.lightGreenSurface else ext.lightRedSurface,
                                fgColor = if (isResolved) ext.safeGreen else ext.emergencyRed
                            )
                        }
                        Text(
                            text = "${emergency.targetZones} · ${formatTimestamp(emergency.createdAt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.secondaryText
                        )
                        ElapsedTimerLine(
                            emergencyId = emergency.emergencyId,
                            createdAt = emergency.createdAt,
                            resolvedAt = emergency.resolvedAt,
                            isResolved = isResolved,
                            channelLabel = formattedChannel
                        )
                        HorizontalDivider(color = ext.subtleBorder, modifier = Modifier.padding(vertical = 6.dp))
                        Text(
                            text = emergency.instructions,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Real Event-Based Delivery Breakdown
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, ext.subtleBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Transmission Summary", style = MaterialTheme.typography.titleMedium)
                        DetailStatRow("Channel Used", formattedChannel)
                        if (localAckSummary != null) {
                            DetailStatRow("Registered students", localAckSummary.registeredStudents.toString())
                            DetailStatRow("Acknowledged safe (Local/Cloud)", localAckSummary.acknowledgedSafe.toString())
                            DetailStatRow("Awaiting response", localAckSummary.awaitingResponse.toString())
                            HorizontalDivider(color = ext.subtleBorder)
                        }
                        DetailStatRow("Targeted Recipients (SMS)", targeted.size.toString())
                        DetailStatRow("Sent (SMS / Cloud)", smsSentCount.toString())
                        DetailStatRow("Delivery Confirmed", deliveredConfirmedCount.toString())
                        DetailStatRow("Delivery Unconfirmed", unconfirmedCount.toString())
                        DetailStatRow("Failed", failedCount.toString())
                        if (smsAckCount > 0) {
                            DetailStatRow("Acknowledged Safe (SIM SMS)", smsAckCount.toString())
                        }
                        if (localAckSummary == null) {
                            DetailStatRow("Acknowledged Safe (Total)", safeAcks.toString())
                        }
                    }
                }
            }

            // Role-appropriate primary actions
            if (!isResolved) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (isAdmin) {
                            if (connectivity.simStatus.cellularServiceAvailable) {
                                OutlinedButton(
                                    onClick = { onTriggerSmsFallback(emergency.emergencyId) },
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, ext.subtleBorder),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp)
                                        .testTag("trigger_sms_fallback_button")
                                ) {
                                    Icon(Icons.Outlined.Sms, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Send SMS Fallback to Unconfirmed")
                                }
                            }
                            Button(
                                onClick = {
                                    sendSmsForAllClear = !connectivity.isInternetAvailable &&
                                        connectivity.simStatus.cellularServiceAvailable
                                    showAllClearDialog = true
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SafeGreen, contentColor = Color.White),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .testTag("declare_all_clear_button")
                            ) {
                                Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Declare All Clear", fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            val myAck = acksForAlert.firstOrNull { it.userId == currentUserId }
                            if (myAck == null) {
                                Button(
                                    onClick = { onMarkSafe(emergency.emergencyId) },
                                    colors = ButtonDefaults.buttonColors(containerColor = SafeGreen, contentColor = Color.White),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(54.dp)
                                ) {
                                    Text("I AM SAFE", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        if (isAlarmPlaying) {
                            OutlinedButton(
                                onClick = onMuteAlarm,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, ext.emergencyRed.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("detail_mute_alarm_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.VolumeOff,
                                    contentDescription = "Mute Alarm",
                                    tint = ext.emergencyRed,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Mute Alarm", color = ext.emergencyRed, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // Recipient Transmission Logs
            if (logsForAlert.isNotEmpty()) {
                item {
                    Text("Recipients (${logsForAlert.size})", style = MaterialTheme.typography.titleMedium)
                }
                items(
                    items = logsForAlert,
                    key = { it.logId },
                    contentType = { "delivery_log_row" }
                ) { log ->
                    val rec = recipientsById[log.recipientId]
                    val maskedPhone = remember(rec?.phoneNumber) {
                        rec?.phoneNumber?.takeIf { it.isNotBlank() }
                            ?.let { PhoneNumberValidator.maskForLog(it) } ?: "No phone"
                    }
                    val parsedStatus = remember(log.status) {
                        runCatching { DeliveryStatus.valueOf(log.status) }
                            .getOrDefault(DeliveryStatus.PENDING)
                    }
                    val dotColor = when (parsedStatus) {
                        DeliveryStatus.SMS_DELIVERED_CONFIRMED,
                        DeliveryStatus.PUSH_RECEIPT_CONFIRMED -> ext.safeGreen
                        DeliveryStatus.FAILED -> ext.emergencyRed
                        DeliveryStatus.SMS_SENT,
                        DeliveryStatus.CLOUD_ACCEPTED -> MaterialTheme.colorScheme.onSurface
                        else -> ext.warningAmber
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = log.recipientName.ifBlank { log.recipientId },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "${log.channel} · $maskedPhone",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = MonoFontFamily,
                                color = ext.secondaryText
                            )
                            if (!log.failureReason.isNullOrBlank()) {
                                Text(
                                    text = log.failureReason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.emergencyRed
                                )
                            }
                        }
                        Text(
                            text = parsedStatus.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = dotColor
                        )
                    }
                    HorizontalDivider(color = ext.subtleBorder.copy(alpha = 0.6f))
                }
            }

            // Safety Acknowledgements (clearly distinguishing SIM SMS vs Cloud/Local)
            if (acksForAlert.isNotEmpty()) {
                item {
                    Text("Safety Acknowledgements (${acksForAlert.size})", style = MaterialTheme.typography.titleMedium)
                }
                items(
                    items = acksForAlert,
                    key = { it.acknowledgementId },
                    contentType = { "ack_row" }
                ) { ack ->
                    val isSmsAck = ack.syncStatus == SyncStatus.SMS_CONFIRMED.name
                    val sourceLabel = when (ack.syncStatus) {
                        SyncStatus.SMS_CONFIRMED.name -> "via SIM SMS"
                        SyncStatus.SYNCED.name -> "via Cloud / Local"
                        else -> "Recorded Locally"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(ext.safeGreen)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = ack.userName.ifBlank { ack.userId },
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "${formatTimestamp(ack.acknowledgedAt)} · $sourceLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.secondaryText
                            )
                        }
                        StatusPill(
                            text = if (isSmsAck) "SMS Safe" else "Safe",
                            bgColor = ext.lightGreenSurface,
                            fgColor = ext.safeGreen
                        )
                    }
                    HorizontalDivider(color = ext.subtleBorder.copy(alpha = 0.6f))
                }
            }
        }
    }

    if (showAllClearDialog) {
        AlertDialog(
            onDismissRequest = { showAllClearDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Declare All Clear?", fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(
                        "Mark ${type.displayName} (${emergency.emergencyId}) at ${emergency.targetZones} as resolved.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (connectivity.simStatus.cellularServiceAvailable) {
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = sendSmsForAllClear, onCheckedChange = { sendSmsForAllClear = it })
                            Text("Send All Clear via SIM SMS", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAllClearDialog = false
                        onDeclareAllClear(emergency.emergencyId, sendSmsForAllClear)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SafeGreen),
                    modifier = Modifier.testTag("confirm_all_clear_button")
                ) {
                    Text("Declare All Clear", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAllClearDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ElapsedTimerLine(
    emergencyId: String,
    createdAt: Long,
    resolvedAt: Long?,
    isResolved: Boolean,
    channelLabel: String
) {
    val ext = LocalSentraColors.current
    var nowMillis by remember(emergencyId, isResolved) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(emergencyId, isResolved) {
        while (!isResolved) {
            nowMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }
    val endRef = resolvedAt ?: nowMillis
    val elapsedSeconds = ((endRef - createdAt) / 1000L).coerceAtLeast(0L)
    Text(
        text = "Elapsed: ${formatElapsed(elapsedSeconds)} · Channel: $channelLabel",
        style = MaterialTheme.typography.bodySmall,
        color = ext.secondaryText
    )
}

@Composable
private fun DetailStatRow(label: String, value: String) {
    val ext = LocalSentraColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = ext.secondaryText)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = MonoFontFamily, fontWeight = FontWeight.SemiBold)
    }
}
