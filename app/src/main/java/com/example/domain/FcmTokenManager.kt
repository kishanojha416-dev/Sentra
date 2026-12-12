package com.example.domain

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Immutable
data class FcmStatusSnapshot(
    val isFirebaseConfigured: Boolean = false,
    val projectId: String = "",
    val token: String = "",
    val isFetching: Boolean = false,
    val errorMessage: String? = null,
    val lastUpdatedEpochMillis: Long? = null
)

/**
 * Manages live Firebase Cloud Messaging (FCM) initialization checks,
 * real registration token generation, and campus topic subscription.
 * Never fabricates or simulates tokens.
 */
class FcmTokenManager(private val context: Context) {

    private val _status = MutableStateFlow(FcmStatusSnapshot())
    val status: StateFlow<FcmStatusSnapshot> = _status.asStateFlow()

    fun seedCachedToken(cachedToken: String) {
        if (cachedToken.isNotBlank() && _status.value.token.isBlank()) {
            _status.value = _status.value.copy(token = cachedToken)
        }
    }

    fun onTokenReceivedFromService(token: String) {
        val projectId = resolveFirebaseProjectId()
        _status.value = _status.value.copy(
            isFirebaseConfigured = projectId.isNotBlank(),
            projectId = projectId,
            token = token,
            isFetching = false,
            errorMessage = null,
            lastUpdatedEpochMillis = System.currentTimeMillis()
        )
    }

    fun refreshToken(onTokenReady: (String) -> Unit = {}) {
        val app = ensureFirebaseApp()
        if (app == null) {
            _status.value = _status.value.copy(
                isFirebaseConfigured = false,
                projectId = "",
                isFetching = false,
                errorMessage = "Firebase app is not initialized. Verify google-services.json."
            )
            return
        }

        val projectId = app.options.projectId.orEmpty()
        _status.value = _status.value.copy(
            isFirebaseConfigured = true,
            projectId = projectId,
            isFetching = true,
            errorMessage = null
        )

        runCatching {
            val messaging = FirebaseMessaging.getInstance()
            messaging.isAutoInitEnabled = true
            messaging.token.addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val token = task.result.orEmpty()
                    if (token.isNotBlank()) {
                        Log.i(TAG, "FCM registration token retrieved for project $projectId")
                        _status.value = _status.value.copy(
                            isFirebaseConfigured = true,
                            projectId = projectId,
                            token = token,
                            isFetching = false,
                            errorMessage = null,
                            lastUpdatedEpochMillis = System.currentTimeMillis()
                        )
                        onTokenReady(token)
                        // Subscribe to default campus broadcast topic for Firebase Console topic sends
                        runCatching { messaging.subscribeToTopic(DEFAULT_CAMPUS_TOPIC) }
                    } else {
                        _status.value = _status.value.copy(
                            isFetching = false,
                            errorMessage = "FCM returned an empty token. Retry when network is available."
                        )
                    }
                } else {
                    val msg = task.exception?.localizedMessage ?: "Unable to retrieve FCM token."
                    Log.w(TAG, "FCM token retrieval failed: $msg")
                    _status.value = _status.value.copy(
                        isFetching = false,
                        errorMessage = msg
                    )
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "FirebaseMessaging unavailable: ${err.localizedMessage}")
            _status.value = _status.value.copy(
                isFetching = false,
                errorMessage = err.localizedMessage ?: "Firebase Messaging unavailable on this device."
            )
        }
    }

    private fun ensureFirebaseApp(): FirebaseApp? {
        return runCatching {
            FirebaseApp.getApps(context).firstOrNull() ?: FirebaseApp.initializeApp(context)
        }.getOrNull()
    }

    private fun resolveFirebaseProjectId(): String {
        return ensureFirebaseApp()?.options?.projectId.orEmpty()
    }

    companion object {
        private const val TAG = "FcmTokenManager"
        const val DEFAULT_CAMPUS_TOPIC = "sentra_campus_all"
    }
}
