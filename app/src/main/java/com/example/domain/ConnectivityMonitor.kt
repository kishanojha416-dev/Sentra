package com.example.domain

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.Settings
import android.telephony.ServiceState
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Event-driven Android connectivity & cellular SIM monitor.
 * - Evaluates system IPC off the main thread (never blocks cold startup or UI frames).
 * - Deduplicates noisy NetworkCallback capability updates so Compose only recomposes on real changes.
 * - Accurately distinguishes Wi-Fi without internet (unvalidated captive portal/dead LAN) from live internet.
 */
class ConnectivityMonitor(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {
    private val connectivityManager: ConnectivityManager? by lazy {
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }
    private val telephonyManager: TelephonyManager? by lazy {
        context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    }
    private val subscriptionManager: SubscriptionManager? by lazy {
        context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
    }

    private val _snapshot = MutableStateFlow(ConnectivitySnapshot())
    val snapshot: StateFlow<ConnectivitySnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var lastCloudState: CloudConnectionState = CloudConnectionState.NOT_CONFIGURED

    private val callbackRegistered = AtomicBoolean(false)

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshAsync()
        override fun onLost(network: Network) = refreshAsync()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refreshAsync()
    }

    fun startMonitoring() {
        if (callbackRegistered.compareAndSet(false, true)) {
            try {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                connectivityManager?.registerNetworkCallback(request, networkCallback)
            } catch (_: Exception) {
                callbackRegistered.set(false)
            }
        }
        refreshAsync()
    }

    fun stopMonitoring() {
        if (callbackRegistered.compareAndSet(true, false)) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        }
    }

    fun updateCloudState(cloudState: CloudConnectionState) {
        lastCloudState = cloudState
        refreshAsync()
    }

    fun refresh() {
        refreshAsync()
    }

    private fun refreshAsync() {
        scope.launch(Dispatchers.IO) {
            val next = evaluateCurrentState(lastCloudState)
            val prev = _snapshot.value
            // Only emit when network, transport, SIM, cloud, or operating mode actually changes.
            if (!prev.hasSameNetworkState(next) || prev.checkedAtMillis == 0L) {
                _snapshot.value = next
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun evaluateCurrentState(cloudState: CloudConnectionState = lastCloudState): ConnectivitySnapshot {
        val cm = connectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasInternetCapability = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val isValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isCellData = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        val isEthernet = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true

        // Handle Wi-Fi connected without actual internet validation honestly
        val isInternetAvailable = hasInternetCapability && isValidated

        val transportLabel = when {
            isWifi && isValidated -> "Wi-Fi"
            isWifi && !isValidated -> "Wi-Fi (No Internet)"
            isCellData && isValidated -> "Mobile Data"
            isCellData -> "Mobile Data (Limited)"
            isEthernet && isValidated -> "Ethernet"
            else -> "Unavailable"
        }

        val simStatus = inspectSimAndCellular()

        val mode = when {
            isInternetAvailable && cloudState == CloudConnectionState.CONNECTED -> OperatingMode.ONLINE
            isInternetAvailable && !simStatus.cellularServiceAvailable -> OperatingMode.ONLINE
            isInternetAvailable && cloudState != CloudConnectionState.CONNECTED -> {
                if (simStatus.cellularServiceAvailable) OperatingMode.OFFLINE_CELLULAR_SMS else OperatingMode.ONLINE
            }
            simStatus.cellularServiceAvailable -> OperatingMode.OFFLINE_CELLULAR_SMS
            else -> OperatingMode.NO_NETWORK
        }

        return ConnectivitySnapshot(
            isInternetAvailable = isInternetAvailable,
            transportLabel = transportLabel,
            isWifiConnected = isWifi,
            isCellularDataConnected = isCellData,
            simStatus = simStatus,
            cloudState = cloudState,
            operatingMode = mode,
            checkedAtMillis = System.currentTimeMillis()
        )
    }

    @SuppressLint("MissingPermission")
    private fun inspectSimAndCellular(): SimStatus {
        val hasTelephony = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        val isAirplaneMode = Settings.Global.getInt(
            context.contentResolver,
            Settings.Global.AIRPLANE_MODE_ON,
            0
        ) != 0

        val tm = telephonyManager
        if (!hasTelephony || tm == null) {
            return SimStatus(
                hasTelephonyHardware = false,
                simReady = false,
                isAirplaneMode = isAirplaneMode,
                carrierName = "No Telephony Hardware",
                cellularServiceAvailable = false,
                cellularStatusLabel = "Unavailable (No SIM Hardware)"
            )
        }

        val simState = tm.simState
        val simReady = simState == TelephonyManager.SIM_STATE_READY
        val carrierName = tm.networkOperatorName.orEmpty().ifBlank {
            tm.simOperatorName.orEmpty().ifBlank { "Unknown Carrier" }
        }

        val defaultSmsSubId = SubscriptionManager.getDefaultSmsSubscriptionId()
        val hasPhoneStatePerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

        var activeSubCount = if (simReady) 1 else 0
        var resolvedSubId = defaultSmsSubId
        val subOptions = mutableListOf<SimSubscriptionOption>()
        val sm = subscriptionManager
        if (hasPhoneStatePerm && sm != null) {
            try {
                val activeSubs = sm.activeSubscriptionInfoList.orEmpty()
                activeSubCount = activeSubs.size
                activeSubs.forEach { info ->
                    val label = info.displayName?.toString()?.takeIf { it.isNotBlank() }
                        ?: info.carrierName?.toString()?.takeIf { it.isNotBlank() }
                        ?: "SIM ${info.simSlotIndex + 1}"
                    val carrier = info.carrierName?.toString()?.takeIf { it.isNotBlank() } ?: carrierName
                    subOptions.add(
                        SimSubscriptionOption(
                            subscriptionId = info.subscriptionId,
                            displayName = "SIM ${info.simSlotIndex + 1}: $label",
                            carrierName = carrier,
                            slotIndex = info.simSlotIndex
                        )
                    )
                }
                if (resolvedSubId == SubscriptionManager.INVALID_SUBSCRIPTION_ID && activeSubs.isNotEmpty()) {
                    resolvedSubId = activeSubs.first().subscriptionId
                }
            } catch (_: SecurityException) {
                // Fall back to TelephonyManager simReady check
            }
        }

        var inService: Boolean? = null
        if (hasPhoneStatePerm) {
            try {
                val serviceState = tm.serviceState
                if (serviceState != null) {
                    inService = serviceState.state == ServiceState.STATE_IN_SERVICE
                }
            } catch (_: SecurityException) {
                inService = null
            }
        }

        val cellularAvailable = when {
            isAirplaneMode -> false
            !simReady -> false
            inService != null -> inService
            else -> true
        }

        val statusLabel = when {
            isAirplaneMode -> "Unavailable (Airplane Mode)"
            !simReady -> "Unavailable (No Active SIM)"
            inService == true -> "Available ($carrierName)"
            inService == false -> "Unavailable (No Cellular Signal)"
            else -> "Available ($carrierName — SIM Ready)"
        }

        return SimStatus(
            hasTelephonyHardware = true,
            simReady = simReady,
            isAirplaneMode = isAirplaneMode,
            carrierName = carrierName,
            activeSmsSubscriptionId = resolvedSubId,
            simSlotCount = activeSubCount,
            availableSubscriptions = subOptions,
            cellularServiceAvailable = cellularAvailable,
            cellularStatusLabel = statusLabel
        )
    }

    fun hasSendSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasReceiveSmsPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
}
