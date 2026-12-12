package com.example.domain

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R

object SentraNotificationHelper {

    const val CHANNEL_ID = "sentra_emergency_alerts_v2"
    const val VIBRATE_ONLY_CHANNEL_ID = "sentra_emergency_vibrate_v2"
    const val ALL_CLEAR_CHANNEL_ID = "sentra_all_clear_alerts_v2"
    const val SILENT_CHANNEL_ID = "sentra_emergency_silent_v2"
    const val EXTRA_EMERGENCY_ID = "sentra_extra_emergency_id"

    private const val LEGACY_CHANNEL_ID = "sentra_emergency_alerts"
    private const val LEGACY_SILENT_CHANNEL_ID = "sentra_emergency_silent"

    val EMERGENCY_VIBRATION_PATTERN: LongArray
        get() = EmergencyAlertSoundManager.EMERGENCY_VIBRATION_PATTERN

    private val ALL_CLEAR_VIBRATION_PATTERN = longArrayOf(0, 200)

    fun buildRawSoundUri(context: Context, rawResId: Int): Uri {
        return Uri.Builder()
            .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(context.packageName)
            .appendPath(rawResId.toString())
            .build()
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Remove legacy v1 channels so background FCM notifications fall back cleanly to sentra_emergency_alerts_v2
        runCatching {
            if (manager.getNotificationChannel(LEGACY_CHANNEL_ID) != null) {
                manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            }
            if (manager.getNotificationChannel(LEGACY_SILENT_CHANNEL_ID) != null) {
                manager.deleteNotificationChannel(LEGACY_SILENT_CHANNEL_ID)
            }
        }

        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val alarmSoundUri = buildRawSoundUri(context, R.raw.sentra_emergency_alarm)
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
                enableLights(true)
                lightColor = Color.RED
                enableVibration(true)
                vibrationPattern = EMERGENCY_VIBRATION_PATTERN
                setSound(alarmSoundUri, audioAttributes)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }

        if (manager.getNotificationChannel(VIBRATE_ONLY_CHANNEL_ID) == null) {
            val vibrateChannel = NotificationChannel(
                VIBRATE_ONLY_CHANNEL_ID,
                "SENTRA Emergency Alerts (Vibrate Only)",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "High-priority emergency alerts with vibration only when alarm audio is turned off in SENTRA settings."
                enableLights(true)
                lightColor = Color.RED
                enableVibration(true)
                vibrationPattern = EMERGENCY_VIBRATION_PATTERN
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(vibrateChannel)
        }

        if (manager.getNotificationChannel(ALL_CLEAR_CHANNEL_ID) == null) {
            val allClearSoundUri = buildRawSoundUri(context, R.raw.sentra_all_clear)
            val allClearAudio = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val allClearChannel = NotificationChannel(
                ALL_CLEAR_CHANNEL_ID,
                "SENTRA All Clear Updates",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Short confirmation alerts when an active campus emergency is declared All Clear."
                enableLights(true)
                lightColor = Color.GREEN
                enableVibration(true)
                vibrationPattern = ALL_CLEAR_VIBRATION_PATTERN
                setSound(allClearSoundUri, allClearAudio)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(allClearChannel)
        }

        if (manager.getNotificationChannel(SILENT_CHANNEL_ID) == null) {
            val silentChannel = NotificationChannel(
                SILENT_CHANNEL_ID,
                "SENTRA Visual Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Visual campus alerts used when alarm audio is handled in-app or muted in SENTRA settings."
                enableLights(true)
                lightColor = Color.RED
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(silentChannel)
        }
    }

    fun showEmergencyNotification(
        context: Context,
        emergencyId: String,
        title: String,
        body: String,
        isAllClear: Boolean,
        alarmEnabled: Boolean = true,
        vibrationEnabled: Boolean = true,
        suppressSystemSoundAndVibration: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        ensureChannel(context)

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_EMERGENCY_ID, emergencyId)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            emergencyId.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val channelId = when {
            suppressSystemSoundAndVibration -> SILENT_CHANNEL_ID
            isAllClear && alarmEnabled -> ALL_CLEAR_CHANNEL_ID
            isAllClear -> SILENT_CHANNEL_ID
            alarmEnabled -> CHANNEL_ID
            vibrationEnabled -> VIBRATE_ONLY_CHANNEL_ID
            else -> SILENT_CHANNEL_ID
        }

        val accentColor = ContextCompat.getColor(context, R.color.sentra_emergency_red)

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_sentra_notification)
            .setColor(accentColor)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (isAllClear) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (suppressSystemSoundAndVibration || channelId == SILENT_CHANNEL_ID) {
            builder.setSilent(true)
        } else if (!isAllClear && vibrationEnabled) {
            builder.setVibrate(EMERGENCY_VIBRATION_PATTERN)
        }

        val notificationId = if (isAllClear) {
            ("allclear_$emergencyId").hashCode()
        } else {
            emergencyId.hashCode()
        }
        NotificationManagerCompat.from(context).notify(notificationId, builder.build())
    }

    /**
     * Opens Android system notification channel settings for SENTRA Emergency Alerts,
     * allowing users to inspect or adjust sound, vibration, and lock-screen preferences directly.
     */
    fun openNotificationChannelSettings(context: Context) {
        ensureChannel(context)
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val fallbackIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(channelIntent) }
            .onFailure { runCatching { context.startActivity(fallbackIntent) } }
    }
}
