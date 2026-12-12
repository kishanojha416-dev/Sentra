package com.example.domain

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.example.R
import com.example.data.local.SentraPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure, thread-safe bounded LRU tracker ensuring an emergency incident ID
 * can only trigger an audible alarm once across channels (FCM, WebSocket, history, reconnects).
 */
class AlarmDeduplicationTracker(private val maxEntries: Int = 100) {
    private val lock = Any()
    private val seenIds = LinkedHashSet<String>()

    fun hydrate(persistedIds: Collection<String>) {
        synchronized(lock) {
            for (raw in persistedIds) {
                val id = normalize(raw) ?: continue
                seenIds.add(id)
            }
            trimLocked()
        }
    }

    fun tryClaim(rawId: String): Boolean {
        val id = normalize(rawId) ?: return false
        synchronized(lock) {
            if (seenIds.contains(id)) return false
            seenIds.add(id)
            trimLocked()
            return true
        }
    }

    fun markSeen(rawId: String) {
        val id = normalize(rawId) ?: return
        synchronized(lock) {
            seenIds.add(id)
            trimLocked()
        }
    }

    fun hasSeen(rawId: String): Boolean {
        val id = normalize(rawId) ?: return false
        synchronized(lock) {
            return seenIds.contains(id)
        }
    }

    fun snapshot(): List<String> = synchronized(lock) { seenIds.toList() }

    private fun trimLocked() {
        while (seenIds.size > maxEntries) {
            val oldest = seenIds.iterator().next()
            seenIds.remove(oldest)
        }
    }

    private fun normalize(rawId: String): String? = rawId.trim().uppercase().takeIf { it.isNotEmpty() }
}

/**
 * Centralized, lightweight manager for SENTRA's offline emergency alarm audio,
 * All-Clear confirmation sound, emergency vibration pattern, and duplicate alarm prevention.
 *
 * Design guarantees:
 * - Never blocks the main thread (MediaPlayer setup runs on Dispatchers.IO).
 * - Never leaks MediaPlayer instances (strictly releases on completion, error, stop, or new playback).
 * - Never plays overlapping sounds or plays in-app audio simultaneously with system notification sound.
 * - Respects Android silent mode, Do Not Disturb, and user alarm/vibration preferences (never modifies system volume).
 * - Works completely offline using bundled APK raw WAV resources.
 */
