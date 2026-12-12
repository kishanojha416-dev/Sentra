package com.example

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle
import android.os.StrictMode
import com.example.data.local.SecureCredentialStore
import com.example.data.local.SentraDatabase
import com.example.data.local.SentraPreferences
import com.example.data.remote.AwsClientManager
import com.example.data.remote.CognitoAuthService
import com.example.data.remote.LocalBackendClient
import com.example.data.remote.LocalWebSocketManager
import com.example.data.repository.SentraRepository
import com.example.domain.ConnectivityMonitor
import com.example.domain.EmergencyAlertSoundManager
import com.example.domain.FcmTokenManager
import com.example.domain.SentraNotificationHelper
import com.example.domain.SentraSmsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lazy, memory-efficient service locator for SENTRA.
 * Defers Room, OkHttp, Moshi, Keystore, and Telephony initialization off the cold-start critical path
 * and shares a single OkHttpClient connection pool across AWS API Gateway and Cognito.
 */
class AppContainer(private val application: Application) {

    /**
     * Durable process-scoped coroutine scope for critical emergency alert dispatch and
     * delivery persistence so navigating away or Activity recreation never cancels an active alert.
     */
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val sharedOkHttpClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val database: SentraDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SentraDatabase.create(application)
    }

    val preferences: SentraPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SentraPreferences(application)
    }

    val credentialStore: SecureCredentialStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SecureCredentialStore(application)
    }

    val connectivityMonitor: ConnectivityMonitor by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ConnectivityMonitor(application, applicationScope)
    }

    val fcmTokenManager: FcmTokenManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FcmTokenManager(application)
    }

    val awsClientManager: AwsClientManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AwsClientManager(credentialStore, sharedOkHttpClient)
    }

    val cognitoAuthService: CognitoAuthService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CognitoAuthService(sharedOkHttpClient)
    }

    val localBackendClient: LocalBackendClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LocalBackendClient(sharedOkHttpClient)
    }

    val localWebSocketManager: LocalWebSocketManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        LocalWebSocketManager(sharedOkHttpClient, applicationScope)
    }

    val smsManager: SentraSmsManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SentraSmsManager(
            context = application,
            deliveryLogDao = database.deliveryLogDao(),
            preferences = preferences,
            connectivityMonitor = connectivityMonitor,
            scope = applicationScope
        )
    }

    val alertSoundManager: EmergencyAlertSoundManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        EmergencyAlertSoundManager(
            context = application,
            preferences = preferences,
            scope = applicationScope
        )
    }

    val repository: SentraRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SentraRepository(
            context = application,
            database = database,
            preferences = preferences,
            credentialStore = credentialStore,
            connectivityMonitor = connectivityMonitor,
            smsManager = smsManager,
            awsClientManager = awsClientManager,
            localBackendClient = localBackendClient,
            alertSoundManager = alertSoundManager,
            applicationScope = applicationScope
        )
    }

    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            runCatching { sharedOkHttpClient.connectionPool.evictAll() }
            runCatching { smsManager.pruneCompletedTrackers() }
        }
    }
}

class SentraApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val startedActivityCount = AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            configureDebugStrictMode()
        }

        container = AppContainer(this)

        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) {
                    val count = startedActivityCount.incrementAndGet()
                    container.alertSoundManager.setAppInForeground(count > 0)
                }

                override fun onActivityResumed(activity: Activity) {
                    container.alertSoundManager.setAppInForeground(true)
                }

                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) {
                    val count = startedActivityCount.decrementAndGet().coerceAtLeast(0)
                    startedActivityCount.set(count)
                    container.alertSoundManager.setAppInForeground(count > 0)
                }

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            }
        )

        // Defer non-UI-blocking initialization (channels, alarm dedupe hydration, connectivity, seeding, FCM token)
        // to Dispatchers.IO so Application.onCreate returns immediately for fast cold startup.
        container.applicationScope.launch {
            SentraNotificationHelper.ensureChannel(this@SentraApplication)
            container.alertSoundManager.ensureHydrated()
            container.connectivityMonitor.startMonitoring()
            container.repository.ensureSeeded()
            val cachedToken = container.preferences.getSnapshot().fcmToken
            container.fcmTokenManager.seedCachedToken(cachedToken)
            container.fcmTokenManager.refreshToken { freshToken ->
                container.applicationScope.launch {
                    container.repository.onFcmTokenRefreshed(freshToken)
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::container.isInitialized) {
            container.onTrimMemory(level)
        }
    }

    private fun configureDebugStrictMode() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectNetwork()
                .detectCustomSlowCalls()
                .penaltyLog()
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectActivityLeaks()
                .detectLeakedRegistrationObjects()
                .penaltyLog()
                .build()
        )
    }
}
