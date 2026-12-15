package com.example.gasguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.example.gasguard.data.local.datastore.AppPreferences
import com.example.gasguard.data.repository.GasRepository
import com.example.gasguard.data.service.GasMonitoringService
import com.example.gasguard.ui.navigation.GasNavGraph
import com.example.gasguard.ui.navigation.Screen
import com.example.gasguard.ui.theme.GasGuardTheme
import com.google.firebase.messaging.FirebaseMessaging
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * MainActivity - Fixed Version
 *
 * KEY FIX: Tapping notification ONLY opens the app.
 * User must press "I'M SAFE" button to acknowledge the alarm.
 * This prevents accidental acknowledgment from just opening the app.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val TAG = "MainActivity"

    @Inject lateinit var appPreferences: AppPreferences
    @Inject lateinit var repository: GasRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Handle intent from notification tap (just log, don't acknowledge)
        intent?.let { handleIntent(it) }

        setContent {
            GasGuardTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    RequestAllPermissions(
                        onAllGranted = {
                            LaunchedEffect(Unit) {
                                initializeFCM()
                                startMonitoringService()
                            }
                            MainAppContent(appPreferences)
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Retry FCM token upload if it failed earlier
        lifecycleScope.launch {
            try {
                repository.retryPendingFcmToken()
            } catch (e: Exception) {
                Log.e(TAG, "Error retrying FCM token", e)
            }
        }
    }

    private fun initializeFCM() {
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val token = task.result
                    Log.d(TAG, "FCM Token: ${token?.take(10)}...")
                    if (token != null) {
                        repository.onNewFcmToken(token)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "FCM init error (ignoring)", e)
        }
    }

    private fun startMonitoringService() {
        try {
            val intent = Intent(this, GasMonitoringService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start monitoring service", e)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent) // Update the stored intent
        handleIntent(intent)
    }

    /**
     * Handle intent from notification tap.
     *
     * FIX: We NO LONGER auto-acknowledge when user taps the notification!
     * The user must press the "I'M SAFE" button in the app to acknowledge.
     *
     * This function now only logs that the user opened the app from a notification.
     * The app will show the LEAK state and the acknowledge button automatically
     * because it observes the cloud status.
     */
    private fun handleIntent(intent: Intent) {
        try {
            Log.d(TAG, "handleIntent called")
            Log.d(TAG, "Intent action: ${intent.action}")
            Log.d(TAG, "Intent extras: ${intent.extras?.keySet()?.joinToString()}")

            // Check if this is from a leak notification
            val showLeakAlert = intent.getBooleanExtra("SHOW_LEAK_ALERT", false)
            val deviceId = intent.getStringExtra("deviceId")
            val alertId = intent.getStringExtra("alertId")
            val gasPpm = intent.getStringExtra("gasPpm")

            if (showLeakAlert) {
                Log.d(TAG, "🚨 User opened app from leak notification")
                Log.d(TAG, "   deviceId=$deviceId, alertId=$alertId, gasPpm=$gasPpm")
                Log.d(TAG, "   Waiting for user to press 'I'M SAFE' button to acknowledge")
                // Do NOT acknowledge automatically!
                // The HomeScreen will show the LEAK state and the button
                // User must manually press the button to acknowledge
            }

            // Clear the intent extras to prevent re-processing
            intent.replaceExtras(Bundle())

        } catch (e: Exception) {
            Log.e(TAG, "Error handling intent", e)
        }
    }

    /**
     * Cancel the leak notification from the notification tray.
     * This should be called when user successfully acknowledges the alert.
     */
    fun cancelLeakNotification() {
        try {
            val notificationManager = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
            notificationManager.cancel(1001) // NOTIFICATION_ID_LEAK from MyFirebaseMessagingService
            Log.d(TAG, "Leak notification cancelled")
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling notification", e)
        }
    }
}

@Composable
fun RequestAllPermissions(onAllGranted: @Composable () -> Unit) {
    val context = LocalContext.current

    val permissionsToRequest = remember {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        perms.toTypedArray()
    }

    var permissionState by remember { mutableStateOf<PermissionState>(PermissionState.Checking) }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val allGranted = perms.entries.all { it.value }
        permissionState = if (allGranted) PermissionState.Granted else PermissionState.Denied
    }

    LaunchedEffect(Unit) {
        val allAlreadyGranted = permissionsToRequest.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
        permissionState = if (allAlreadyGranted) PermissionState.Granted else PermissionState.Requesting

        if (!allAlreadyGranted) {
            launcher.launch(permissionsToRequest)
        }
    }

    when (permissionState) {
        PermissionState.Granted -> onAllGranted()
        PermissionState.Denied -> {
            Box(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Permissions Required", style = MaterialTheme.typography.headlineSmall)
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("GasGuard needs Bluetooth and Notification permissions to function.", textAlign = TextAlign.Center)
                    Spacer(modifier = Modifier.height(24.dp))
                    Button(onClick = { launcher.launch(permissionsToRequest) }) {
                        Text("Grant Permissions")
                    }
                }
            }
        }
        else -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
    }
}

enum class PermissionState { Checking, Requesting, Granted, Denied }

@Composable
fun MainAppContent(appPreferences: AppPreferences) {
    val isSetupComplete by appPreferences.isSetupComplete.collectAsState(initial = null)
    val navController = rememberNavController()

    when (isSetupComplete) {
        null -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        true -> GasNavGraph(navController = navController, startDestination = Screen.Dashboard.route)
        false -> GasNavGraph(navController = navController, startDestination = Screen.Onboarding.route)
    }
}