class EmergencyAlertSoundManager(
    private val context: Context,
    private val preferences: SentraPreferences,
    private val scope: CoroutineScope
) {
    private val dedupeTracker = AlarmDeduplicationTracker(maxEntries = 100)
    private val isHydrated = AtomicBoolean(false)
    private val appInForeground = AtomicBoolean(false)
    private val playerLock = Any()

    private var activePlayer: MediaPlayer? = null

    private val _isAlarmPlaying = MutableStateFlow(false)
    val isAlarmPlaying: StateFlow<Boolean> = _isAlarmPlaying.asStateFlow()

    private val _activeAlarmEmergencyId = MutableStateFlow<String?>(null)
    val activeAlarmEmergencyId: StateFlow<String?> = _activeAlarmEmergencyId.asStateFlow()

    private val _isTestSoundPlaying = MutableStateFlow(false)
    val isTestSoundPlaying: StateFlow<Boolean> = _isTestSoundPlaying.asStateFlow()

    private val _incomingForegroundEmergencyId = MutableStateFlow<String?>(null)
    val incomingForegroundEmergencyId: StateFlow<String?> = _incomingForegroundEmergencyId.asStateFlow()

    suspend fun ensureHydrated() {
        if (isHydrated.compareAndSet(false, true)) {
            runCatching {
                dedupeTracker.hydrate(preferences.getAlertedEmergencyIdsSnapshot())
            }
        }
    }

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground.set(inForeground)
    }

    fun isAppInForeground(): Boolean = appInForeground.get()

    fun consumeIncomingForegroundEmergency() {
        _incomingForegroundEmergencyId.value = null
    }

    /**
     * Atomically claims an emergency ID for alerting and persists it so duplicate
     * FCM + WebSocket deliveries, rotations, reconnects, or history loads never replay the alarm.
     */
    suspend fun tryClaimEmergencyAlert(emergencyId: String): Boolean {
        ensureHydrated()
        val claimed = dedupeTracker.tryClaim(emergencyId)
        if (claimed) {
            persistDedupeSnapshotAsync()
        }
        return claimed
    }

    /**
     * Atomically claims an ALL_CLEAR sound event for a given emergency ID so duplicate
     * FCM + WebSocket All-Clear deliveries only chime once.
     */
    suspend fun tryClaimAllClearAlert(emergencyId: String): Boolean {
        ensureHydrated()
        val key = "ALLCLEAR_${emergencyId.trim().uppercase()}"
        val claimed = dedupeTracker.tryClaim(key)
        if (claimed) {
            persistDedupeSnapshotAsync()
        }
        return claimed
    }

    /**
     * Marks an incident as already known/handled (e.g., created locally by Admin,
     * loaded from alert history, or opened from an already-sounded background OS notification)
     * without playing an alarm.
     */
    fun markEmergencyAlreadyHandled(emergencyId: String) {
        if (emergencyId.isBlank()) return
        dedupeTracker.markSeen(emergencyId)
        persistDedupeSnapshotAsync()
    }

    private fun persistDedupeSnapshotAsync() {
        val snap = dedupeTracker.snapshot()
        scope.launch(Dispatchers.IO) {
            runCatching { preferences.saveAlertedEmergencyIds(snap) }
        }
    }

    /**
     * Triggers foreground emergency alarm playback and vibration when the app is open,
     * respecting Android OS silent/DND state and user alarm/vibration preferences.
     */
    fun triggerForegroundEmergencyAlarm(
        emergencyId: String,
        alarmEnabled: Boolean,
        vibrationEnabled: Boolean
    ) {
        _incomingForegroundEmergencyId.value = emergencyId

        if (!alarmEnabled && !vibrationEnabled) return

        val policy = evaluateSystemAudioPolicy()
        if (policy.dndSuppressesAlert) {
            // Strictly respect Do Not Disturb without bypassing OS restrictions
            return
        }

        if (alarmEnabled && policy.canPlayAudibleSound) {
            startRawAudioAsync(
                rawResId = R.raw.sentra_emergency_alarm,
                usage = AudioAttributes.USAGE_ALARM,
                emergencyId = emergencyId,
                isTest = false
            )
        }

        if (vibrationEnabled && policy.canVibrate) {
            triggerEmergencyVibration()
        }
    }

    /**
     * Stops any currently active emergency alarm and plays the short, calm All Clear chime
     * when the app is open and system/user preferences permit sound.
     */
    fun handleForegroundAllClear(
        emergencyId: String,
        alarmEnabled: Boolean
    ) {
        stopActiveAlarm()
        if (!alarmEnabled) return
        val policy = evaluateSystemAudioPolicy()
        if (policy.dndSuppressesAlert || !policy.canPlayAudibleSound) return

        startRawAudioAsync(
            rawResId = R.raw.sentra_all_clear,
            usage = AudioAttributes.USAGE_NOTIFICATION,
            emergencyId = null,
            isTest = false
        )
    }

    /**
     * Plays the bundled emergency alarm locally for Settings verification without
     * broadcasting any emergency alert. Respects OS volume & silent mode.
     */
    fun playTestEmergencySound(vibrationEnabled: Boolean): String {
        val policy = evaluateSystemAudioPolicy()
        if (policy.dndSuppressesAlert) {
            return "Do Not Disturb is active. Audio test respected OS restrictions."
        }
        if (!policy.canPlayAudibleSound && !policy.canVibrate) {
            return "Device is in Silent Mode. Unmute to hear the alarm sound."
        }
        if (policy.canPlayAudibleSound) {
            startRawAudioAsync(
                rawResId = R.raw.sentra_emergency_alarm,
                usage = AudioAttributes.USAGE_ALARM,
                emergencyId = null,
                isTest = true
            )
        }
        if (vibrationEnabled && policy.canVibrate) {
            triggerEmergencyVibration()
        }
        return if (policy.canPlayAudibleSound) {
            "Playing SENTRA emergency alarm preview."
        } else {
            "Device is in Vibrate mode — running emergency vibration preview."
        }
    }

    /**
     * Stops active in-app emergency alarm audio & vibration without dismissing or removing the alert.
     */
    fun stopActiveAlarm() {
        releasePlayerInternal()
        cancelVibration()
        _isAlarmPlaying.value = false
        _activeAlarmEmergencyId.value = null
        _isTestSoundPlaying.value = false
    }

    fun stopTestSound() {
        if (_isTestSoundPlaying.value) {
            stopActiveAlarm()
        }
    }

    private fun startRawAudioAsync(
        rawResId: Int,
        usage: Int,
        emergencyId: String?,
        isTest: Boolean
    ) {
        scope.launch(Dispatchers.IO) {
            synchronized(playerLock) {
                releasePlayerLocked()
                try {
                    val afd = context.resources.openRawResourceFd(rawResId) ?: return@synchronized
                    val player = MediaPlayer()
                    try {
                        player.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(usage)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                        afd.close()

                        player.isLooping = false
                        player.setOnCompletionListener { completed ->
                            synchronized(playerLock) {
                                if (activePlayer === completed) {
                                    releasePlayerLocked()
                                    _isAlarmPlaying.value = false
                                    _activeAlarmEmergencyId.value = null
                                    _isTestSoundPlaying.value = false
                                } else {
                                    runCatching { completed.release() }
                                }
                            }
                        }
                        player.setOnErrorListener { failed, _, _ ->
                            synchronized(playerLock) {
                                if (activePlayer === failed) {
                                    releasePlayerLocked()
                                    _isAlarmPlaying.value = false
                                    _activeAlarmEmergencyId.value = null
                                    _isTestSoundPlaying.value = false
                                } else {
                                    runCatching { failed.release() }
                                }
                            }
                            true
                        }
                        player.prepare()
                        player.start()
                        activePlayer = player
                        if (isTest) {
                            _isTestSoundPlaying.value = true
                            _isAlarmPlaying.value = false
                            _activeAlarmEmergencyId.value = null
                        } else if (emergencyId != null) {
                            _isAlarmPlaying.value = true
                            _activeAlarmEmergencyId.value = emergencyId
                            _isTestSoundPlaying.value = false
                        }
                    } catch (e: Exception) {
                        runCatching { afd.close() }
                        runCatching { player.release() }
                        Log.w(TAG, "Failed to play alert audio resource", e)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to open alert audio resource", e)
                }
            }
        }
    }

    private fun releasePlayerInternal() {
        synchronized(playerLock) {
            releasePlayerLocked()
        }
    }

    private fun releasePlayerLocked() {
        val current = activePlayer ?: return
        activePlayer = null
        runCatching {
            if (current.isPlaying) {
                current.stop()
            }
        }
        runCatching { current.reset() }
        runCatching { current.release() }
    }

    fun triggerEmergencyVibration() {
        runCatching {
            val vibrator = getSystemVibrator() ?: return
            if (!vibrator.hasVibrator()) return
            val effect = VibrationEffect.createWaveform(EMERGENCY_VIBRATION_PATTERN, -1)
            vibrator.vibrate(effect)
        }
    }

    fun cancelVibration() {
        runCatching {
            getSystemVibrator()?.cancel()
        }
    }

    private fun getSystemVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private data class AudioPolicyDecision(
        val canPlayAudibleSound: Boolean,
        val canVibrate: Boolean,
        val dndSuppressesAlert: Boolean
    )

    private fun evaluateSystemAudioPolicy(): AudioPolicyDecision {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

        val ringerMode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        val interruptionFilter = notificationManager?.currentInterruptionFilter
            ?: NotificationManager.INTERRUPTION_FILTER_ALL

        val dndSuppresses = interruptionFilter == NotificationManager.INTERRUPTION_FILTER_NONE ||
            interruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY

        val canPlayAudible = !dndSuppresses && ringerMode == AudioManager.RINGER_MODE_NORMAL
        val canVibrate = !dndSuppresses && ringerMode != AudioManager.RINGER_MODE_SILENT

        return AudioPolicyDecision(
            canPlayAudibleSound = canPlayAudible,
            canVibrate = canVibrate,
            dndSuppressesAlert = dndSuppresses
        )
    }

    companion object {
        private const val TAG = "SentraAlertSoundMgr"

        /**
         * Distinctive SENTRA emergency vibration cadence (milliseconds):
         * 0, 500, 200, 500, 200, 800, 500, 500, 200, 500, 200, 800
         */
        val EMERGENCY_VIBRATION_PATTERN = longArrayOf(
            0, 500, 200, 500, 200, 800, 500, 500, 200, 500, 200, 800
        )
    }
}
