package com.example

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.BackendMode
import com.example.domain.SentraDefaults
import com.example.domain.SentraNotificationHelper
import com.example.domain.UserRole
import com.example.ui.components.AdminPinAuthSheet
import com.example.ui.components.LocationSelectionBottomSheet
import com.example.ui.components.ProfileBottomSheet
import com.example.ui.screens.AdminDashboardScreen
import com.example.ui.screens.CampusMapScreen
import com.example.ui.screens.EmergencyHistoryScreen
import com.example.ui.screens.FacultyDashboardScreen
import com.example.ui.screens.LiveMonitoringScreen
import com.example.ui.screens.LoginScreen
import com.example.ui.screens.RecipientManagementScreen
import com.example.ui.screens.SafetyGuideScreen
import com.example.ui.screens.SettingsDiagnosticsScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.StudentHomeScreen
import com.example.ui.theme.LocalSentraColors
import com.example.ui.theme.SentraTheme
import com.example.ui.viewmodel.SentraViewModel

private enum class MainTab(
    val label: String,
    val outlinedIcon: ImageVector,
    val filledIcon: ImageVector
) {
    HOME("Home", Icons.Outlined.Home, Icons.Filled.Home),
    HISTORY("History", Icons.Outlined.History, Icons.Filled.History),
    SETTINGS("Settings", Icons.Outlined.Settings, Icons.Filled.Settings)
}

private enum class SecondaryScreen {
    NONE,
    ALERT_DETAIL,
    RECIPIENTS,
    CAMPUS_MAP,
    SAFETY_GUIDE
}

class MainActivity : ComponentActivity() {

