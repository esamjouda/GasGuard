package com.example.gasguard

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import dagger.hilt.android.HiltAndroidApp

/**
 * GasGuardApp - Application class
 *
 * CRITICAL: Notification channels are created here because:
 * 1. Application.onCreate() runs BEFORE any other component
 * 2. When app is killed and receives background FCM, channels must already exist
 * 3. If channel doesn't exist, system notification will fail silently
 */
@HiltAndroidApp
class GasGuardApp : Application() {

    companion object {
        private const val TAG = "GasGuardApp"

        // Channel IDs - MUST match MyFirebaseMessagingService and Cloud Function!
        const val CHANNEL_CRITICAL = "gas_leak_critical_alerts"
        const val CHANNEL_GENERAL = "gas_guard_general"
        const val CHANNEL_SERVICE = "gas_guard_service"
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "GasGuardApp onCreate")

        // Create notification channels immediately on app start
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        // Only needed for Android 8.0 (API 26) and above
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)

            // 1. CRITICAL CHANNEL - For gas leak alerts
            // This channel ID MUST match what the Cloud Function sends!
            val criticalChannel = NotificationChannel(
                CHANNEL_CRITICAL,
                "Gas Leak Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Critical alerts for gas leak detection"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500)
                enableLights(true)
                lightColor = android.graphics.Color.RED
                setBypassDnd(true)  // Bypass Do Not Disturb
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC

                // Use alarm sound for maximum urgency
                val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                setSound(alarmSound, AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
            }

            // 2. GENERAL CHANNEL - For non-critical notifications
            val generalChannel = NotificationChannel(
                CHANNEL_GENERAL,
                "General Notifications",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "General app notifications"
            }

            // 3. SERVICE CHANNEL - For foreground service notification
            val serviceChannel = NotificationChannel(
                CHANNEL_SERVICE,
                "Background Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows when GasGuard is monitoring in the background"
                setShowBadge(false)
            }

            // Register all channels
            notificationManager.createNotificationChannel(criticalChannel)
            notificationManager.createNotificationChannel(generalChannel)
            notificationManager.createNotificationChannel(serviceChannel)

            Log.d(TAG, "✅ Notification channels created:")
            Log.d(TAG, "   - $CHANNEL_CRITICAL (IMPORTANCE_HIGH)")
            Log.d(TAG, "   - $CHANNEL_GENERAL (IMPORTANCE_DEFAULT)")
            Log.d(TAG, "   - $CHANNEL_SERVICE (IMPORTANCE_LOW)")
        }
    }
}