package com.example.gasguard.data.remote

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.gasguard.MainActivity
import com.example.gasguard.R
import com.example.gasguard.data.repository.GasRepository
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * MyFirebaseMessagingService - Fixed Version v3
 *
 * KEY FIXES:
 * 1. Handles HYBRID messages (notification + data)
 * 2. When app is in BACKGROUND: System shows notification automatically from 'notification' block
 * 3. When app is in FOREGROUND: onMessageReceived() is called, we show custom notification
 * 4. Creates notification channels on service creation
 * 5. Proper permission checks for Android 13+
 * 6. FIX: Tapping notification only opens app - does NOT auto-acknowledge!
 */

@AndroidEntryPoint
class MyFirebaseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "FCMService"
        const val CHANNEL_CRITICAL = "gas_leak_critical_alerts"
        const val CHANNEL_GENERAL = "gas_guard_general"
        const val NOTIFICATION_ID_LEAK = 1001
        private const val NOTIFICATION_ID_GENERAL = 1002
    }

    @Inject
    lateinit var repository: GasRepository

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "FCMService onCreate")
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)

            // Critical channel for gas leaks - MUST match channelId in cloud function!
            val criticalChannel = NotificationChannel(
                CHANNEL_CRITICAL,
                "Gas Leak Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Critical alerts for gas leaks"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500)
                enableLights(true)
                lightColor = android.graphics.Color.RED
                setBypassDnd(true)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC

                val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                setSound(alarmSound, AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
            }

            // General channel
            val generalChannel = NotificationChannel(
                CHANNEL_GENERAL,
                "General Notifications",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "General app notifications"
            }

            notificationManager.createNotificationChannel(criticalChannel)
            notificationManager.createNotificationChannel(generalChannel)
            Log.d(TAG, "Notification channels created")
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d(TAG, "New FCM token: ${token.take(20)}...")
        try {
            repository.onNewFcmToken(token)
        } catch (e: Exception) {
            Log.e(TAG, "Error updating FCM token", e)
        }
    }

    /**
     * Called when a message is received.
     *
     * IMPORTANT: This is called in different scenarios:
     *
     * 1. DATA-ONLY message: Always called (foreground & background)
     * 2. NOTIFICATION-ONLY message: Only called when app is in foreground
     * 3. HYBRID message (notification + data):
     *    - Foreground: Called with both notification and data
     *    - Background: NOT called - system shows notification automatically
     *
     * Since we now send HYBRID messages, this method is mainly for
     * when the app is in the FOREGROUND.
     */
    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        Log.d(TAG, "=== FCM MESSAGE RECEIVED ===")
        Log.d(TAG, "From: ${message.from}")
        Log.d(TAG, "Data: ${message.data}")
        Log.d(TAG, "Notification: ${message.notification?.title} - ${message.notification?.body}")

        // Wake the screen for critical alerts
        wakeScreen()

        val data = message.data
        val notification = message.notification

        // Determine if this is a critical alert
        val isCritical = data["isCritical"] == "true" ||
                data["status"] == "LEAK" ||
                notification?.title?.contains("LEAK", ignoreCase = true) == true

        if (isCritical) {
            // For foreground: Show our custom notification with full control
            // (System won't show the notification block when app is in foreground)
            showGasLeakNotification(
                title = notification?.title ?: data["title"] ?: "🚨 GAS LEAK DETECTED!",
                body = notification?.body ?: data["body"] ?: "Critical gas level detected! Tap to open app.",
                data = data
            )
        } else {
            showGeneralNotification(
                title = notification?.title ?: data["title"] ?: "GasGuard",
                body = notification?.body ?: data["body"] ?: "You have a new notification"
            )
        }
    }

    private fun wakeScreen() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager

            @Suppress("DEPRECATION")
            val wakeLock = powerManager.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                "GasGuard::AlertWakeLock"
            )

            wakeLock.acquire(10000)
            Log.d(TAG, "Screen wake lock acquired")
        } catch (e: Exception) {
            Log.e(TAG, "Error waking screen", e)
        }
    }

    private fun showGasLeakNotification(title: String, body: String, data: Map<String, String>) {
        Log.d(TAG, "Showing GAS LEAK notification (foreground)")

        // Check permission for Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                Log.e(TAG, "POST_NOTIFICATIONS permission not granted!")
                return
            }
        }

        val gasPpm = data["gasPpm"] ?: "Unknown"
        val deviceId = data["deviceId"] ?: ""
        val alertId = data["alertId"] ?: ""

        // FIX: Intent to ONLY open app - do NOT acknowledge automatically!
        // User must press the "I'M SAFE" button in the app to acknowledge
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            // Pass data for display purposes only, NOT for auto-acknowledgment
            putExtra("SHOW_LEAK_ALERT", true)  // Just indicates there's a leak to show
            putExtra("deviceId", deviceId)
            putExtra("alertId", alertId)
            putExtra("gasPpm", gasPpm)
            // REMOVED: putExtra("ACKNOWLEDGE_ALERT", true) - This was causing auto-ack!
        }

        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

        val notification = NotificationCompat.Builder(this, CHANNEL_CRITICAL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "$body\n\nGas Level: $gasPpm PPM\nDevice: $deviceId\n\nTap to open app and acknowledge."
            ))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(false)  // Don't auto-cancel - user must acknowledge in app
            .setContentIntent(pendingIntent)
            .setSound(alarmSound)
            .setVibrate(longArrayOf(0, 500, 200, 500, 200, 500))
            .setLights(android.graphics.Color.RED, 500, 500)
            .setFullScreenIntent(pendingIntent, true)
            .setOngoing(true)  // User must interact with it
            .build()

        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID_LEAK, notification)
            Log.d(TAG, "✅ Gas leak notification shown successfully")
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException showing notification", e)
        }
    }

    private fun showGeneralNotification(title: String, body: String) {
        Log.d(TAG, "Showing general notification")

        // Check permission for Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                Log.e(TAG, "POST_NOTIFICATIONS permission not granted!")
                return
            }
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        val pendingIntent = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_GENERAL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID_GENERAL, notification)
            Log.d(TAG, "General notification shown successfully")
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException showing notification", e)
        }
    }
}
