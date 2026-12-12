package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.RecipientEntity
import com.example.data.local.SentraSettingsState
import com.example.domain.AuthSession
import com.example.domain.BackendMode
import com.example.domain.ConnectivitySnapshot
import com.example.domain.FcmStatusSnapshot
import com.example.domain.LocalServerStatus
import com.example.domain.ManualTestChannel
import com.example.domain.PhoneNumberValidator
import com.example.domain.SentraNotificationHelper
import com.example.domain.UserRole
import com.example.ui.components.EmergencyContactsSheet
import com.example.ui.theme.EmergencyRed
import com.example.ui.theme.LocalSentraColors
import com.example.ui.theme.MonoFontFamily
import com.example.ui.theme.ThemeMode

@Composable
fun SettingsDiagnosticsScreen(
    session: AuthSession,
    settings: SentraSettingsState,
    connectivity: ConnectivitySnapshot,
    fcmStatus: FcmStatusSnapshot,
    localServerStatus: LocalServerStatus,
    savedLocalPairingCode: String,
    recipients: List<RecipientEntity>,
    unsyncedCount: Int,
    hasSmsPermission: Boolean,
    hasReceiveSmsPermission: Boolean = false,
    hasNotificationPermission: Boolean,
    savedSmsAuthKey: String = "",
    isTestSoundPlaying: Boolean = false,
    onOpenRoleSwitcher: () -> Unit,
    onOpenLocationPicker: () -> Unit,
    onOpenRecipients: () -> Unit,
    onOpenCampusMap: () -> Unit,
    onOpenSafetyGuide: () -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetSoundVibration: (Boolean) -> Unit,
    onSetEmergencyAlarmEnabled: (Boolean) -> Unit,
    onSetVibrationEnabled: (Boolean) -> Unit,
    onTestEmergencySound: () -> Unit,
    onStopTestEmergencySound: () -> Unit,
    onSetLanguage: (String) -> Unit,
    onTogglePrototypeMode: (Boolean) -> Unit,
    onSetBackendMode: (BackendMode) -> Unit,
    onSaveAndTestLocalServer: (String, Int, String) -> Unit,
    onTriggerManualTest: (ManualTestChannel) -> Unit,
    onGenerateSmsAuthKey: () -> String = { "" },
    onSaveOfflineSmsConfig: (String, String, Boolean, Int, Boolean, Int) -> Unit = { _, _, _, _, _, _ -> },
    onSaveAwsConfig: (String, String, String) -> Unit,
    onUpdateCampusZones: (List<String>) -> Unit,
    onUpdateAdminPin: (String) -> Unit,
    onTestRealSms: (RecipientEntity) -> Unit,
    onTriggerSync: () -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onRefreshFcmToken: () -> Unit,
    onFcmTokenCopied: () -> Unit,
    onResetPrototypeData: () -> Unit,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val ext = LocalSentraColors.current
    val isAdmin = session.role == UserRole.ADMIN
    val resolvedFcmToken = fcmStatus.token.ifBlank { settings.fcmToken }

    var showContactsSheet by remember { mutableStateOf(false) }
    var showChangePinDialog by rememberSaveable { mutableStateOf(false) }
    var showAwsDialog by rememberSaveable { mutableStateOf(false) }
    var showLocalServerDialog by rememberSaveable { mutableStateOf(false) }
    var showOfflineSmsDialog by rememberSaveable { mutableStateOf(false) }
    var showZonesDialog by rememberSaveable { mutableStateOf(false) }
    var showDiagnosticsDialog by rememberSaveable { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var copiedRecently by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { onRefreshDiagnostics() }

    val consentingCount = recipients.count { it.smsConsent && PhoneNumberValidator.isValidIndianPhone(it.phoneNumber) }
    val firstConsenting = remember(recipients) {
        recipients.firstOrNull { it.smsConsent && PhoneNumberValidator.isValidIndianPhone(it.phoneNumber) }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            item {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            // ACCOUNT
            item {
                SettingsSection(title = "ACCOUNT") {
                    SettingsRow(
                        title = "Profile",
                        value = session.displayName,
                        onClick = onOpenRoleSwitcher
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(
                        title = "Role",
                        value = session.role.displayName,
                        showChevron = true,
                        onClick = onOpenRoleSwitcher
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(
                        title = "Campus Location",
                        value = session.campusZone,
                        showChevron = true,
                        onClick = onOpenLocationPicker
                    )
                    if (isAdmin) {
                        HorizontalDivider(color = ext.subtleBorder)
                        SettingsRow(
                            title = "Change PIN",
                            value = "Admin lock",
                            showChevron = true,
                            onClick = { showChangePinDialog = true }
                        )
                    }
                }
            }

            // BACKEND MODE (Available to Admin & Student devices for LAN Prototype Demo)
            item {
                SettingsSection(title = "BACKEND MODE") {
                    BackendMode.entries.forEachIndexed { idx, mode ->
                        if (idx > 0) HorizontalDivider(color = ext.subtleBorder)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSetBackendMode(mode) }
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                                .testTag("backend_mode_${mode.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                            if (settings.backendMode == mode) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE) {
                        HorizontalDivider(color = ext.subtleBorder)
                        val localSummary = when {
                            localServerStatus.isRegistered -> "Registered (${localServerStatus.authenticatedRole})"
                            localServerStatus.isReachable -> "Server Reachable"
                            settings.localServerIp.isNotBlank() -> "${settings.localServerIp}:${settings.localServerPort}"
                            else -> "Tap to configure"
                        }
                        SettingsRow(
                            title = "Local Prototype Server",
                            value = localSummary,
                            showChevron = true,
                            testTag = "settings_local_server_row",
                            onClick = { showLocalServerDialog = true }
                        )
                    }
                }
            }

            // COMMUNICATION
            item {
                SettingsSection(title = "COMMUNICATION") {
                    SettingsRow(
                        title = "Emergency Contacts",
                        value = "Campus & 112",
                        showChevron = true,
                        onClick = { showContactsSheet = true }
                    )
                    if (isAdmin) {
                        HorizontalDivider(color = ext.subtleBorder)
                        SettingsRow(
                            title = "Test Recipient Numbers",
                            value = "$consentingCount active SMS",
                            showChevron = true,
                            testTag = "settings_recipients_row",
                            onClick = onOpenRecipients
                        )
                    }
                    HorizontalDivider(color = ext.subtleBorder)
                    val smsConfigSummary = when {
                        savedSmsAuthKey.isNotBlank() && connectivity.simStatus.cellularServiceAvailable -> "SIM & Key Ready"
                        connectivity.simStatus.cellularServiceAvailable -> "SIM Ready"
                        else -> "Unavailable"
                    }
                    SettingsRow(
                        title = "Offline SMS Security & Fallback",
                        value = smsConfigSummary,
                        showChevron = true,
                        testTag = "settings_offline_sms_row",
                        onClick = { showOfflineSmsDialog = true }
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(
                        title = "Alert Language",
                        value = if (settings.languageCode == "hi") "Hindi" else "English",
                        showChevron = true,
                        onClick = { onSetLanguage(if (settings.languageCode == "hi") "en" else "hi") }
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(
                        title = "Notification Preferences",
                        value = if (hasNotificationPermission) "Allowed" else "Off",
                        showChevron = !hasNotificationPermission,
                        onClick = {
                            if (!hasNotificationPermission && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                            }
                        }
                    )
                }
            }

            // EMERGENCY SOUND (Offline bundled alarm, vibration & OS channel controls)
            item {
                SettingsSection(title = "EMERGENCY SOUND") {
                    SettingsToggleRow(
                        title = "Emergency Alarm Enabled",
                        checked = settings.emergencyAlarmEnabled,
                        testTag = "emergency_alarm_enabled_switch",
                        onCheckedChange = onSetEmergencyAlarmEnabled
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsToggleRow(
                        title = "Vibration Enabled",
                        checked = settings.vibrationEnabled,
                        testTag = "emergency_vibration_enabled_switch",
                        onCheckedChange = onSetVibrationEnabled
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onTestEmergencySound,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, ext.subtleBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("test_emergency_sound_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Test Sound", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onStopTestEmergencySound,
                            enabled = isTestSoundPlaying,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, if (isTestSoundPlaying) ext.emergencyRed else ext.subtleBorder),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("stop_test_sound_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.StopCircle,
                                contentDescription = null,
                                tint = if (isTestSoundPlaying) ext.emergencyRed else ext.secondaryText,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Stop Sound",
                                color = if (isTestSoundPlaying) ext.emergencyRed else ext.secondaryText,
                                maxLines = 1
                            )
                        }
                    }
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(
                        title = "Open Android Notification Settings",
                        value = "Channel",
                        showChevron = true,
                        testTag = "open_notification_settings_row",
                        onClick = { SentraNotificationHelper.openNotificationChannelSettings(context) }
                    )
                }
            }

            // APPEARANCE
            item {
                SettingsSection(title = "APPEARANCE") {
                    ThemeMode.entries.forEachIndexed { idx, mode ->
                        if (idx > 0) HorizontalDivider(color = ext.subtleBorder)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSetThemeMode(mode) }
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                                .testTag("theme_mode_${mode.name.lowercase()}"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f)
                            )
                            if (settings.themeMode == mode) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = "Selected",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }

            // RESOURCES (Campus Map & Safety Guide always reachable)
            item {
                SettingsSection(title = "OFFLINE RESOURCES") {
                    SettingsRow(
                        title = "Campus Map",
                        value = "Offline",
                        showChevron = true,
                        onClick = onOpenCampusMap
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(
                        title = "Safety Guide",
                        value = if (settings.languageCode == "hi") "Hindi" else "English",
                        showChevron = true,
                        onClick = onOpenSafetyGuide
                    )
                }
            }

            // DIAGNOSTICS (FCM Token & Connectivity available to all roles for device verification)
            item {
                val fcmRowValue = when {
                    fcmStatus.isFetching -> "Fetching..."
                    resolvedFcmToken.isNotBlank() -> "Token Ready"
                    fcmStatus.isFirebaseConfigured -> "Tap to Fetch"
                    else -> "Unavailable"
                }
                SettingsSection(title = "DIAGNOSTICS") {
                    SettingsRow(
                        title = "Firebase Push (FCM)",
                        value = fcmRowValue,
                        showChevron = true,
                        testTag = "settings_fcm_row",
                        onClick = {
                            copiedRecently = false
                            onRefreshDiagnostics()
                            showDiagnosticsDialog = true
                        }
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(
                        title = "Network & SMS Diagnostics",
                        value = if (unsyncedCount > 0) "$unsyncedCount queued" else "Inspect",
                        showChevron = true,
                        testTag = "settings_diagnostics_row",
                        onClick = {
                            copiedRecently = false
                            onRefreshDiagnostics()
                            showDiagnosticsDialog = true
                        }
                    )
                }
            }

            // ADVANCED (Privileged settings restricted to Admin)
            if (isAdmin) {
                item {
                    SettingsSection(title = "ADVANCED") {
                        SettingsRow(
                            title = "AWS Configuration",
                            value = connectivity.cloudState.label,
                            showChevron = true,
                            testTag = "settings_aws_config_row",
                            onClick = { showAwsDialog = true }
                        )
                        HorizontalDivider(color = ext.subtleBorder)
                        SettingsRow(
                            title = "Campus Locations",
                            value = "${settings.campusZones.size} zones",
                            showChevron = true,
                            onClick = { showZonesDialog = true }
                        )
                        HorizontalDivider(color = ext.subtleBorder)
                        SettingsRow(
                            title = "Permissions",
                            value = if (hasSmsPermission && hasReceiveSmsPermission) "SMS Granted" else "Request SMS",
                            showChevron = !hasSmsPermission || !hasReceiveSmsPermission,
                            onClick = {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.SEND_SMS,
                                        Manifest.permission.RECEIVE_SMS,
                                        Manifest.permission.READ_PHONE_STATE
                                    )
                                )
                            }
                        )
                        HorizontalDivider(color = ext.subtleBorder)
                        SettingsToggleRow(
                            title = "Prototype Mode (TEST MODE)",
                            checked = settings.isPrototypeMode,
                            onCheckedChange = onTogglePrototypeMode
                        )
                    }
                }
            }

            // ABOUT
            item {
                SettingsSection(title = "ABOUT") {
                    SettingsRow(title = "SENTRA", value = "Every Second Matters.")
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(title = "Team", value = "Team Sentinel Squad")
                    HorizontalDivider(color = ext.subtleBorder)
                    SettingsRow(title = "Application Version", value = "1.0.0")
                }
            }

            item {
                OutlinedButton(
                    onClick = onSignOut,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, ext.subtleBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("settings_sign_out_button")
                ) {
                    Text("Sign Out", color = ext.emergencyRed, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    if (showContactsSheet) {
        EmergencyContactsSheet(onDismiss = { showContactsSheet = false })
    }

    if (showChangePinDialog) {
        var newPin by rememberSaveable { mutableStateOf("") }
        var confirmPin by rememberSaveable { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showChangePinDialog = false },
            properties = DialogProperties(dismissOnClickOutside = false),
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Change Admin PIN", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newPin,
                        onValueChange = {
                            newPin = it.filter(Char::isDigit).take(8)
                            pinError = null
                        },
                        label = { Text("New 4–8 digit PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("change_pin_input")
                    )
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = {
                            confirmPin = it.filter(Char::isDigit).take(8)
                            pinError = null
                        },
                        label = { Text("Confirm new PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("change_pin_confirm_input")
                    )
                    if (!pinError.isNullOrBlank()) {
                        Text(
                            text = pinError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.emergencyRed
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        when {
                            newPin.length !in 4..8 -> pinError = "PIN must be 4 to 8 digits."
                            newPin != confirmPin -> pinError = "PIN entries do not match."
                            else -> {
                                onUpdateAdminPin(newPin)
                                showChangePinDialog = false
                            }
                        }
                    },
                    modifier = Modifier.testTag("change_pin_save_button")
                ) { Text("Update") }
            },
            dismissButton = {
                TextButton(onClick = { showChangePinDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showAwsDialog) {
        var baseUrl by remember { mutableStateOf(settings.awsApiBaseUrl) }
        var region by remember { mutableStateOf(settings.cognitoRegion) }
        var clientId by remember { mutableStateOf(settings.cognitoClientId) }
        AlertDialog(
            onDismissRequest = { showAwsDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("AWS Configuration", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("API Gateway URL (HTTPS)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("aws_base_url_input")
                    )
                    OutlinedTextField(
                        value = region,
                        onValueChange = { region = it },
                        label = { Text("Cognito Region") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = clientId,
                        onValueChange = { clientId = it },
                        label = { Text("Cognito App Client ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSaveAwsConfig(baseUrl, region, clientId)
                        showAwsDialog = false
                    },
                    modifier = Modifier.testTag("save_aws_config_button")
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showAwsDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showLocalServerDialog) {
        var ipInput by rememberSaveable { mutableStateOf(settings.localServerIp) }
        var portInput by rememberSaveable { mutableStateOf(settings.localServerPort.toString()) }
        var pairingCodeInput by rememberSaveable { mutableStateOf(savedLocalPairingCode) }
        AlertDialog(
            onDismissRequest = { showLocalServerDialog = false },
            properties = DialogProperties(dismissOnClickOutside = false),
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Local Prototype Server", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Connect to your Ubuntu laptop over private LAN Wi-Fi. Use the Admin or Student pairing code printed in the server terminal.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.secondaryText
                    )
                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = { ipInput = it.trim() },
                        label = { Text("Local Server IP Address") },
                        placeholder = { Text("192.168.1.25") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("local_server_ip_input")
                    )
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                        label = { Text("Server Port (default 8000)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("local_server_port_input")
                    )
                    OutlinedTextField(
                        value = pairingCodeInput,
                        onValueChange = { pairingCodeInput = it.trim().uppercase() },
                        label = { Text("Device Pairing Code") },
                        placeholder = { Text("ADM-XXXX-XXXX or STU-XXXX-XXXX") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("local_pairing_code_input")
                    )
                    HorizontalDivider(color = ext.subtleBorder)
                    DiagLine("Server Status", localServerStatus.statusMessage)
                    DiagLine(
                        "Device Registration",
                        if (localServerStatus.isRegistered) {
                            "Registered (${localServerStatus.authenticatedRole})"
                        } else {
                            "Not Registered"
                        }
                    )
                    DiagLine(
                        "Local Wi-Fi WebSocket",
                        if (localServerStatus.isWebSocketConnected) "Connected" else "Disconnected"
                    )
                    DiagLine(
                        "Firebase Admin (Server)",
                        if (localServerStatus.firebaseReady) "Ready" else "Not Configured"
                    )
                    DiagLine(
                        "Approved Test Devices",
                        "${localServerStatus.registeredDevicesCount}/${localServerStatus.maxTestDevices} (${localServerStatus.registeredStudentsCount} students)"
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val parsedPort = portInput.toIntOrNull()?.coerceIn(1, 65535) ?: 8000
                        onSaveAndTestLocalServer(ipInput, parsedPort, pairingCodeInput)
                    },
                    modifier = Modifier.testTag("test_local_server_button")
                ) { Text("Test Server Connection") }
            },
            dismissButton = {
                TextButton(onClick = { showLocalServerDialog = false }) { Text("Done") }
            }
        )
    }

    if (showOfflineSmsDialog) {
        var adminPhonesInput by rememberSaveable(settings.authorizedAdminPhones) {
            mutableStateOf(settings.authorizedAdminPhones.joinToString(", "))
        }
        var smsKeyInput by rememberSaveable(savedSmsAuthKey) { mutableStateOf(savedSmsAuthKey) }
        var autoFallback by rememberSaveable(settings.autoRecipientSmsFallbackEnabled) {
            mutableStateOf(settings.autoRecipientSmsFallbackEnabled)
        }
        var fallbackTimeoutInput by rememberSaveable(settings.smsFallbackTimeoutSeconds) {
            mutableStateOf(settings.smsFallbackTimeoutSeconds.toString())
        }
        var returnAckConsent by rememberSaveable(settings.studentSmsAckConsent) {
            mutableStateOf(settings.studentSmsAckConsent)
        }
        var selectedSubId by rememberSaveable(settings.preferredSmsSubscriptionId) {
            mutableStateOf(settings.preferredSmsSubscriptionId)
        }
        var copiedKey by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showOfflineSmsDialog = false },
            properties = DialogProperties(dismissOnClickOutside = false),
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Offline SIM SMS Security", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Configure the shared Offline SMS Auth Key and Authorized Admin +91 phone number so incoming offline alerts are cryptographically verified (HMAC-SHA256). Personal SMS are never read or stored.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.secondaryText
                    )
                    OutlinedTextField(
                        value = adminPhonesInput,
                        onValueChange = { adminPhonesInput = it },
                        label = { Text("Authorized Admin Phone (+91)") },
                        placeholder = { Text("+919876543210") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("offline_sms_admin_phone_input")
                    )
                    OutlinedTextField(
                        value = smsKeyInput,
                        onValueChange = {
                            smsKeyInput = it.uppercase()
                            copiedKey = false
                        },
                        label = { Text("Offline SMS Auth Key (Shared)") },
                        placeholder = { Text("XXXX-XXXX-XXXX-XXXX") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("offline_sms_auth_key_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isAdmin) {
                            OutlinedButton(
                                onClick = {
                                    smsKeyInput = onGenerateSmsAuthKey()
                                    copiedKey = false
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("generate_sms_auth_key_button")
                            ) {
                                Text("Generate Key", maxLines = 1)
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                if (smsKeyInput.isNotBlank()) {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("SENTRA SMS Auth Key", smsKeyInput))
                                    copiedKey = true
                                }
                            },
                            enabled = smsKeyInput.isNotBlank(),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (copiedKey) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (copiedKey) "Copied" else "Copy Key", maxLines = 1)
                        }
                    }

                    if (connectivity.simStatus.availableSubscriptions.size > 1) {
                        HorizontalDivider(color = ext.subtleBorder)
                        Text(
                            text = "SIM SELECTION (DUAL-SIM)",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.secondaryText
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedSubId = -1 }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("System Default SMS SIM", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            if (selectedSubId <= 0) {
                                Icon(Icons.Outlined.Check, contentDescription = "Selected", modifier = Modifier.size(18.dp))
                            }
                        }
                        connectivity.simStatus.availableSubscriptions.forEach { sub ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedSubId = sub.subscriptionId }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(sub.displayName, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                if (selectedSubId == sub.subscriptionId) {
                                    Icon(Icons.Outlined.Check, contentDescription = "Selected", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = ext.subtleBorder)
                    if (isAdmin) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Auto Recipient SMS Fallback", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Send one fallback SMS per unconfirmed consenting recipient after timeout",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.secondaryText
                                )
                            }
                            Switch(checked = autoFallback, onCheckedChange = { autoFallback = it })
                        }
                        OutlinedTextField(
                            value = fallbackTimeoutInput,
                            onValueChange = { fallbackTimeoutInput = it.filter(Char::isDigit).take(3) },
                            label = { Text("Fallback Timeout (10–120 sec)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Return Safe SMS Consent", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Allow sending one authenticated Safe SMS reply to Admin when offline (standard carrier SMS rates apply)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.secondaryText
                                )
                            }
                            Switch(checked = returnAckConsent, onCheckedChange = { returnAckConsent = it })
                        }
                    }

                    HorizontalDivider(color = ext.subtleBorder)
                    DiagLine("SMS Send Permission", if (hasSmsPermission) "Granted" else "Denied")
                    DiagLine("SMS Receive Permission", if (hasReceiveSmsPermission) "Granted" else "Denied")
                    if (!hasSmsPermission || !hasReceiveSmsPermission) {
                        OutlinedButton(
                            onClick = {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.SEND_SMS,
                                        Manifest.permission.RECEIVE_SMS,
                                        Manifest.permission.READ_PHONE_STATE
                                    )
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("request_sms_permissions_button")
                        ) {
                            Text("Grant SMS Send & Receive Permissions")
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val timeoutSec = fallbackTimeoutInput.toIntOrNull()?.coerceIn(10, 120) ?: 20
                        onSaveOfflineSmsConfig(
                            adminPhonesInput,
                            smsKeyInput,
                            autoFallback,
                            timeoutSec,
                            returnAckConsent,
                            selectedSubId
                        )
                        showOfflineSmsDialog = false
                    },
                    modifier = Modifier.testTag("save_offline_sms_config_button")
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showOfflineSmsDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showZonesDialog) {
        var zonesCsv by remember { mutableStateOf(settings.campusZones.joinToString(", ")) }
        AlertDialog(
            onDismissRequest = { showZonesDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Campus Locations", fontWeight = FontWeight.SemiBold) },
            text = {
                OutlinedTextField(
                    value = zonesCsv,
                    onValueChange = { zonesCsv = it },
                    label = { Text("Comma-separated locations") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val parsed = zonesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        if (parsed.isNotEmpty()) onUpdateCampusZones(parsed)
                        showZonesDialog = false
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showZonesDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showDiagnosticsDialog) {
        AlertDialog(
            onDismissRequest = { showDiagnosticsDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Push, Network & SMS", fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = onRefreshDiagnostics) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", modifier = Modifier.size(18.dp))
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Firebase Cloud Messaging (FCM) Live Registration Token
                    Text(
                        text = "FIREBASE CLOUD MESSAGING",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                        color = ext.secondaryText
                    )
                    DiagLine(
                        "Firebase Project",
                        fcmStatus.projectId.ifBlank { "Not Initialized" }
                    )
                    DiagLine(
                        "Push Status",
                        when {
                            fcmStatus.isFetching -> "Fetching token..."
                            resolvedFcmToken.isNotBlank() -> "Token Active"
                            fcmStatus.errorMessage != null -> "Unavailable"
                            else -> "Pending"
                        }
                    )
                    DiagLine(
                        "Notifications",
                        if (hasNotificationPermission) "Allowed" else "Permission Needed"
                    )

                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, ext.subtleBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "FCM Registration Token",
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.secondaryText
                            )
                            if (resolvedFcmToken.isNotBlank()) {
                                SelectionContainer {
                                    Text(
                                        text = resolvedFcmToken,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = MonoFontFamily,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("fcm_token_value")
                                    )
                                }
                            } else {
                                Text(
                                    text = fcmStatus.errorMessage
                                        ?: if (fcmStatus.isFetching) "Requesting registration token from Firebase..." else "No token yet. Connect to internet with Google Play Services and tap Refresh.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ext.secondaryText,
                                    modifier = Modifier.testTag("fcm_token_value")
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        if (resolvedFcmToken.isNotBlank()) {
                                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            cm.setPrimaryClip(ClipData.newPlainText("SENTRA FCM Token", resolvedFcmToken))
                                            copiedRecently = true
                                            onFcmTokenCopied()
                                        }
                                    },
                                    enabled = resolvedFcmToken.isNotBlank(),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("copy_fcm_token_button")
                                ) {
                                    Icon(
                                        imageVector = if (copiedRecently) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                        contentDescription = "Copy FCM Token",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (copiedRecently) "Copied" else "Copy Token")
                                }
                                OutlinedButton(
                                    onClick = {
                                        copiedRecently = false
                                        onRefreshFcmToken()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.testTag("refresh_fcm_token_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Refresh,
                                        contentDescription = "Refresh FCM Token",
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!hasNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        OutlinedButton(
                            onClick = {
                                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Allow Emergency Notifications")
                        }
                    }

                    HorizontalDivider(color = ext.subtleBorder, modifier = Modifier.padding(vertical = 4.dp))

                    Text(
                        text = "NETWORK & SMS FALLBACK",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                        color = ext.secondaryText
                    )
                    DiagLine("Backend Mode", settings.backendMode.label)
                    DiagLine("Internet", if (connectivity.isInternetAvailable) "Available (${connectivity.transportLabel})" else "Unavailable")
                    DiagLine("Backend Link", connectivity.cloudState.label)
                    if (settings.backendMode == BackendMode.LOCAL_PROTOTYPE) {
                        DiagLine(
                            "Local WebSocket",
                            if (localServerStatus.isWebSocketConnected) "Connected" else "Disconnected"
                        )
                        DiagLine(
                            "Local Test Devices",
                            "${localServerStatus.registeredDevicesCount}/${localServerStatus.maxTestDevices}"
                        )
                    }
                    DiagLine("SIM Availability", connectivity.simStatus.cellularStatusLabel)
                    if (connectivity.simStatus.simSlotCount > 1) {
                        DiagLine("Active SIMs Detected", "${connectivity.simStatus.simSlotCount} SIM(s)")
                    }
                    DiagLine("SMS Send Permission", if (hasSmsPermission) "Granted" else "Denied")
                    DiagLine("SMS Receive Permission", if (hasReceiveSmsPermission) "Granted" else "Denied")
                    DiagLine("Approved Test Recipients", "$consentingCount / 5 consenting")
                    DiagLine("SMS Auth Key", if (savedSmsAuthKey.isNotBlank()) "Configured" else "Not Set")
                    DiagLine("Channel Used", settings.lastCommunicationChannelUsed)
                    DiagLine("Database", "Room Ready")
                    DiagLine("Pending Sync", "$unsyncedCount operation(s)")
                    Text(
                        text = "Last SMS Sent: ${settings.lastSmsResultSummary}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonoFontFamily,
                        color = ext.secondaryText
                    )
                    Text(
                        text = "Last SENTRA SMS Received: ${settings.lastSentraSmsReceivedSummary}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = MonoFontFamily,
                        color = ext.secondaryText
                    )
                    if (!hasSmsPermission || !hasReceiveSmsPermission) {
                        OutlinedButton(
                            onClick = {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.SEND_SMS,
                                        Manifest.permission.RECEIVE_SMS,
                                        Manifest.permission.READ_PHONE_STATE
                                    )
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Grant SMS Send & Receive Permissions")
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = onTriggerSync,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.CloudSync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sync Pending Queue")
                    }
                    if (isAdmin) {
                        HorizontalDivider(color = ext.subtleBorder, modifier = Modifier.padding(vertical = 4.dp))
                        Text(
                            text = "MANUAL CHANNEL TESTS (DEMO)",
                            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                            color = ext.secondaryText
                        )
                        OutlinedButton(
                            onClick = {
                                showDiagnosticsDialog = false
                                onTriggerManualTest(ManualTestChannel.FIREBASE_PUSH)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_test_fcm_button")
                        ) { Text("Test Firebase Push") }
                        OutlinedButton(
                            onClick = {
                                showDiagnosticsDialog = false
                                onTriggerManualTest(ManualTestChannel.LOCAL_WIFI)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_test_wifi_button")
                        ) { Text("Test Local Wi-Fi") }
                        OutlinedButton(
                            onClick = {
                                showDiagnosticsDialog = false
                                onTriggerManualTest(ManualTestChannel.SIM_SMS)
                            },
                            enabled = connectivity.simStatus.cellularServiceAvailable,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("manual_test_sms_button")
                        ) { Text("Test SMS") }

                        Button(
                            onClick = { firstConsenting?.let(onTestRealSms) },
                            enabled = firstConsenting != null && connectivity.simStatus.cellularServiceAvailable,
                            modifier = Modifier.fillMaxWidth().testTag("test_real_sms_button")
                        ) {
                            Icon(Icons.Outlined.Sms, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (firstConsenting != null) "Test Single SMS -> ${firstConsenting.name}" else "Add Consenting Recipient First")
                        }
                        TextButton(
                            onClick = {
                                showDiagnosticsDialog = false
                                showResetConfirm = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = EmergencyRed, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reset Prototype Data", color = EmergencyRed)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDiagnosticsDialog = false }) { Text("Done") }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Reset Prototype Data?", fontWeight = FontWeight.SemiBold) },
            text = { Text("Clears local alerts, logs, acknowledgements, and restores default empty test recipient slots.") },
            confirmButton = {
                Button(
                    onClick = {
                        showResetConfirm = false
                        onResetPrototypeData()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EmergencyRed)
                ) { Text("Reset", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit
) {
    val ext = LocalSentraColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
            color = ext.secondaryText,
            modifier = Modifier.padding(bottom = 8.dp, start = 4.dp)
        )
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, ext.subtleBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column { content() }
        }
    }
}

@Composable
private fun SettingsRow(
    title: String,
    value: String,
    showChevron: Boolean = false,
    testTag: String? = null,
    onClick: (() -> Unit)? = null
) {
    val ext = LocalSentraColors.current
    val mod = Modifier
        .fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = 16.dp, vertical = 14.dp)
        .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)

    Row(modifier = mod, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = ext.secondaryText
        )
        if (showChevron) {
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = ext.secondaryText,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    testTag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier
        )
    }
}

@Composable
private fun DiagLine(label: String, value: String) {
    val ext = LocalSentraColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = ext.secondaryText)
        Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}
