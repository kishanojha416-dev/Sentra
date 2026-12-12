package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.AcknowledgementEntity
import com.example.data.local.EmergencyEntity
import com.example.data.local.SentraSettingsState
import com.example.domain.AuthSession
import com.example.domain.ConnectivitySnapshot
import com.example.domain.EmergencyChannelFormatter
import com.example.domain.EmergencyType
import com.example.domain.OperatingMode
import com.example.domain.SyncStatus
import com.example.ui.components.EmergencyContactsSheet
import com.example.ui.components.MinimalConnectivityRow
import com.example.ui.components.SentraMinimalHeader
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.LocalSentraColors
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.SafeGreen

@Composable
fun StudentHomeScreen(
    session: AuthSession,
    settings: SentraSettingsState,
    connectivity: ConnectivitySnapshot,
    activeEmergencies: List<EmergencyEntity>,
    acknowledgements: List<AcknowledgementEntity>,
    isAlarmPlaying: Boolean = false,
    onMuteAlarm: () -> Unit = {},
    onProfileClick: () -> Unit,
    onMarkSafe: (String) -> Unit,
    onSendSafeAckSms: (String) -> Unit = {},
    onOpenSafetyGuide: () -> Unit,
    onOpenCampusMap: () -> Unit
) {
    val ext = LocalSentraColors.current
    val latestActive = activeEmergencies.firstOrNull()
    var showContactsSheet by remember { mutableStateOf(false) }
    var showManualSmsDialog by remember { mutableStateOf(false) }
    var manualAlertId by remember { mutableStateOf("") }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            SentraMinimalHeader(
                session = session,
                onProfileClick = onProfileClick
            )
            Spacer(Modifier.height(6.dp))
            MinimalConnectivityRow(
                snapshot = connectivity,
                isPrototypeMode = settings.isPrototypeMode
            )

            if (latestActive == null) {
                // NORMAL STATE — calm, ultra-minimal, honest offline status
                Spacer(Modifier.weight(1f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = "Status shield",
                        tint = if (connectivity.isInternetAvailable) ext.safeGreen else ext.secondaryText,
                        modifier = Modifier.size(60.dp)
                    )
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = "No Active Alerts",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "No current campus alerts.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = ext.secondaryText,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(24.dp))
                    Text(
                        text = session.campusZone,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(Modifier.height(4.dp))
                    val syncText = when {
                        !connectivity.isInternetAvailable ->
                            "Offline · Alert status may be outdated"
                        settings.lastSyncEpochMillis > 0L ->
                            "Last synced ${formatTimestamp(settings.lastSyncEpochMillis)}"
                        else ->
                            "Local mode · Ready for SMS alerts"
                    }
                    Text(
                        text = syncText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!connectivity.isInternetAvailable) ext.warningAmber else ext.secondaryText,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(Modifier.weight(1f))

                // Quiet quick-access actions at bottom
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenSafetyGuide,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ext.subtleBorder),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("student_safety_guide_button")
                    ) {
                        Icon(Icons.Outlined.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Safety Guide", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onOpenCampusMap,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, ext.subtleBorder),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("student_campus_map_button")
                    ) {
                        Icon(Icons.Outlined.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Campus Map", maxLines = 1)
                    }
                }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { showManualSmsDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("student_log_sms_id_button")
                ) {
                    Icon(Icons.Outlined.Sms, contentDescription = null, modifier = Modifier.size(16.dp), tint = ext.secondaryText)
                    Spacer(Modifier.width(6.dp))
                    Text("Received an SMS alert? Confirm safety by Alert ID", color = ext.secondaryText, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                // ACTIVE EMERGENCY STATE — high-priority clear emergency layout
                Spacer(Modifier.height(16.dp))
                val canOfferSmsAck = settings.authorizedAdminPhones.isNotEmpty() &&
                    connectivity.simStatus.cellularServiceAvailable &&
                    (!connectivity.isInternetAvailable || latestActive.deliveryMode == OperatingMode.OFFLINE_CELLULAR_SMS.name)
                ActiveEmergencyView(
                    emergency = latestActive,
                    userAck = acknowledgements.firstOrNull {
                        it.emergencyId == latestActive.emergencyId && it.userId == session.userId
                    },
                    isAlarmPlaying = isAlarmPlaying,
                    showSendSafeSmsOption = canOfferSmsAck,
                    onMuteAlarm = onMuteAlarm,
                    onMarkSafe = { onMarkSafe(latestActive.emergencyId) },
                    onSendSafeAckSms = { onSendSafeAckSms(latestActive.emergencyId) },
                    onOpenContacts = { showContactsSheet = true },
                    onOpenMap = onOpenCampusMap,
                    onOpenGuide = onOpenSafetyGuide
                )
            }
        }
    }

    if (showContactsSheet) {
        EmergencyContactsSheet(onDismiss = { showContactsSheet = false })
    }

    if (showManualSmsDialog) {
        AlertDialog(
            onDismissRequest = { showManualSmsDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Confirm Safety from SMS", fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(
                        text = "Enter the Alert ID from the SMS message (e.g., SNT4821A) to record your safety locally and queue sync.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.secondaryText
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = manualAlertId,
                        onValueChange = { manualAlertId = it.uppercase() },
                        label = { Text("Alert ID") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("manual_sms_alert_id_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (manualAlertId.isNotBlank()) {
                            onMarkSafe(manualAlertId.trim())
                            manualAlertId = ""
                            showManualSmsDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SafeGreen),
                    modifier = Modifier.testTag("manual_sms_i_am_safe_button")
                ) {
                    Text("I AM SAFE", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualSmsDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun ActiveEmergencyView(
    emergency: EmergencyEntity,
    userAck: AcknowledgementEntity?,
    isAlarmPlaying: Boolean = false,
    showSendSafeSmsOption: Boolean = false,
    onMuteAlarm: () -> Unit = {},
    onMarkSafe: () -> Unit,
    onSendSafeAckSms: () -> Unit = {},
    onOpenContacts: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenGuide: () -> Unit
) {
    val ext = LocalSentraColors.current
    val type = EmergencyType.fromCode(emergency.emergencyType)
    val channelLabel = remember(emergency.deliveryMode) {
        EmergencyChannelFormatter.toDisplayLabel(emergency.deliveryMode)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // High-priority Red Emergency Header
        Surface(
            color = ext.lightRedSurface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.5.dp, ext.emergencyRed),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "ACTIVE EMERGENCY",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.2.sp),
                        color = ext.emergencyRed,
                        fontWeight = FontWeight.Bold
                    )
                    if (emergency.isPrototypeTest) {
                        Text(
                            text = "TEST MODE",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                            color = ext.warningAmber,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("active_emergency_test_mode_label")
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = type.displayName,
                    style = MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = emergency.targetZones,
                    style = MaterialTheme.typography.titleMedium,
                    color = ext.emergencyRed,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${formatTimestamp(emergency.createdAt)} · $channelLabel · ID ${emergency.emergencyId}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = MonoFontFamily,
                    color = ext.secondaryText
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // Approved Emergency Instructions
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, ext.subtleBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    text = "Instructions",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = emergency.instructions,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        // Large Green I AM SAFE Action
        if (userAck != null) {
            val isSynced = userAck.syncStatus == SyncStatus.SYNCED.name ||
                userAck.syncStatus == SyncStatus.SMS_CONFIRMED.name
            val ackText = when (userAck.syncStatus) {
                SyncStatus.SMS_CONFIRMED.name -> "Marked Safe · Sent via SIM SMS"
                SyncStatus.SYNCED.name -> "Marked Safe · Confirmed with Admin"
                else -> "Marked Safe locally · Queued for sync when online"
            }
            Surface(
                color = if (isSynced) ext.lightGreenSurface else ext.lightAmberSurface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = if (isSynced) ext.safeGreen else ext.warningAmber,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = ackText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (isSynced) ext.safeGreen else ext.warningAmber
                    )
                }
            }
        } else {
            Button(
                onClick = onMarkSafe,
                colors = ButtonDefaults.buttonColors(containerColor = SafeGreen, contentColor = Color.White),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp)
                    .testTag("i_am_safe_button")
            ) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "I AM SAFE",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }

        if (showSendSafeSmsOption &&
            userAck?.syncStatus != SyncStatus.SYNCED.name &&
            userAck?.syncStatus != SyncStatus.SMS_CONFIRMED.name
        ) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onSendSafeAckSms,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ext.subtleBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("send_safe_sms_ack_button")
            ) {
                Icon(Icons.Outlined.Sms, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Send Safe Reply via SIM SMS", fontWeight = FontWeight.Medium)
            }
        }

        if (isAlarmPlaying) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onMuteAlarm,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ext.emergencyRed.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("mute_alarm_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.VolumeOff,
                    contentDescription = "Mute Alarm",
                    tint = ext.emergencyRed,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Mute Alarm",
                    color = ext.emergencyRed,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Secondary Emergency Actions (Contacts + Map/Guide)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onOpenContacts,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ext.subtleBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
            ) {
                Icon(Icons.Outlined.Call, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Contacts", maxLines = 1)
            }
            OutlinedButton(
                onClick = onOpenMap,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, ext.subtleBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
            ) {
                Icon(Icons.Outlined.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Campus Map", maxLines = 1)
            }
        }
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onOpenGuide,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("View Offline Safety Guide", color = ext.secondaryText)
        }
    }
}