    private val viewModel: SentraViewModel by viewModels {
        SentraViewModel.factory((application as SentraApplication).container)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleDeepLinkIntent(intent)

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            SentraTheme(themeMode = settings.themeMode) {
                SentraRootApp(viewModel = viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLinkIntent(intent)
    }

    private fun handleDeepLinkIntent(intent: Intent?) {
        viewModel.handleNotificationLaunchExtras(intent?.extras)
    }
}

@Composable
fun SentraRootApp(viewModel: SentraViewModel) {
    val context = LocalContext.current
    val isInitialized by viewModel.isInitialized.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val pendingDeepLinkAlertId by viewModel.pendingDeepLinkAlertId.collectAsStateWithLifecycle()
    val isDemoPinConfigured by viewModel.isDemoPinConfigured.collectAsStateWithLifecycle()
    val pendingAdminAuth by viewModel.pendingAdminAuth.collectAsStateWithLifecycle()
    val authError by viewModel.authError.collectAsStateWithLifecycle()
    val authLoading by viewModel.authLoading.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val manualSmsFallback by viewModel.manualSmsFallback.collectAsStateWithLifecycle()
    val incomingForegroundEmergencyId by viewModel.incomingForegroundEmergencyId.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshPermissions()
    }

    LaunchedEffect(session?.userId) {
        viewModel.refreshPermissions()
        if (session != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !viewModel.hasNotificationPermission()) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(statusBanner) {
        statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    if (!isInitialized) {
        SplashScreen()
        return
    }

    val currentSession = session
    if (currentSession == null || !currentSession.isAuthenticated) {
        LoginScreen(
            settings = settings,
            isDemoPinConfigured = isDemoPinConfigured,
            authError = authError,
            isLoading = authLoading,
            onSetupDemoAdminPin = { viewModel.configureAndAuthorizeDemoAdmin(it) },
            onVerifyDemoAdminPin = { viewModel.verifyAndAuthorizeDemoAdmin(it) },
            onLoginDemoRole = { role, zone -> viewModel.loginDemoProfile(role, zone) },
            onLoginCognito = { user, pass -> viewModel.loginWithCognito(user, pass) },
            onClearError = { viewModel.clearAuthError() }
        )
        return
    }

    var activeTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var secondaryScreen by rememberSaveable { mutableStateOf(SecondaryScreen.NONE) }
    var showProfileSheet by remember { mutableStateOf(false) }
    var showCampusLocationSheet by remember { mutableStateOf(false) }

    // If user switches out of Admin while viewing Admin-only recipients screen, exit cleanly
    LaunchedEffect(currentSession.role) {
        if (currentSession.role != UserRole.ADMIN && secondaryScreen == SecondaryScreen.RECIPIENTS) {
            secondaryScreen = SecondaryScreen.NONE
        }
    }

    // Route directly to Alert Details when opened from an FCM emergency notification tap
    LaunchedEffect(pendingDeepLinkAlertId) {
        if (!pendingDeepLinkAlertId.isNullOrBlank()) {
            secondaryScreen = SecondaryScreen.ALERT_DETAIL
            viewModel.consumePendingDeepLinkAlert()
        }
    }

    // Immediately show active emergency alert screen on foreground Student/Faculty devices when a new alert arrives
    LaunchedEffect(incomingForegroundEmergencyId, currentSession.role) {
        if (!incomingForegroundEmergencyId.isNullOrBlank()) {
            if (currentSession.role != UserRole.ADMIN) {
                secondaryScreen = SecondaryScreen.NONE
                activeTab = MainTab.HOME
            }
            viewModel.consumeIncomingForegroundEmergency()
        }
    }

    BackHandler(enabled = secondaryScreen != SecondaryScreen.NONE || activeTab != MainTab.HOME) {
        if (secondaryScreen != SecondaryScreen.NONE) {
            secondaryScreen = SecondaryScreen.NONE
        } else {
            activeTab = MainTab.HOME
        }
    }

    MinimalThreeTabScaffold(
        snackbarHostState = snackbarHostState,
        activeTab = activeTab,
        showBottomBar = secondaryScreen == SecondaryScreen.NONE,
        onSelectTab = {
            secondaryScreen = SecondaryScreen.NONE
            activeTab = it
        }
    ) {
        // Lightweight 200ms crossfade between destinations with scoped StateFlow collection
        // so updates to logs/recipients/FCM never trigger recompositions on the Home screen.
        Crossfade(
            targetState = Pair(secondaryScreen, activeTab),
            animationSpec = tween(durationMillis = 200),
            label = "sentra_screen_transition"
        ) { (targetSecondary, targetTab) ->
            when (targetSecondary) {
                SecondaryScreen.ALERT_DETAIL -> {
                    val selectedMonitorId by viewModel.selectedMonitorEmergencyId.collectAsStateWithLifecycle()
                    val emergencies by viewModel.emergencies.collectAsStateWithLifecycle()
                    val recipients by viewModel.recipients.collectAsStateWithLifecycle()
                    val deliveryLogs by viewModel.deliveryLogs.collectAsStateWithLifecycle()
                    val acknowledgements by viewModel.acknowledgements.collectAsStateWithLifecycle()
                    val connectivity by viewModel.connectivity.collectAsStateWithLifecycle()
                    val localAckSummaries by viewModel.localAckSummaries.collectAsStateWithLifecycle()
                    val isAlarmPlaying by viewModel.isAlarmPlaying.collectAsStateWithLifecycle()
                    val resolvedId = selectedMonitorId ?: emergencies.firstOrNull()?.emergencyId
                    LiveMonitoringScreen(
                        selectedEmergencyId = selectedMonitorId,
                        isAdmin = currentSession.role == UserRole.ADMIN,
                        currentUserId = currentSession.userId,
                        emergencies = emergencies,
                        recipients = recipients,
                        deliveryLogs = deliveryLogs,
                        acknowledgements = acknowledgements,
                        settings = settings,
                        connectivity = connectivity,
                        localAckSummary = resolvedId?.let { localAckSummaries[it] },
                        isLocalPrototypeMode = settings.backendMode == BackendMode.LOCAL_PROTOTYPE,
                        isAlarmPlaying = isAlarmPlaying,
                        onMuteAlarm = { viewModel.muteActiveAlarm() },
                        onRefreshLocalStats = { viewModel.refreshLocalAlertSummaries() },
                        onBack = { secondaryScreen = SecondaryScreen.NONE },
                        onTriggerSmsFallback = { viewModel.triggerSmsFallbackForUnconfirmed(it) },
                        onDeclareAllClear = { id, smsFallback -> viewModel.declareAllClear(id, smsFallback) },
                        onMarkSafe = { viewModel.markSafe(it) }
                    )
                }

                SecondaryScreen.RECIPIENTS -> {
                    val recipients by viewModel.recipients.collectAsStateWithLifecycle()
                    RecipientManagementScreen(
                        settings = settings,
                        recipients = recipients,
                        onBack = { secondaryScreen = SecondaryScreen.NONE },
                        onSaveRecipient = { id, name, phone, role, zone, consent, active, onErr, onOk ->
                            viewModel.saveRecipient(id, name, phone, role, zone, consent, active, onErr, onOk)
                        },
                        onDeleteRecipient = { viewModel.deleteRecipient(it) }
                    )
                }

                SecondaryScreen.CAMPUS_MAP -> CampusMapScreen(
                    customMapUri = settings.customCampusMapUri,
                    isAdmin = currentSession.role == UserRole.ADMIN,
                    onBack = { secondaryScreen = SecondaryScreen.NONE },
                    onUpdateCustomMapUri = { viewModel.updateCustomCampusMapUri(it) }
                )

                SecondaryScreen.SAFETY_GUIDE -> SafetyGuideScreen(
                    languageCode = settings.languageCode,
                    onBack = { secondaryScreen = SecondaryScreen.NONE },
                    onToggleLanguage = {
                        viewModel.setLanguage(if (settings.languageCode == "hi") "en" else "hi")
                    }
                )

                SecondaryScreen.NONE -> when (targetTab) {
                    MainTab.HOME -> {
                        val connectivity by viewModel.connectivity.collectAsStateWithLifecycle()
                        val activeEmergencies by viewModel.activeEmergencies.collectAsStateWithLifecycle()
                        when (currentSession.role) {
                            UserRole.ADMIN -> {
                                val isBroadcasting by viewModel.isBroadcasting.collectAsStateWithLifecycle()
                                val lastBroadcastSuccessId by viewModel.lastBroadcastSuccessId.collectAsStateWithLifecycle()
                                AdminDashboardScreen(
                                    session = currentSession,
                                    settings = settings,
                                    connectivity = connectivity,
                                    activeEmergencies = activeEmergencies,
                                    isBroadcasting = isBroadcasting,
                                    lastBroadcastSuccessId = lastBroadcastSuccessId,
                                    onClearBroadcastSuccess = { viewModel.clearLastBroadcastSuccess() },
                                    onProfileClick = { showProfileSheet = true },
                                    onSendEmergency = { type, location ->
                                        viewModel.triggerQuickEmergencyBroadcast(type, location)
                                    },
                                    onOpenEmergencyDetail = { id ->
                                        viewModel.selectEmergencyForMonitor(id)
                                        secondaryScreen = SecondaryScreen.ALERT_DETAIL
                                    }
                                )
                            }

                            UserRole.STUDENT -> {
                                val acknowledgements by viewModel.acknowledgements.collectAsStateWithLifecycle()
                                val isAlarmPlaying by viewModel.isAlarmPlaying.collectAsStateWithLifecycle()
                                StudentHomeScreen(
                                    session = currentSession,
                                    settings = settings,
                                    connectivity = connectivity,
                                    activeEmergencies = activeEmergencies,
                                    acknowledgements = acknowledgements,
                                    isAlarmPlaying = isAlarmPlaying,
                                    onMuteAlarm = { viewModel.muteActiveAlarm() },
                                    onProfileClick = { showProfileSheet = true },
                                    onMarkSafe = { viewModel.markSafe(it) },
                                    onSendSafeAckSms = { viewModel.sendSafeAckViaSms(it) },
                                    onOpenSafetyGuide = { secondaryScreen = SecondaryScreen.SAFETY_GUIDE },
                                    onOpenCampusMap = { secondaryScreen = SecondaryScreen.CAMPUS_MAP }
                                )
                            }

                            UserRole.FACULTY -> {
                                val acknowledgements by viewModel.acknowledgements.collectAsStateWithLifecycle()
                                val isAlarmPlaying by viewModel.isAlarmPlaying.collectAsStateWithLifecycle()
                                FacultyDashboardScreen(
                                    session = currentSession,
                                    settings = settings,
                                    connectivity = connectivity,
                                    activeEmergencies = activeEmergencies,
                                    acknowledgements = acknowledgements,
                                    isAlarmPlaying = isAlarmPlaying,
                                    onMuteAlarm = { viewModel.muteActiveAlarm() },
                                    onProfileClick = { showProfileSheet = true },
                                    onMarkSafe = { viewModel.markSafe(it) },
                                    onSendSafeAckSms = { viewModel.sendSafeAckViaSms(it) },
                                    onOpenSafetyGuide = { secondaryScreen = SecondaryScreen.SAFETY_GUIDE },
                                    onOpenCampusMap = { secondaryScreen = SecondaryScreen.CAMPUS_MAP }
                                )
                            }
                        }
                    }

                    MainTab.HISTORY -> {
                        val emergencies by viewModel.emergencies.collectAsStateWithLifecycle()
                        val deliveryLogs by viewModel.deliveryLogs.collectAsStateWithLifecycle()
                        val acknowledgements by viewModel.acknowledgements.collectAsStateWithLifecycle()
                        EmergencyHistoryScreen(
                            emergencies = emergencies,
                            deliveryLogs = deliveryLogs,
                            acknowledgements = acknowledgements,
                            onSelectEmergency = { id ->
                                viewModel.selectEmergencyForMonitor(id)
                                secondaryScreen = SecondaryScreen.ALERT_DETAIL
                            }
                        )
                    }

                    MainTab.SETTINGS -> {
                        val connectivity by viewModel.connectivity.collectAsStateWithLifecycle()
                        val fcmStatus by viewModel.fcmStatus.collectAsStateWithLifecycle()
                        val localServerStatus by viewModel.localServerStatus.collectAsStateWithLifecycle()
                        val recipients by viewModel.recipients.collectAsStateWithLifecycle()
                        val unsyncedCount by viewModel.unsyncedCount.collectAsStateWithLifecycle()
                        val hasSmsPermission by viewModel.hasSmsPermission.collectAsStateWithLifecycle()
                        val hasReceiveSmsPermission by viewModel.hasReceiveSmsPermission.collectAsStateWithLifecycle()
                        val hasNotificationPermission by viewModel.hasNotificationPermission.collectAsStateWithLifecycle()
                        val isTestSoundPlaying by viewModel.isTestSoundPlaying.collectAsStateWithLifecycle()
                        SettingsDiagnosticsScreen(
                            session = currentSession,
                            settings = settings,
                            connectivity = connectivity,
                            fcmStatus = fcmStatus,
                            localServerStatus = localServerStatus,
                            savedLocalPairingCode = viewModel.getSavedLocalPairingCode(),
                            recipients = recipients,
                            unsyncedCount = unsyncedCount,
                            hasSmsPermission = hasSmsPermission,
                            hasReceiveSmsPermission = hasReceiveSmsPermission,
                            hasNotificationPermission = hasNotificationPermission,
                            savedSmsAuthKey = viewModel.getSavedSmsAuthKey(),
                            isTestSoundPlaying = isTestSoundPlaying,
                            onOpenRoleSwitcher = { showProfileSheet = true },
                            onOpenLocationPicker = { showCampusLocationSheet = true },
                            onOpenRecipients = { secondaryScreen = SecondaryScreen.RECIPIENTS },
                            onOpenCampusMap = { secondaryScreen = SecondaryScreen.CAMPUS_MAP },
                            onOpenSafetyGuide = { secondaryScreen = SecondaryScreen.SAFETY_GUIDE },
                            onSetThemeMode = { viewModel.setThemeMode(it) },
                            onSetSoundVibration = { viewModel.setSoundAndVibrationEnabled(it) },
                            onSetEmergencyAlarmEnabled = { viewModel.setEmergencyAlarmEnabled(it) },
                            onSetVibrationEnabled = { viewModel.setVibrationEnabled(it) },
                            onTestEmergencySound = { viewModel.testEmergencySound() },
                            onStopTestEmergencySound = { viewModel.stopTestEmergencySound() },
                            onSetLanguage = { viewModel.setLanguage(it) },
                            onTogglePrototypeMode = { viewModel.setPrototypeMode(it) },
                            onSetBackendMode = { viewModel.setBackendMode(it) },
                            onSaveAndTestLocalServer = { ip, port, code ->
                                viewModel.saveAndTestLocalServerConfig(ip, port, code)
                            },
                            onTriggerManualTest = { viewModel.triggerManualCommunicationTest(it) },
                            onGenerateSmsAuthKey = { viewModel.generateNewSmsAuthKey() },
                            onSaveOfflineSmsConfig = { phones, key, autoFb, timeoutSec, ackConsent, subId ->
                                viewModel.saveOfflineSmsConfiguration(
                                    authorizedAdminPhonesRaw = phones,
                                    smsAuthKey = key,
                                    autoFallbackEnabled = autoFb,
                                    fallbackTimeoutSeconds = timeoutSec,
                                    studentSmsAckConsent = ackConsent,
                                    preferredSmsSubscriptionId = subId
                                )
                            },
                            onSaveAwsConfig = { url, region, clientId -> viewModel.saveAwsConfig(url, region, clientId) },
                            onUpdateCampusZones = { viewModel.updateCampusZones(it) },
                            onUpdateAdminPin = { viewModel.updateDemoAdminPin(it) },
                            onTestRealSms = { viewModel.sendDiagnosticTestSms(it) },
                            onTriggerSync = { viewModel.triggerManualSyncNow() },
                            onRefreshDiagnostics = { viewModel.refreshConnectivityAndCloud() },
                            onRefreshFcmToken = { viewModel.refreshFcmToken(showConfirmation = true) },
                            onFcmTokenCopied = { viewModel.notifyFcmTokenCopied() },
                            onResetPrototypeData = { viewModel.resetPrototypeData() },
                            onSignOut = { viewModel.logout() }
                        )
                    }
                }
            }
        }
    }

    // Minimal Profile & Role Switcher Bottom Sheet
    if (showProfileSheet) {
        ProfileBottomSheet(
            session = currentSession,
            onDismiss = { showProfileSheet = false },
            onSelectRole = { targetRole -> viewModel.requestSwitchRole(targetRole) },
            onOpenAccountSettings = {
                secondaryScreen = SecondaryScreen.NONE
                activeTab = MainTab.SETTINGS
            },
            onChangeCampusLocation = { showCampusLocationSheet = true },
            onSignOut = { viewModel.logout() }
        )
    }

    // Campus Location Picker Sheet (Profile / Settings)
    if (showCampusLocationSheet) {
        val personalZones = remember(settings.campusZones) {
            settings.campusZones.filterNot { it.equals(SentraDefaults.ENTIRE_CAMPUS_ZONE, ignoreCase = true) }
        }
        LocationSelectionBottomSheet(
            title = "Change Campus Location",
            locations = personalZones.ifEmpty { listOf("IIST Block A") },
            selectedLocation = currentSession.campusZone,
            onSelect = { viewModel.updateUserCampusZone(it) },
            onDismiss = { showCampusLocationSheet = false }
        )
    }

    // Strict Admin Authorization Dialog (PIN Setup / Verification)
    pendingAdminAuth?.let { pending ->
        AdminPinAuthSheet(
            actionLabel = pending.label,
            isPinConfigured = isDemoPinConfigured,
            authError = authError,
            isBusy = authLoading,
            onSetupPin = { viewModel.configureAndAuthorizeDemoAdmin(it) },
            onVerifyPin = { viewModel.verifyAndAuthorizeDemoAdmin(it) },
            onDismiss = { viewModel.dismissAdminAuthPrompt() }
        )
    }

    // Manual Native SMS App Fallback Dialog when SEND_SMS permission is denied
    manualSmsFallback?.let { req ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissManualSmsFallback() },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text("Open Native SMS App", fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    "Direct SMS permission is not granted. Open your SMS app prefilled with ${req.phoneNumbers.size} recipient(s) and press Send manually."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val intent = viewModel.buildManualSmsIntent(req.phoneNumbers, req.messageBody)
                        runCatching { context.startActivity(intent) }
                        viewModel.dismissManualSmsFallback()
                    }
                ) { Text("Open SMS App") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissManualSmsFallback() }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MinimalThreeTabScaffold(
    snackbarHostState: SnackbarHostState,
    activeTab: MainTab,
    showBottomBar: Boolean,
    onSelectTab: (MainTab) -> Unit,
    content: @Composable () -> Unit
) {
    val ext = LocalSentraColors.current
    val tabs = MainTab.entries

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        if (useRail) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (showBottomBar) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxHeight()
                        ) {
                            tabs.forEach { tab ->
                                val selected = activeTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { onSelectTab(tab) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.filledIcon else tab.outlinedIcon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = { Text(tab.label) }
                                )
                            }
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        content()
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (showBottomBar) {
                        Column {
                            HorizontalDivider(color = ext.subtleBorder, thickness = 1.dp)
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface,
                                tonalElevation = 0.dp
                            ) {
                                tabs.forEach { tab ->
                                    val selected = activeTab == tab
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = { onSelectTab(tab) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) tab.filledIcon else tab.outlinedIcon,
                                                contentDescription = tab.label
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = tab.label,
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.onSurface,
                                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                            unselectedIconColor = ext.secondaryText,
                                            unselectedTextColor = ext.secondaryText,
                                            indicatorColor = Color.Transparent
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    content()
                }
            }
        }
    }
}
