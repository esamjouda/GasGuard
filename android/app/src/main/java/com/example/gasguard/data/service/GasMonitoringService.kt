package com.example.gasguard.data.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.gasguard.GasGuardApp
import com.example.gasguard.R
import com.example.gasguard.data.ble.GasBleManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * GasMonitoringService - Background service for BLE monitoring
 *
 * FIX: Changed notification ID to avoid conflict with leak notifications
 */
@AndroidEntryPoint
class GasMonitoringService : Service() {

    companion object {
        private const val TAG = "GasMonitoringService"
        // IMPORTANT: Different ID from leak notification (1001)
        private const val SERVICE_NOTIFICATION_ID = 9001
    }

    @Inject lateinit var bleManager: GasBleManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundServiceSafely()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    private fun startForegroundServiceSafely() {
        try {
            // Use channel from GasGuardApp (already created in Application.onCreate())
            val channelId = GasGuardApp.CHANNEL_SERVICE

            // Create channel as backup (in case app class hasn't run yet)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val notificationManager = getSystemService(NotificationManager::class.java)
                if (notificationManager?.getNotificationChannel(channelId) == null) {
                    val channel = NotificationChannel(
                        channelId,
                        "Background Service",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Shows when GasGuard is monitoring"
                        setShowBadge(false)
                    }
                    notificationManager?.createNotificationChannel(channel)
                }
            }

            val notification: Notification = NotificationCompat.Builder(this, channelId)
                .setContentTitle("GasGuard Active")
                .setContentText("Monitoring gas levels in background...")
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()

            // Safe start for Android 14+
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    startForeground(
                        SERVICE_NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    )
                    Log.d(TAG, "Foreground service started with CONNECTED_DEVICE type")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start with type, trying generic", e)
                    startForeground(SERVICE_NOTIFICATION_ID, notification)
                }
            } else {
                startForeground(SERVICE_NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "CRITICAL: Could not start foreground service", e)
            stopSelf()
        }
    }
}