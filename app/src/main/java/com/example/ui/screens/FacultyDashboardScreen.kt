package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.local.AcknowledgementEntity
import com.example.data.local.EmergencyEntity
import com.example.data.local.SentraSettingsState
import com.example.domain.AuthSession
import com.example.domain.ConnectivitySnapshot
import com.example.domain.OperatingMode
import com.example.ui.components.EmergencyContactsSheet
import com.example.ui.components.MinimalConnectivityRow
import com.example.ui.components.SentraMinimalHeader
import com.example.ui.theme.LocalSentraColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FacultyDashboardScreen(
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
    var showChecklistSheet by remember { mutableStateOf(false) }
    var showContactsSheet by remember { mutableStateOf(false) }

    val wardenSteps = remember {
        listOf(
            "Stop classroom or lab activity and power down equipment.",
            "Direct students calmly to the nearest emergency staircase.",
            "Verify washrooms, labs, and back rows are clear.",
            "Guide students to the designated Assembly Point.",
            "Report missing persons to Campus Security."
        )
    }
    val checkedSteps = remember { mutableStateMapOf<Int, Boolean>() }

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

            if (latestActive != null) {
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
            } else {
                Spacer(Modifier.height(36.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = null,
                        tint = if (connectivity.isInternetAvailable) ext.safeGreen else ext.secondaryText,
                        modifier = Modifier.size(52.dp)
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "No Active Alerts",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Assigned to ${session.campusZone}",
                        style = MaterialTheme.typography.bodyLarge,
                        color = ext.secondaryText
                    )
                }
                Spacer(Modifier.height(32.dp))
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider(color = ext.subtleBorder)
            FacultyActionRow(
                icon = Icons.Outlined.Checklist,
                title = "Evacuation Checklist",
                subtitle = "${checkedSteps.count { it.value }} of ${wardenSteps.size} completed",
                onClick = { showChecklistSheet = true }
            )
            HorizontalDivider(color = ext.subtleBorder)
            FacultyActionRow(
                icon = Icons.Outlined.MenuBook,
                title = "Safety Protocols",
                subtitle = "Offline emergency instructions",
                onClick = onOpenSafetyGuide
            )
            HorizontalDivider(color = ext.subtleBorder)
            FacultyActionRow(
                icon = Icons.Outlined.Map,
                title = "Campus Map",
                subtitle = "Exits and assembly points",
                onClick = onOpenCampusMap
            )
            HorizontalDivider(color = ext.subtleBorder)
            FacultyActionRow(
                icon = Icons.Outlined.Call,
                title = "Emergency Contacts",
                subtitle = "Security, medical, and helpline numbers",
                onClick = { showContactsSheet = true }
            )
        }
    }

    if (showChecklistSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showChecklistSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp)
            ) {
                Text("Faculty Evacuation Checklist", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                wardenSteps.forEachIndexed { idx, step ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { checkedSteps[idx] = !(checkedSteps[idx] ?: false) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checkedSteps[idx] == true,
                            onCheckedChange = { checkedSteps[idx] = it }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(step, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    if (showContactsSheet) {
        EmergencyContactsSheet(onDismiss = { showContactsSheet = false })
    }
}

@Composable
private fun FacultyActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val ext = LocalSentraColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = ext.secondaryText)
        }
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = ext.secondaryText)
    }
}
