package com.example.ui.viewmodel

import android.os.Bundle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.data.local.AcknowledgementEntity
import com.example.data.local.DeliveryLogEntity
import com.example.data.local.EmergencyEntity
import com.example.data.local.EmergencyTemplateEntity
import com.example.data.local.PendingSyncEntity
import com.example.data.local.RecipientEntity
import com.example.data.local.SentraSettingsState
import com.example.data.local.UserEntity
import com.example.data.remote.CognitoAuthResult
import com.example.data.remote.LocalWebSocketCallback
import com.example.data.repository.BroadcastExecutionResult
import com.example.domain.AuthSession
import com.example.domain.BackendMode
import com.example.domain.CloudConnectionState
import com.example.domain.ConnectivitySnapshot
import com.example.domain.EmergencyMessageComposer
import com.example.domain.EmergencySeverity
import com.example.domain.EmergencyStatus
import com.example.domain.EmergencyType
import com.example.domain.FcmStatusSnapshot
import com.example.domain.LocalIncidentAckSummary
import com.example.domain.LocalServerStatus
import com.example.domain.ManualTestChannel
import com.example.domain.OperatingMode
import com.example.domain.PhoneNumberValidator
import com.example.domain.SentraDefaults
import com.example.domain.SentraNotificationHelper
import com.example.domain.SentraSmsAuthenticator
import com.example.domain.SmsDispatchOutcome
import com.example.domain.SyncStatus
import com.example.domain.UserRole
import com.example.ui.theme.ThemeMode
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class ManualSmsFallbackRequest(
    val emergencyId: String,
    val phoneNumbers: List<String>,
    val messageBody: String
)

@Immutable
data class PendingAdminAction(
    val label: String,
    val onAuthorized: () -> Unit
)

class SentraViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val repo = container.repository
    private val prefs = container.preferences
    private val credentialStore = container.credentialStore
    private val cognitoAuth = container.cognitoAuthService
    private val dispatchInFlight = AtomicBoolean(false)

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val _session = MutableStateFlow<AuthSession?>(null)
    val session: StateFlow<AuthSession?> = _session.asStateFlow()

    // Tracks whether Admin PIN/Cognito has been actively verified in this session.
    // On first launch, Admin Home Screen displays in a safe preview state,
    // and any real broadcast or privileged change strictly requires PIN/Cognito authorization.
    private val _isAdminVerified = MutableStateFlow(false)
    val isAdminVerified: StateFlow<Boolean> = _isAdminVerified.asStateFlow()

    private val _pendingAdminAuth = MutableStateFlow<PendingAdminAction?>(null)
    val pendingAdminAuth: StateFlow<PendingAdminAction?> = _pendingAdminAuth.asStateFlow()

    private val _isDemoPinConfigured = MutableStateFlow(credentialStore.isDemoAdminPinConfigured())
    val isDemoPinConfigured: StateFlow<Boolean> = _isDemoPinConfigured.asStateFlow()

    private val _selectedMonitorEmergencyId = MutableStateFlow<String?>(null)
    val selectedMonitorEmergencyId: StateFlow<String?> = _selectedMonitorEmergencyId.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _authLoading = MutableStateFlow(false)
    val authLoading: StateFlow<Boolean> = _authLoading.asStateFlow()

    private val _isBroadcasting = MutableStateFlow(false)
    val isBroadcasting: StateFlow<Boolean> = _isBroadcasting.asStateFlow()

    private val _lastBroadcastSuccessId = MutableStateFlow<String?>(null)
    val lastBroadcastSuccessId: StateFlow<String?> = _lastBroadcastSuccessId.asStateFlow()

    private val _manualSmsFallback = MutableStateFlow<ManualSmsFallbackRequest?>(null)
    val manualSmsFallback: StateFlow<ManualSmsFallbackRequest?> = _manualSmsFallback.asStateFlow()

    private val _pendingDeepLinkAlertId = MutableStateFlow<String?>(null)
    val pendingDeepLinkAlertId: StateFlow<String?> = _pendingDeepLinkAlertId.asStateFlow()

    private val _hasSmsPermission = MutableStateFlow(container.connectivityMonitor.hasSendSmsPermission())
    val hasSmsPermission: StateFlow<Boolean> = _hasSmsPermission.asStateFlow()

    private val _hasReceiveSmsPermission = MutableStateFlow(container.connectivityMonitor.hasReceiveSmsPermission())
    val hasReceiveSmsPermission: StateFlow<Boolean> = _hasReceiveSmsPermission.asStateFlow()

    private val _hasNotificationPermission = MutableStateFlow(container.connectivityMonitor.hasNotificationPermission())
    val hasNotificationPermission: StateFlow<Boolean> = _hasNotificationPermission.asStateFlow()

    private val _localServerStatus = MutableStateFlow(LocalServerStatus())
    val localServerStatus: StateFlow<LocalServerStatus> = _localServerStatus.asStateFlow()

    private val _localAckSummaries = MutableStateFlow<Map<String, LocalIncidentAckSummary>>(emptyMap())
    val localAckSummaries: StateFlow<Map<String, LocalIncidentAckSummary>> = _localAckSummaries.asStateFlow()

    val connectivity: StateFlow<ConnectivitySnapshot> = container.connectivityMonitor.snapshot
    val fcmStatus: StateFlow<FcmStatusSnapshot> = container.fcmTokenManager.status
    val isAlarmPlaying: StateFlow<Boolean> = container.alertSoundManager.isAlarmPlaying
    val isTestSoundPlaying: StateFlow<Boolean> = container.alertSoundManager.isTestSoundPlaying
    val incomingForegroundEmergencyId: StateFlow<String?> = container.alertSoundManager.incomingForegroundEmergencyId

    private val wsCallback = object : LocalWebSocketCallback {
        override fun onIncomingEmergency(entity: EmergencyEntity, title: String, body: String) {
            container.applicationScope.launch {
                repo.handleIncomingLocalWebSocketAlert(entity, title, body)
            }
        }

        override fun onIncomingAllClear(emergencyId: String, resolvedAt: Long, title: String, body: String) {
            container.applicationScope.launch {
                repo.handleIncomingLocalAllClear(emergencyId, resolvedAt, title, body)
            }
        }

        override fun onAckSummaryUpdated(summary: LocalIncidentAckSummary) {
            _localAckSummaries.value = _localAckSummaries.value + (summary.incidentId to summary)
            _localServerStatus.value = _localServerStatus.value.copy(
                registeredStudentsCount = summary.registeredStudents
            )
        }
    }

    val settings: StateFlow<SentraSettingsState> = repo.settingsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        SentraSettingsState()
    )

    val recipients: StateFlow<List<RecipientEntity>> = repo.recipientsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val emergencies: StateFlow<List<EmergencyEntity>> = repo.emergenciesFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val activeEmergencies: StateFlow<List<EmergencyEntity>> = repo.activeEmergenciesFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val deliveryLogs: StateFlow<List<DeliveryLogEntity>> = repo.deliveryLogsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val acknowledgements: StateFlow<List<AcknowledgementEntity>> = repo.acknowledgementsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val pendingSync: StateFlow<List<PendingSyncEntity>> = repo.pendingSyncFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    val unsyncedCount: StateFlow<Int> = repo.unsyncedCountFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        0
    )

    val templates: StateFlow<List<EmergencyTemplateEntity>> = repo.templatesFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    init {
        viewModelScope.launch {
            // Load essential local configuration first without blocking first frame on network I/O
            val snap = withContext(Dispatchers.IO) { prefs.getSnapshot() }
            _isDemoPinConfigured.value = withContext(Dispatchers.IO) {
                credentialStore.isDemoAdminPinConfigured()
            }

            if (snap.lastSessionUserId.isNotBlank() && snap.lastSessionRole.isNotBlank()) {
                val restoredRole = runCatching { UserRole.valueOf(snap.lastSessionRole) }.getOrNull()
                if (restoredRole != null) {
                    val allowedOffline = snap.lastSessionIsDemo ||
                        withContext(Dispatchers.IO) { credentialStore.hasValidOfflineAuthorizationPolicy() }
                    if (allowedOffline) {
                        _session.value = AuthSession(
                            userId = snap.lastSessionUserId,
                            displayName = snap.lastSessionUserName,
                            role = restoredRole,
                            campusZone = snap.lastSessionZone,
                            isDemoMode = snap.lastSessionIsDemo,
                            isAuthenticated = true,
                            authorizationPolicyValid = true
                        )
                        // Production Cognito Admin with valid policy is verified;
                        // Demo Admin requires PIN verification before live dispatch unless already verified.
                        _isAdminVerified.value = !snap.lastSessionIsDemo && restoredRole == UserRole.ADMIN
                    }
                }
            }

            // Safe Preview Launch State: display the clean Admin Home Screen immediately in TEST MODE
            // while gating all real alert transmissions behind PIN/Cognito verification.
            if (_session.value == null && snap.isPrototypeMode) {
                _session.value = AuthSession(
                    userId = "demo_admin_01",
                    displayName = "Campus Operator",
                    role = UserRole.ADMIN,
                    campusZone = snap.lastSessionZone.ifBlank { "IIST Block A" },
                    isDemoMode = true,
                    isAuthenticated = true,
                    authorizationPolicyValid = true
                )
                _isAdminVerified.value = false
            }

            // Unblock first screen immediately before deferred background DB seeding or cloud health probes
            _isInitialized.value = true

            // Keep Local WebSocket connection indicator synchronized with UI
            viewModelScope.launch {
                container.localWebSocketManager.isConnected.collect { connected ->
                    _localServerStatus.value = _localServerStatus.value.copy(isWebSocketConnected = connected)
                }
            }

            // Ensure default templates & test recipient slots exist (idempotent no-op if already seeded)
            container.applicationScope.launch {
                runCatching { repo.ensureSeeded() }
                if (snap.backendMode == BackendMode.LOCAL_PROTOTYPE && snap.localServerIp.isNotBlank()) {
                    val savedCode = credentialStore.getLocalPairingCode().orEmpty()
                    val restored = _session.value
                    val token = container.fcmTokenManager.status.value.token.ifBlank { snap.fcmToken }
                    val status = repo.testAndRegisterLocalServer(
                        serverIp = snap.localServerIp,
                        serverPort = snap.localServerPort,
                        pairingCode = savedCode,
                        userName = restored?.displayName ?: snap.lastSessionUserName.ifBlank { "SENTRA Device" },
                        campusZone = restored?.campusZone ?: snap.lastSessionZone,
                        fcmToken = token,
                        isWsConnected = container.localWebSocketManager.isConnected.value
                    )
                    _localServerStatus.value = status
                    repo.refreshCloudHealth(forceRefresh = true)
                    if (status.isRegistered) {
                        connectLocalWebSocketIfConfigured()
                        refreshLocalAlertSummaries()
                    }
                } else if (snap.awsApiBaseUrl.isNotBlank()) {
                    // Only probe AWS cloud health on launch when an AWS endpoint is actually configured
                    val cloud = repo.refreshCloudHealth(forceRefresh = false)
                    if (cloud == CloudConnectionState.CONNECTED) {
                        prefs.setLastSyncEpochMillis(System.currentTimeMillis())
                        val restored = _session.value
                        if (restored != null && !restored.isDemoMode) {
                            val token = container.fcmTokenManager.status.value.token.ifBlank { snap.fcmToken }
                            if (token.isNotBlank()) {
                                repo.registerDeviceWithBackend(
                                    userId = restored.userId,
                                    fcmToken = token,
                                    role = restored.role.name,
                                    campusZone = restored.campusZone
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        container.localWebSocketManager.disconnect()
        container.alertSoundManager.stopTestSound()
    }

    private fun connectLocalWebSocketIfConfigured() {
        container.applicationScope.launch(Dispatchers.IO) {
            val snap = prefs.getSnapshot()
            val code = credentialStore.getLocalPairingCode().orEmpty()
            if (snap.backendMode != BackendMode.LOCAL_PROTOTYPE || snap.localServerIp.isBlank() || code.isBlank()) {
                container.localWebSocketManager.disconnect()
                return@launch
            }
            val deviceId = prefs.getOrCreateLocalDeviceId()
            val zone = _session.value?.campusZone ?: snap.lastSessionZone
            container.localWebSocketManager.connect(
                serverIp = snap.localServerIp,
                serverPort = snap.localServerPort,
                pairingCode = code,
                deviceId = deviceId,
                campusZone = zone,
                cb = wsCallback
            )
        }
    }

    fun getSavedLocalPairingCode(): String = credentialStore.getLocalPairingCode().orEmpty()

    fun setBackendMode(mode: BackendMode) {
        viewModelScope.launch {
            prefs.setBackendMode(mode)
            if (mode == BackendMode.AWS_CLOUD) {
                container.localWebSocketManager.disconnect()
            } else {
                connectLocalWebSocketIfConfigured()
                refreshLocalAlertSummaries()
            }
            val cloud = repo.refreshCloudHealth(forceRefresh = true)
            _statusBanner.value = "Switched to ${mode.label} (${cloud.label})."
        }
    }

    fun saveAndTestLocalServerConfig(ip: String, port: Int, pairingCode: String) {
        viewModelScope.launch {
            val cleanIp = ip.trim()
            val cleanPort = port.coerceIn(1, 65535)
            val cleanCode = pairingCode.trim()
            prefs.setLocalBackendConfiguration(cleanIp, cleanPort)
            credentialStore.saveLocalPairingCode(cleanCode)

            val sess = _session.value
            val snap = prefs.getSnapshot()
            val token = fcmStatus.value.token.ifBlank { snap.fcmToken }
            val status = withContext(Dispatchers.IO) {
                repo.testAndRegisterLocalServer(
                    serverIp = cleanIp,
                    serverPort = cleanPort,
                    pairingCode = cleanCode,
                    userName = sess?.displayName ?: snap.lastSessionUserName.ifBlank { "SENTRA Device" },
                    campusZone = sess?.campusZone ?: snap.lastSessionZone,
                    fcmToken = token,
                    isWsConnected = container.localWebSocketManager.isConnected.value
                )
            }
            _localServerStatus.value = status
            repo.refreshCloudHealth(forceRefresh = true)

            if (status.isRegistered) {
                // Align device role cleanly with the server-verified pairing code role
                val zone = sess?.campusZone ?: snap.lastSessionZone.ifBlank { "IIST Block A" }
                if (status.authenticatedRole.equals("STUDENT", ignoreCase = true) && sess?.role != UserRole.STUDENT) {
                    loginDemoProfile(UserRole.STUDENT, zone, verified = false)
                } else if (status.authenticatedRole.equals("ADMIN", ignoreCase = true)) {
                    if (sess?.role != UserRole.ADMIN) {
                        loginDemoProfile(UserRole.ADMIN, zone, verified = true)
                    } else {
                        _isAdminVerified.value = true
                    }
                }
                connectLocalWebSocketIfConfigured()
                refreshLocalAlertSummaries()
            } else {
                container.localWebSocketManager.disconnect()
            }
            _statusBanner.value = status.statusMessage
        }
    }

    fun refreshLocalAlertSummaries() {
        container.applicationScope.launch(Dispatchers.IO) {
            val (regStudents, summaries) = repo.fetchLocalAckSummaries()
            if (summaries.isNotEmpty() || regStudents > 0) {
                _localAckSummaries.value = _localAckSummaries.value + summaries
                _localServerStatus.value = _localServerStatus.value.copy(
                    registeredStudentsCount = regStudents
                )
            }
        }
    }

    fun triggerManualCommunicationTest(channel: ManualTestChannel) {
        val currentSession = _session.value
        if (currentSession?.role != UserRole.ADMIN) {
            _statusBanner.value = "Admin authorization required for communication tests."
            return
        }
        requireAdminAuthorization("Authorize ${channel.label}") {
            val zone = currentSession.campusZone.ifBlank { "IIST Block A" }
            val lang = settings.value.languageCode
            val instructions = getTemplateText(EmergencyType.FIRE, listOf(zone), lang)
            broadcastEmergencyInternal(
                emergencyType = EmergencyType.FIRE,
                severity = EmergencySeverity.HIGH,
                targetZones = listOf(zone),
                instructions = instructions,
                forceSmsFallback = channel == ManualTestChannel.SIM_SMS,
                manualTestChannel = channel
            )
        }
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun clearLastBroadcastSuccess() {
        _lastBroadcastSuccessId.value = null
    }

    fun clearAuthError() {
        _authError.value = null
    }

    fun dismissManualSmsFallback() {
        _manualSmsFallback.value = null
    }

    fun dismissAdminAuthPrompt() {
        _pendingAdminAuth.value = null
        _authError.value = null
    }

    fun selectEmergencyForMonitor(emergencyId: String?) {
        _selectedMonitorEmergencyId.value = emergencyId
    }

    fun consumePendingDeepLinkAlert() {
        _pendingDeepLinkAlertId.value = null
    }

    /**
     * Handles both direct SENTRA notification taps and Android OS background FCM notification taps.
     * Persists any background FCM payload into Room if not already recorded and routes to alert details.
     */
    fun handleNotificationLaunchExtras(extras: Bundle?) {
        if (extras == null || extras.isEmpty) return

        val explicitId = extras.getString(SentraNotificationHelper.EXTRA_EMERGENCY_ID)?.trim()
        val fcmDataId = extras.getString("emergencyId")?.trim()
        val googleMsgId = extras.getString("google.message_id")?.trim()

        val resolvedId = explicitId?.takeIf { it.isNotBlank() }
            ?: fcmDataId?.takeIf { it.isNotBlank() }
            ?: googleMsgId?.filter { it.isLetterOrDigit() }?.takeLast(8)?.uppercase()
                ?.takeIf { it.isNotBlank() }?.let { "FCM-$it" }
            ?: return

        viewModelScope.launch {
            // Mark as already handled so tapping an OS-sounded notification never triggers a duplicate in-app alarm
            container.alertSoundManager.markEmergencyAlreadyHandled(resolvedId)
            container.alertSoundManager.stopActiveAlarm()
            // If launched from an Android background FCM system tray tap, ensure the alert is saved in Room
            val isBackgroundFcmPayload = fcmDataId != null || googleMsgId != null
            if (isBackgroundFcmPayload) {
                val now = System.currentTimeMillis()
                val eventType = extras.getString("eventType") ?: "EMERGENCY"
                if (eventType.equals("ALL_CLEAR", ignoreCase = true)) {
                    repo.handleIncomingAllClearPush(resolvedId, now)
                } else {
                    val emergencyType = EmergencyType.fromCode(
                        extras.getString("emergencyType") ?: EmergencyType.OTHER.code
                    )
                    val targetZones = extras.getString("targetZones")?.takeIf { it.isNotBlank() }
                        ?: SentraDefaults.ENTIRE_CAMPUS_ZONE
                    val instructions = extras.getString("instructions")?.takeIf { it.isNotBlank() }
                        ?: extras.getString("body")?.takeIf { it.isNotBlank() }
                        ?: extras.getString("gcm.notification.body")?.takeIf { it.isNotBlank() }
                        ?: "Campus emergency alert received via Firebase Cloud Messaging."
                    val entity = EmergencyEntity(
                        emergencyId = resolvedId,
                        emergencyType = emergencyType.code,
                        severity = extras.getString("severity")?.takeIf { it.isNotBlank() }
                            ?: emergencyType.defaultSeverity.name,
                        instructions = instructions,
                        createdAt = extras.getString("createdAt")?.toLongOrNull() ?: now,
                        createdBy = extras.getString("createdBy")?.takeIf { it.isNotBlank() }
                            ?: "Campus Control (FCM)",
                        status = EmergencyStatus.ACTIVE.name,
                        targetZones = targetZones,
                        deliveryMode = OperatingMode.ONLINE.name,
                        isPrototypeTest = extras.getString("isPrototypeTest")?.toBooleanStrictOrNull() ?: false
                    )
                    repo.handleIncomingEmergencyPush(entity)
                }
            }
            _selectedMonitorEmergencyId.value = resolvedId
            _pendingDeepLinkAlertId.value = resolvedId
        }
    }

    fun hasSendSmsPermission(): Boolean = container.connectivityMonitor.hasSendSmsPermission()
    fun hasReceiveSmsPermission(): Boolean = container.connectivityMonitor.hasReceiveSmsPermission()
    fun hasNotificationPermission(): Boolean = container.connectivityMonitor.hasNotificationPermission()

    fun refreshPermissions() {
        _hasSmsPermission.value = container.connectivityMonitor.hasSendSmsPermission()
        _hasReceiveSmsPermission.value = container.connectivityMonitor.hasReceiveSmsPermission()
        _hasNotificationPermission.value = container.connectivityMonitor.hasNotificationPermission()
    }

    fun refreshFcmToken(showConfirmation: Boolean = false) {
        container.fcmTokenManager.refreshToken { freshToken ->
            viewModelScope.launch {
                repo.onFcmTokenRefreshed(freshToken)
                if (showConfirmation) {
                    _statusBanner.value = "FCM registration token refreshed."
                }
            }
        }
    }

    fun notifyFcmTokenCopied() {
        _statusBanner.value = "FCM token copied to clipboard."
    }

    fun refreshConnectivityAndCloud() {
        refreshPermissions()
        container.connectivityMonitor.refresh()
        refreshFcmToken(showConfirmation = false)
        viewModelScope.launch {
            val state = repo.refreshCloudHealth(forceRefresh = true)
            if (state == CloudConnectionState.CONNECTED) {
                prefs.setLastSyncEpochMillis(System.currentTimeMillis())
            }
        }
    }

    // --- Authentication, Role Switching & RBAC ---

    fun requestSwitchRole(targetRole: UserRole) {
        val currentZone = _session.value?.campusZone ?: settings.value.lastSessionZone.ifBlank { "IIST Block A" }
        when (targetRole) {
            UserRole.ADMIN -> {
                if (_session.value?.role == UserRole.ADMIN && _isAdminVerified.value) return
                // Selecting Admin NEVER bypasses authorization
                _authError.value = null
                _pendingAdminAuth.value = PendingAdminAction("Verify Admin Access") {
                    loginDemoProfile(UserRole.ADMIN, currentZone, verified = true)
                }
            }
            UserRole.FACULTY -> {
                _isAdminVerified.value = false
                loginDemoProfile(UserRole.FACULTY, currentZone, verified = false)
            }
            UserRole.STUDENT -> {
                _isAdminVerified.value = false
                loginDemoProfile(UserRole.STUDENT, currentZone, verified = false)
            }
        }
    }

    fun requireAdminAuthorization(actionLabel: String, action: () -> Unit) {
        val sess = _session.value
        if (sess?.role == UserRole.ADMIN && _isAdminVerified.value) {
            action()
        } else if (sess?.role != UserRole.ADMIN) {
            _statusBanner.value = "Admin authorization required."
        } else {
            _authError.value = null
            _pendingAdminAuth.value = PendingAdminAction(actionLabel, action)
        }
    }

    fun configureAndAuthorizeDemoAdmin(pin: String) {
        viewModelScope.launch {
            _authLoading.value = true
            _authError.value = null
            val saved = withContext(Dispatchers.Default) {
                credentialStore.setDemoAdminPin(pin)
            }
            if (!saved) {
                _authError.value = "PIN must be 4 to 8 digits."
                _authLoading.value = false
                return@launch
            }
            _isDemoPinConfigured.value = true
            _isAdminVerified.value = true
            val pending = _pendingAdminAuth.value
            _pendingAdminAuth.value = null
            _authLoading.value = false
            if (pending != null) {
                pending.onAuthorized()
            } else {
                val zone = _session.value?.campusZone ?: "IIST Block A"
                loginDemoProfile(UserRole.ADMIN, zone, verified = true)
            }
        }
    }

    fun verifyAndAuthorizeDemoAdmin(pin: String) {
        viewModelScope.launch {
            _authLoading.value = true
            _authError.value = null
            val verified = withContext(Dispatchers.Default) {
                credentialStore.verifyDemoAdminPin(pin)
            }
            if (!verified) {
                _authError.value = "Incorrect Admin PIN."
                _authLoading.value = false
                return@launch
            }
            _isAdminVerified.value = true
            val pending = _pendingAdminAuth.value
            _pendingAdminAuth.value = null
            _authLoading.value = false
            if (pending != null) {
                pending.onAuthorized()
            } else {
                val zone = _session.value?.campusZone ?: "IIST Block A"
                loginDemoProfile(UserRole.ADMIN, zone, verified = true)
            }
        }
    }

    fun updateDemoAdminPin(newPin: String) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.Default) {
                credentialStore.setDemoAdminPin(newPin)
            }
            if (ok) {
                _isDemoPinConfigured.value = true
                _isAdminVerified.value = true
                _statusBanner.value = "Admin PIN updated."
            } else {
                _statusBanner.value = "PIN must be 4 to 8 numeric digits."
            }
        }
    }

    fun loginDemoProfile(role: UserRole, campusZone: String, verified: Boolean = false) {
        viewModelScope.launch {
            val (userId, name) = when (role) {
                UserRole.ADMIN -> "demo_admin_01" to "Campus Operator"
                UserRole.FACULTY -> "demo_faculty_01" to "Faculty Member"
                UserRole.STUDENT -> "demo_student_01" to "Student"
            }
            prefs.setPrototypeMode(true)
            prefs.saveSession(userId, name, role.name, campusZone, isDemo = true)
            repo.upsertCurrentUser(
                UserEntity(
                    userId = userId,
                    name = name,
                    role = role.name,
                    phoneNumber = "",
                    campusZone = campusZone,
                    fcmToken = prefs.getSnapshot().fcmToken,
                    authorizationStatus = "PROTOTYPE_DEMO_AUTHORIZED"
                )
            )
            _isAdminVerified.value = role == UserRole.ADMIN && verified
            _session.value = AuthSession(
                userId = userId,
                displayName = name,
                role = role,
                campusZone = campusZone,
                isDemoMode = true,
                isAuthenticated = true
            )
        }
    }

    fun updateUserCampusZone(zone: String) {
        val current = _session.value ?: return
        viewModelScope.launch {
            prefs.updateSessionZone(zone)
            _session.value = current.copy(campusZone = zone)
            val snap = prefs.getSnapshot()
            val token = container.fcmTokenManager.status.value.token.ifBlank { snap.fcmToken }
            if (snap.backendMode == BackendMode.LOCAL_PROTOTYPE && snap.localServerIp.isNotBlank()) {
                val code = credentialStore.getLocalPairingCode().orEmpty()
                if (code.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        repo.testAndRegisterLocalServer(
                            serverIp = snap.localServerIp,
                            serverPort = snap.localServerPort,
                            pairingCode = code,
                            userName = current.displayName,
                            campusZone = zone,
                            fcmToken = token,
                            isWsConnected = container.localWebSocketManager.isConnected.value
                        )
                    }
                    connectLocalWebSocketIfConfigured()
                }
            } else if (!current.isDemoMode && token.isNotBlank()) {
                repo.registerDeviceWithBackend(current.userId, token, current.role.name, zone)
            }
            _statusBanner.value = "Campus location updated to $zone."
        }
    }

    fun loginWithCognito(username: String, password: String) {
        viewModelScope.launch {
            _authLoading.value = true
            _authError.value = null
            val snap = prefs.getSnapshot()
            when (val res = cognitoAuth.signIn(snap.cognitoRegion, snap.cognitoClientId, username, password)) {
                is CognitoAuthResult.Success -> {
                    credentialStore.saveCognitoTokens(
                        idToken = res.idToken,
                        accessToken = res.accessToken,
                        role = res.role.name,
                        expiresAtEpochMillis = res.expiresAtMillis
                    )
                    prefs.setPrototypeMode(false)
                    prefs.saveSession(res.userId, res.displayName, res.role.name, res.campusZone, isDemo = false)
                    repo.upsertCurrentUser(
                        UserEntity(
                            userId = res.userId,
                            name = res.displayName,
                            role = res.role.name,
                            phoneNumber = "",
                            campusZone = res.campusZone,
                            fcmToken = snap.fcmToken,
                            authorizationStatus = "COGNITO_VERIFIED"
                        )
                    )
                    _isAdminVerified.value = res.role == UserRole.ADMIN
                    _session.value = AuthSession(
                        userId = res.userId,
                        displayName = res.displayName,
                        role = res.role,
                        campusZone = res.campusZone,
                        isDemoMode = false,
                        isAuthenticated = true
                    )
                    val pending = _pendingAdminAuth.value
                    _pendingAdminAuth.value = null
                    if (res.role == UserRole.ADMIN && pending != null) {
                        pending.onAuthorized()
                    }
                    container.awsClientManager.invalidateHealthCache()
                    val cloudState = repo.refreshCloudHealth(forceRefresh = true)
                    if (cloudState == CloudConnectionState.CONNECTED) {
                        prefs.setLastSyncEpochMillis(System.currentTimeMillis())
                    }
                    // Immediately register the live FCM token with AWS for this Cognito user
                    val existingToken = container.fcmTokenManager.status.value.token.ifBlank { snap.fcmToken }
                    if (existingToken.isNotBlank()) {
                        container.applicationScope.launch {
                            repo.registerDeviceWithBackend(
                                userId = res.userId,
                                fcmToken = existingToken,
                                role = res.role.name,
                                campusZone = res.campusZone
                            )
                        }
                    }
                    container.fcmTokenManager.refreshToken { freshToken ->
                        container.applicationScope.launch {
                            repo.registerDeviceWithBackend(
                                userId = res.userId,
                                fcmToken = freshToken,
                                role = res.role.name,
                                campusZone = res.campusZone
                            )
                        }
                    }
                }
                is CognitoAuthResult.Failure -> {
                    _authError.value = res.reason
                }
            }
            _authLoading.value = false
        }
    }

    fun logout() {
        viewModelScope.launch {
            // Deactivate this device's FCM token in AWS before wiping Cognito credentials
            repo.unregisterDeviceFromBackend()
            prefs.clearSession()
            credentialStore.clearAuthTokens()
            container.awsClientManager.invalidateHealthCache()
            _isAdminVerified.value = false
            _pendingAdminAuth.value = null
            _session.value = null
            _authError.value = null
            container.applicationScope.launch {
                repo.refreshCloudHealth(forceRefresh = true)
            }
        }
    }

    // --- Recipient Management ---

    fun saveRecipient(
        recipientId: String?,
        name: String,
        phone: String,
        role: String,
        campusZone: String,
        smsConsent: Boolean,
        activeStatus: Boolean = true,
        onError: (String) -> Unit = {},
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val result = repo.upsertRecipient(
                recipientId = recipientId,
                name = name,
                rawPhone = phone,
                role = role,
                campusZone = campusZone,
                smsConsent = smsConsent,
                activeStatus = activeStatus
            )
            result.onSuccess {
                _statusBanner.value = "Saved ${it.name}."
                onSuccess()
            }.onFailure { err ->
                onError(err.message ?: "Unable to save recipient.")
            }
        }
    }

    fun deleteRecipient(recipient: RecipientEntity) {
        viewModelScope.launch {
            repo.deleteRecipient(recipient)
            _statusBanner.value = "Removed ${recipient.name}."
        }
    }

    // --- Emergency Broadcast & Resolution (Admin Only) ---

    /**
     * Rapid 2-selection broadcast from the minimalist Admin Home Screen.
     * Automatically loads the administrator-approved local template for the selected
     * emergency type and location (no typing required).
     */
    fun triggerQuickEmergencyBroadcast(
        emergencyType: EmergencyType,
        location: String,
        onDispatched: (String) -> Unit = {}
    ) {
        val currentSession = _session.value
        if (currentSession?.role != UserRole.ADMIN) {
            _statusBanner.value = "Access Denied: Administrator authorization required."
            return
        }
        val execute: () -> Unit = {
            val lang = settings.value.languageCode
            val instructions = getTemplateText(emergencyType, listOf(location), lang)
            broadcastEmergencyInternal(
                emergencyType = emergencyType,
                severity = emergencyType.defaultSeverity,
                targetZones = listOf(location),
                instructions = instructions,
                forceSmsFallback = false,
                onDispatched = onDispatched
            )
        }
        if (!_isAdminVerified.value) {
            _authError.value = null
            _pendingAdminAuth.value = PendingAdminAction("Authorize Emergency Broadcast", execute)
        } else {
            execute()
        }
    }

    private fun broadcastEmergencyInternal(
        emergencyType: EmergencyType,
        severity: EmergencySeverity,
        targetZones: List<String>,
        instructions: String,
        forceSmsFallback: Boolean = false,
        manualTestChannel: ManualTestChannel? = null,
        onDispatched: (String) -> Unit = {}
    ) {
        val currentSession = _session.value ?: return
        if (!dispatchInFlight.compareAndSet(false, true)) {
            _statusBanner.value = "Alert dispatch already in progress."
            return
        }
        // Execute critical emergency dispatch on applicationScope so screen rotation
        // or backgrounding never cancels an in-flight alert or SIM SMS transmission.
        container.applicationScope.launch {
            _isBroadcasting.value = true
            try {
                when (
                    val result = repo.broadcastEmergency(
                        emergencyType = emergencyType,
                        severity = severity,
                        targetZones = targetZones,
                        instructions = instructions,
                        createdBy = currentSession.displayName,
                        forceSmsFallback = forceSmsFallback,
                        manualTestChannel = manualTestChannel
                    )
                ) {
                    is BroadcastExecutionResult.Dispatched -> {
                        _selectedMonitorEmergencyId.value = result.emergencyId
                        _lastBroadcastSuccessId.value = result.emergencyId
                        _statusBanner.value = result.summary
                        if (result.requiresManualSmsFallback) {
                            _manualSmsFallback.value = ManualSmsFallbackRequest(
                                emergencyId = result.emergencyId,
                                phoneNumbers = result.manualSmsPhones,
                                messageBody = result.manualSmsBody
                            )
                        }
                        if (settings.value.backendMode == BackendMode.LOCAL_PROTOTYPE) {
                            refreshLocalAlertSummaries()
                        }
                        withContext(Dispatchers.Main.immediate) {
                            onDispatched(result.emergencyId)
                        }
                    }
                    is BroadcastExecutionResult.Blocked -> {
                        _statusBanner.value = result.reason
                    }
                }
            } finally {
                _isBroadcasting.value = false
                dispatchInFlight.set(false)
            }
        }
    }

    fun triggerSmsFallbackForUnconfirmed(emergencyId: String) {
        requireAdminAuthorization("Authorize SMS Fallback") {
            container.applicationScope.launch {
                when (val res = repo.sendSmsFallbackForUnconfirmed(emergencyId)) {
                    is BroadcastExecutionResult.Dispatched -> {
                        _statusBanner.value = res.summary
                        if (res.requiresManualSmsFallback) {
                            _manualSmsFallback.value = ManualSmsFallbackRequest(
                                emergencyId = res.emergencyId,
                                phoneNumbers = res.manualSmsPhones,
                                messageBody = res.manualSmsBody
                            )
                        }
                    }
                    is BroadcastExecutionResult.Blocked -> _statusBanner.value = res.reason
                }
            }
        }
    }

    fun declareAllClear(emergencyId: String, sendSmsFallback: Boolean) {
        val currentSession = _session.value ?: return
        requireAdminAuthorization("Authorize All Clear") {
            container.applicationScope.launch {
                when (val res = repo.resolveEmergency(emergencyId, currentSession.displayName, sendSmsFallback)) {
                    is BroadcastExecutionResult.Dispatched -> _statusBanner.value = res.summary
                    is BroadcastExecutionResult.Blocked -> _statusBanner.value = res.reason
                }
            }
        }
    }

    // --- Student & Faculty Safety Acknowledgement ---

    fun markSafe(emergencyId: String) {
        val user = _session.value ?: return
        val cleanId = emergencyId.trim().uppercase()
        if (cleanId.isEmpty()) {
            _statusBanner.value = "Enter a valid Alert ID."
            return
        }
        viewModelScope.launch {
            val (ack, summary) = repo.acknowledgeSafe(cleanId, user.userId, user.displayName)
            if (summary != null) {
                _localAckSummaries.value = _localAckSummaries.value + (summary.incidentId to summary)
            }
            _statusBanner.value = if (ack.syncStatus == SyncStatus.SYNCED.name) {
                "Safety confirmed and synchronized."
            } else {
                "Safety recorded locally. Will sync when online."
            }
        }
    }

    fun sendSafeAckViaSms(emergencyId: String) {
        val user = _session.value ?: return
        val cleanId = emergencyId.trim().uppercase()
        if (cleanId.isEmpty()) return
        container.applicationScope.launch {
            val res = repo.sendStudentSafeAckViaSms(cleanId, user.userId, user.displayName)
            res.onSuccess { msg ->
                _statusBanner.value = msg
            }.onFailure { err ->
                _statusBanner.value = err.message ?: "Unable to send Safe SMS acknowledgement."
            }
        }
    }

    fun getSavedSmsAuthKey(): String = credentialStore.getSmsAuthKey().orEmpty()

    fun generateNewSmsAuthKey(): String = SentraSmsAuthenticator.generateSmsAuthKey()

    fun saveOfflineSmsConfiguration(
        authorizedAdminPhonesRaw: String,
        smsAuthKey: String,
        autoFallbackEnabled: Boolean,
        fallbackTimeoutSeconds: Int,
        studentSmsAckConsent: Boolean,
        preferredSmsSubscriptionId: Int
    ) {
        viewModelScope.launch {
            val rawTokens = authorizedAdminPhonesRaw
                .split(",", "\n", ";")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val normalizedPhones = mutableListOf<String>()
            for (token in rawTokens) {
                val normalized = PhoneNumberValidator.normalizeIndianPhone(token)
                if (normalized == null) {
                    _statusBanner.value = "Invalid Admin phone number: $token (use 10-digit Indian +91 format)."
                    return@launch
                }
                normalizedPhones.add(normalized)
            }
            prefs.setAuthorizedAdminPhones(normalizedPhones)
            credentialStore.saveSmsAuthKey(smsAuthKey.trim().uppercase())
            prefs.setAutoRecipientSmsFallbackEnabled(autoFallbackEnabled)
            prefs.setDeliveryThresholds(
                targetSeconds = settings.value.deliveryTargetSeconds,
                smsFallbackSeconds = fallbackTimeoutSeconds
            )
            prefs.setStudentSmsAckConsent(studentSmsAckConsent)
            prefs.setPreferredSmsSubscriptionId(preferredSmsSubscriptionId)
            _statusBanner.value = "Offline SMS security settings saved."
        }
    }

    // --- Settings, Appearance & Diagnostics ---

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { prefs.setThemeMode(mode) }
    }

    fun setSoundAndVibrationEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setSoundAndVibrationEnabled(enabled) }
    }

    fun setEmergencyAlarmEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setEmergencyAlarmEnabled(enabled) }
        if (!enabled) {
            container.alertSoundManager.stopActiveAlarm()
        }
    }

    fun setVibrationEnabled(enabled: Boolean) {
        viewModelScope.launch { prefs.setVibrationEnabled(enabled) }
        if (!enabled) {
            container.alertSoundManager.cancelVibration()
        }
    }

    fun muteActiveAlarm() {
        container.alertSoundManager.stopActiveAlarm()
    }

    fun testEmergencySound() {
        val msg = container.alertSoundManager.playTestEmergencySound(
            vibrationEnabled = settings.value.vibrationEnabled
        )
        _statusBanner.value = msg
    }

    fun stopTestEmergencySound() {
        container.alertSoundManager.stopTestSound()
    }

    fun consumeIncomingForegroundEmergency() {
        container.alertSoundManager.consumeIncomingForegroundEmergency()
    }

    fun setLanguage(code: String) {
        viewModelScope.launch { prefs.setLanguage(code) }
    }

    fun setPrototypeMode(enabled: Boolean) {
        viewModelScope.launch { prefs.setPrototypeMode(enabled) }
    }

    fun saveAwsConfig(baseUrl: String, region: String, clientId: String) {
        viewModelScope.launch {
            if (baseUrl.isNotBlank() && !container.awsClientManager.isValidHttpsBaseUrl(baseUrl)) {
                _statusBanner.value = "AWS API Gateway URL must start with https://"
                return@launch
            }
            prefs.setAwsConfiguration(baseUrl, region, clientId)
            val state = repo.refreshCloudHealth(forceRefresh = true)
            if (state == CloudConnectionState.CONNECTED) {
                prefs.setLastSyncEpochMillis(System.currentTimeMillis())
            }
            _statusBanner.value = "AWS configuration saved (${state.label})."
        }
    }

    fun updateCampusZones(zones: List<String>) {
        viewModelScope.launch {
            prefs.setCampusZones(zones)
            _statusBanner.value = "Campus locations updated."
        }
    }

    fun updateCustomCampusMapUri(uri: String) {
        viewModelScope.launch {
            prefs.setCustomCampusMapUri(uri)
            _statusBanner.value = if (uri.isBlank()) "Restored illustrative campus map." else "Campus map updated."
        }
    }

    fun sendDiagnosticTestSms(recipient: RecipientEntity) {
        requireAdminAuthorization("Authorize Diagnostic SMS") {
            container.applicationScope.launch {
                when (val res = repo.sendDiagnosticTestSms(recipient)) {
                    is SmsDispatchOutcome.Initiated ->
                        _statusBanner.value = "Test SMS initiated to ${recipient.name}."
                    is SmsDispatchOutcome.PermissionRequired ->
                        _statusBanner.value = res.message
                    is SmsDispatchOutcome.Unavailable ->
                        _statusBanner.value = res.reason
                }
            }
        }
    }

    fun triggerManualSyncNow() {
        viewModelScope.launch {
            val ok = repo.processPendingSyncQueue()
            val cloud = repo.refreshCloudHealth(forceRefresh = true)
            if (ok && cloud == CloudConnectionState.CONNECTED) {
                prefs.setLastSyncEpochMillis(System.currentTimeMillis())
            }
            _statusBanner.value = when {
                cloud == CloudConnectionState.NOT_CONFIGURED -> "Cloud Not Configured. Records stay queued locally."
                cloud == CloudConnectionState.AUTH_REQUIRED -> "Sign in with AWS Cognito to synchronize with AWS."
                ok -> "Synchronized with AWS."
                else -> "AWS unreachable. Records retained locally."
            }
        }
    }

    fun resetPrototypeData() {
        requireAdminAuthorization("Authorize Prototype Reset") {
            viewModelScope.launch {
                repo.resetPrototypeData()
                _selectedMonitorEmergencyId.value = null
                _statusBanner.value = "Local prototype data reset."
            }
        }
    }

    fun buildManualSmsIntent(phones: List<String>, body: String) =
        container.smsManager.buildManualSmsIntent(phones, body)

    fun getTemplateText(type: EmergencyType, zones: List<String>, language: String): String {
        val match = templates.value.firstOrNull {
            it.emergencyType == type.code && it.language == language
        } ?: templates.value.firstOrNull { it.emergencyType == type.code && it.language == "en" }
        val raw = match?.instructions
            ?: "${type.displayName} reported in {location}. Follow official campus evacuation instructions immediately."
        return EmergencyMessageComposer.formatTemplateInstructions(raw, zones)
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SentraViewModel(container) as T
            }
        }
    }
}
