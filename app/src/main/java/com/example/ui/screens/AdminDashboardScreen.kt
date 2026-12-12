package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.EmergencyEntity
import com.example.data.local.SentraSettingsState
import com.example.domain.AuthSession
import com.example.domain.ConnectivitySnapshot
import com.example.domain.EmergencyType
import com.example.ui.components.EmergencyTypeBottomSheet
import com.example.ui.components.HoldToSendEmergencyButton
import com.example.ui.components.LocationSelectionBottomSheet
import com.example.ui.components.MinimalConnectivityRow
import com.example.ui.components.MinimalSelectionField
import com.example.ui.components.SentraMinimalHeader
import com.example.ui.components.emergencyTypeIcon
import com.example.ui.theme.EmergencyRed
import com.example.ui.theme.LocalSentraColors
import kotlinx.coroutines.delay

@Composable
fun AdminDashboardScreen(
    session: AuthSession,
    settings: SentraSettingsState,
    connectivity: ConnectivitySnapshot,
    activeEmergencies: List<EmergencyEntity>,
    isBroadcasting: Boolean,
    lastBroadcastSuccessId: String?,
    onClearBroadcastSuccess: () -> Unit,
    onProfileClick: () -> Unit,
    onSendEmergency: (EmergencyType, String) -> Unit,
    onOpenEmergencyDetail: (String) -> Unit
) {
    val ext = LocalSentraColors.current
    var selectedTypeCode by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedLocation by rememberSaveable { mutableStateOf<String?>(null) }
    var typeError by remember { mutableStateOf<String?>(null) }
    var locationError by remember { mutableStateOf<String?>(null) }

    var showEmergencySheet by remember { mutableStateOf(false) }
    var showLocationSheet by remember { mutableStateOf(false) }
    var showAccessibleConfirm by remember { mutableStateOf(false) }

    val selectedType = remember(selectedTypeCode) {
        selectedTypeCode?.let { EmergencyType.fromCode(it) }
    }

    LaunchedEffect(lastBroadcastSuccessId) {
        if (lastBroadcastSuccessId != null) {
            delay(4500L)
            onClearBroadcastSuccess()
        }
    }

    val latestActive = activeEmergencies.firstOrNull()

    fun validateSelections(): Boolean {
        var valid = true
        if (selectedType == null) {
            typeError = "Select an emergency type."
            valid = false
        }
        if (selectedLocation.isNullOrBlank()) {
            locationError = "Select a campus location."
            valid = false
        }
        return valid
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        val compactHeight = maxHeight < 640.dp
        val buttonDiameter = if (compactHeight) 152.dp else 172.dp
        val scrollModifier = if (compactHeight) Modifier.verticalScroll(rememberScrollState()) else Modifier

        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxSize()
                .then(scrollModifier)
                .padding(horizontal = 24.dp, vertical = 12.dp)
        ) {
            // 1. Minimal Top Header
            SentraMinimalHeader(
                session = session,
                onProfileClick = onProfileClick
            )

            Spacer(Modifier.height(6.dp))

            // 2. Connectivity Status Dot + Compact TEST MODE Badge
            MinimalConnectivityRow(
                snapshot = connectivity,
                isPrototypeMode = settings.isPrototypeMode
            )

            // Optional minimal one-line active alert strip or sent confirmation
            AnimatedVisibility(
                visible = lastBroadcastSuccessId != null || latestActive != null,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    if (lastBroadcastSuccessId != null) {
                        Surface(
                            color = ext.lightGreenSurface,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenEmergencyDetail(lastBroadcastSuccessId) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    tint = ext.safeGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "Alert $lastBroadcastSuccessId initiated",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = ext.safeGreen,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.Outlined.ChevronRight,
                                    contentDescription = "View details",
                                    tint = ext.safeGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    } else if (latestActive != null) {
                        val activeType = EmergencyType.fromCode(latestActive.emergencyType)
                        Surface(
                            color = ext.lightRedSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, ext.emergencyRed.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenEmergencyDetail(latestActive.emergencyId) }
                                .testTag("active_alert_strip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Active: ${activeType.displayName} · ${latestActive.targetZones}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = ext.emergencyRed,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.Outlined.ChevronRight,
                                    contentDescription = "Inspect active alert",
                                    tint = ext.emergencyRed,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(if (compactHeight) 16.dp else 22.dp))

            // 3. Main Heading
            Text(
                text = "Emergency Alert",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Every second matters.",
                style = MaterialTheme.typography.bodyLarge,
                color = ext.secondaryText
            )

            Spacer(Modifier.height(if (compactHeight) 18.dp else 24.dp))

            // 4. First Selection Field — What happened?
            MinimalSelectionField(
                label = "What happened?",
                value = selectedType?.displayName,
                placeholder = "Select Emergency",
                leadingIcon = selectedType?.let { emergencyTypeIcon(it) } ?: Icons.Outlined.ReportProblem,
                errorText = typeError,
                testTag = "select_emergency_field",
                onClick = { showEmergencySheet = true }
            )

            Spacer(Modifier.height(16.dp))

            // 5. Second Selection Field — Where is it?
            MinimalSelectionField(
                label = "Where is it?",
                value = selectedLocation,
                placeholder = "Select Location",
                leadingIcon = Icons.Outlined.LocationOn,
                errorText = locationError,
                testTag = "select_location_field",
                onClick = { showLocationSheet = true }
            )

            if (!compactHeight) {
                Spacer(Modifier.weight(1f))
            } else {
                Spacer(Modifier.height(20.dp))
            }

            // 6. Signature Centered Circular Red Emergency Button
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                HoldToSendEmergencyButton(
                    diameter = buttonDiameter,
                    isBusy = isBroadcasting,
                    onValidateBeforeHold = { validateSelections() },
                    onHoldCompleted = {
                        val t = selectedType
                        val loc = selectedLocation
                        if (t != null && !loc.isNullOrBlank()) {
                            onSendEmergency(t, loc)
                        }
                    },
                    onAccessibleTapConfirm = {
                        showAccessibleConfirm = true
                    }
                )
            }

            if (!compactHeight) {
                Spacer(Modifier.weight(0.5f))
            } else {
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (showEmergencySheet) {
        EmergencyTypeBottomSheet(
            selectedType = selectedType,
            onSelect = {
                selectedTypeCode = it.code
                typeError = null
            },
            onDismiss = { showEmergencySheet = false }
        )
    }

    if (showLocationSheet) {
        LocationSelectionBottomSheet(
            title = "Select Location",
            locations = settings.campusZones,
            selectedLocation = selectedLocation,
            onSelect = {
                selectedLocation = it
                locationError = null
            },
            onDismiss = { showLocationSheet = false }
        )
    }

    if (showAccessibleConfirm && selectedType != null && !selectedLocation.isNullOrBlank()) {
        AlertDialog(
            onDismissRequest = { showAccessibleConfirm = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Send Emergency Alert?", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    text = "${selectedType.displayName} at $selectedLocation." +
                        if (settings.isPrototypeMode) "\nTest mode active ([SENTRA TEST])." else "",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAccessibleConfirm = false
                        onSendEmergency(selectedType, selectedLocation!!)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmergencyRed),
                    modifier = Modifier.testTag("accessible_dialog_send_button")
                ) {
                    Text("Send Alert", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAccessibleConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
