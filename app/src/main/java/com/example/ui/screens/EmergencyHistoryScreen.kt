package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.AcknowledgementEntity
import com.example.data.local.DeliveryLogEntity
import com.example.data.local.EmergencyEntity
import com.example.domain.DeliveryStatus
import com.example.domain.EmergencyChannelFormatter
import com.example.domain.EmergencyStatus
import com.example.domain.EmergencyType
import com.example.ui.components.StatusPill
import com.example.ui.components.emergencyTypeIcon
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.LocalSentraColors

private const val HISTORY_PAGE_SIZE = 50

@Composable
fun EmergencyHistoryScreen(
    emergencies: List<EmergencyEntity>,
    deliveryLogs: List<DeliveryLogEntity>,
    acknowledgements: List<AcknowledgementEntity>,
    onSelectEmergency: (String) -> Unit
) {
    val ext = LocalSentraColors.current
    var visibleLimit by rememberSaveable { mutableIntStateOf(HISTORY_PAGE_SIZE) }

    // Pre-index logs and acknowledgements once in O(M) instead of O(N * M) per LazyColumn row
    val logsByEmergencyId = remember(deliveryLogs) {
        deliveryLogs.groupBy { it.emergencyId }
    }
    val acksByEmergencyId = remember(acknowledgements) {
        acknowledgements.groupBy { it.emergencyId }
    }
    val visibleEmergencies = remember(emergencies, visibleLimit) {
        if (emergencies.size <= visibleLimit) emergencies else emergencies.take(visibleLimit)
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp)
        ) {
            item(key = "history_header", contentType = "header") {
                Text(
                    text = "History",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (emergencies.isEmpty()) "No alerts recorded" else "${emergencies.size} alert(s)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.secondaryText
                )
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = ext.subtleBorder)
            }

            if (emergencies.isEmpty()) {
                item(key = "history_empty", contentType = "empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 64.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = null,
                            tint = ext.secondaryText,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "No Alert History",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Sent and received alerts will appear here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.secondaryText
                        )
                    }
                }
            } else {
                items(
                    items = visibleEmergencies,
                    key = { it.emergencyId },
                    contentType = { "history_row" }
                ) { emergency ->
                    val logs = logsByEmergencyId[emergency.emergencyId].orEmpty()
                    val acks = acksByEmergencyId[emergency.emergencyId].orEmpty()
                    HistoryChronologicalRow(
                        emergency = emergency,
                        logs = logs,
                        acks = acks,
                        onClick = { onSelectEmergency(emergency.emergencyId) }
                    )
                    HorizontalDivider(color = ext.subtleBorder.copy(alpha = 0.7f))
                }

                if (emergencies.size > visibleEmergencies.size) {
                    item(key = "history_load_more", contentType = "load_more") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(
                                onClick = { visibleLimit += HISTORY_PAGE_SIZE },
                                modifier = Modifier.testTag("history_load_more_button")
                            ) {
                                Text(
                                    text = "Show more (${emergencies.size - visibleEmergencies.size} remaining)",
                                    color = ext.secondaryText
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryChronologicalRow(
    emergency: EmergencyEntity,
    logs: List<DeliveryLogEntity>,
    acks: List<AcknowledgementEntity>,
    onClick: () -> Unit
) {
    val ext = LocalSentraColors.current
    val type = remember(emergency.emergencyType) { EmergencyType.fromCode(emergency.emergencyType) }
    val channelLabel = remember(emergency.deliveryMode, logs) {
        EmergencyChannelFormatter.toDisplayLabel(emergency.deliveryMode, logs)
    }
    val formattedSubtitle = remember(emergency.targetZones, channelLabel, emergency.createdAt) {
        "${emergency.targetZones} · $channelLabel · ${formatTimestamp(emergency.createdAt)}"
    }

    // Compute honest real transmission status without fabricating delivery (single-pass remembered)
    val statusCode = remember(emergency.status, logs, acks) {
        when {
            emergency.status == EmergencyStatus.RESOLVED.name -> 0
            acks.isNotEmpty() -> 1
            else -> {
                var hasConfirmed = false
                var hasSent = false
                var allFailed = logs.isNotEmpty()
                for (log in logs) {
                    val s = log.status
                    if (s == DeliveryStatus.SMS_DELIVERED_CONFIRMED.name ||
                        s == DeliveryStatus.PUSH_RECEIPT_CONFIRMED.name
                    ) {
                        hasConfirmed = true
                    }
                    if (s == DeliveryStatus.SMS_SENT.name || s == DeliveryStatus.CLOUD_ACCEPTED.name) {
                        hasSent = true
                    }
                    if (s != DeliveryStatus.FAILED.name) {
                        allFailed = false
                    }
                }
                when {
                    hasConfirmed -> 2
                    allFailed -> 3
                    hasSent -> 4
                    else -> 5
                }
            }
        }
    }

    val (statusLabel, pillBg, pillFg) = when (statusCode) {
        0 -> Triple("All Clear", ext.lightGreenSurface, ext.safeGreen)
        1 -> Triple("Acknowledged", ext.lightGreenSurface, ext.safeGreen)
        2 -> Triple("Delivered", ext.lightGreenSurface, ext.safeGreen)
        3 -> Triple("Failed", ext.lightRedSurface, ext.emergencyRed)
        4 -> Triple("Sent", MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface)
        else -> Triple("Pending", ext.lightAmberSurface, ext.warningAmber)
    }

    val isActive = emergency.status != EmergencyStatus.RESOLVED.name

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp)
            .testTag("history_row_${emergency.emergencyId}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (isActive) ext.lightRedSurface else MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = emergencyTypeIcon(type),
                contentDescription = null,
                tint = if (isActive) ext.emergencyRed else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = type.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = formattedSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ext.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        StatusPill(text = statusLabel, bgColor = pillBg, fgColor = pillFg)
    }
}
