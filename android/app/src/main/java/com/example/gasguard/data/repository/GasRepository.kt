package com.example.gasguard.data.repository

import android.bluetooth.BluetoothDevice
import android.util.Log
import com.example.gasguard.BuildConfig
import com.example.gasguard.data.ble.GasBleManager
import com.example.gasguard.data.ble.ConnectionState as BleConnectionState
import com.example.gasguard.data.local.dao.CookingSessionDao
import com.example.gasguard.data.local.datastore.AppPreferences
import com.example.gasguard.domain.model.ConnectionState
import com.example.gasguard.domain.model.CookingSession
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.tasks.await
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GasRepository - FIXED VERSION v2
 *
 * CRITICAL FIXES:
 * 1. BUG FIX: Firebase listener now retries with exponential backoff if auth fails
 * 2. BUG FIX: Added startFirebaseStatusListenerWithRetry() for robust initialization
 * 3. BUG FIX: pendingListenerDeviceId tracks device for deferred listener start
 * 4. BUG FIX: Auth state observer automatically starts listener when auth succeeds
 * 5. BUG FIX: Better logging for debugging state issues
 */

@Singleton
class GasRepository @Inject constructor(
    private val bleManager: GasBleManager,
    private val preferences: AppPreferences,
    private val cookingSessionDao: CookingSessionDao
) {
    companion object {
        private const val TAG = "GasRepository"
        // Firebase settings are read from local.properties at build time (see local.properties.example)
        private val FIREBASE_URL = BuildConfig.FIREBASE_DATABASE_URL

        // Firebase Auth credentials (same account as the firmware)
        private val FIREBASE_EMAIL = BuildConfig.FIREBASE_AUTH_EMAIL
        private val FIREBASE_PASSWORD = BuildConfig.FIREBASE_AUTH_PASSWORD

        // FIX: Retry configuration
        private const val MAX_LISTENER_RETRIES = 5
        private const val INITIAL_RETRY_DELAY_MS = 2000L
    }

    private val repositoryScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // Firebase Auth
    private val firebaseAuth: FirebaseAuth by lazy {
        FirebaseAuth.getInstance()
    }

    private val firebaseDatabase: FirebaseDatabase by lazy {
        FirebaseDatabase.getInstance(FIREBASE_URL).apply {
            setPersistenceEnabled(false)
        }
    }

    // Firebase listener
    private var statusListener: ValueEventListener? = null
    private var statusListenerRef: com.google.firebase.database.DatabaseReference? = null

    // FIX: Track pending listener for retry
    private var pendingListenerDeviceId: String? = null
    private var listenerRetryJob: Job? = null

    // Cloud status
    private val _cloudStatus = MutableStateFlow<String?>(null)
    val cloudStatus: StateFlow<String?> = _cloudStatus.asStateFlow()

    private val _cloudGasPpm = MutableStateFlow<Int?>(null)
    val cloudGasPpm: StateFlow<Int?> = _cloudGasPpm.asStateFlow()

    private val _cloudAcknowledged = MutableStateFlow<Boolean?>(null)
    val cloudAcknowledged: StateFlow<Boolean?> = _cloudAcknowledged.asStateFlow()

    // BLE flows
    val connectionState: StateFlow<ConnectionState> = bleManager.connectionState
        .map { bleState ->
            when (bleState) {
                BleConnectionState.DISCONNECTED -> ConnectionState.DISCONNECTED
                BleConnectionState.CONNECTING -> ConnectionState.CONNECTING
                BleConnectionState.CONNECTED -> ConnectionState.CONNECTED
            }
        }
        .stateIn(repositoryScope, SharingStarted.Eagerly, ConnectionState.DISCONNECTED)

    val weightFlow: StateFlow<Float> = bleManager.weightFlow
    val gasFlow: StateFlow<Int> = bleManager.gasFlow
    val statusFlow: StateFlow<Int> = bleManager.statusFlow
    val deviceIdFromBle: Flow<String?> = bleManager.deviceIdFlow

    // Reconnection state
    val isReconnecting: StateFlow<Boolean> = bleManager.isReconnecting
    val reconnectAttempt: StateFlow<Int> = bleManager.reconnectAttempt

    // FCM token tracking
    private var fcmTokenUploaded = false
    private var lastUploadedToken: String? = null

    // Auth state tracking
    private var isAuthenticating = false
    private var isAuthenticated = false

    // Device ID
    val deviceId: Flow<String?> = preferences.deviceId.distinctUntilChanged()

    // ==========================================
    // CYLINDER CONFIGURATION
    // ==========================================

    val tareWeight: Flow<Float> = preferences.tareWeight
    val netCapacity: Flow<Float> = preferences.netCapacity

    suspend fun saveCylinderConfig(tareWeight: Float, netCapacity: Float) {
        Log.d(TAG, "Saving cylinder config: tare=$tareWeight, net=$netCapacity")
        preferences.saveCylinderConfig(tareWeight, netCapacity)
    }

    // ==========================================
    // WIFI CONFIGURATION
    // ==========================================

    val wifiSsid: Flow<String?> = preferences.wifiSsid
    val wifiPassword: Flow<String?> = preferences.wifiPassword

    suspend fun saveWifiConfig(ssid: String, password: String) {
        Log.d(TAG, "Saving WiFi config locally: ssid=$ssid")
        preferences.saveWifiConfig(ssid, password)
    }

    // ==========================================
    // COOKING HISTORY - LOCAL CACHING WITH ROOM
    // ==========================================

    /**
     * Cooking history from local Room database (offline-first)
     */
    val cookingHistory: Flow<List<CookingSession>> = cookingSessionDao.getAllSessions()

    /**
     * Sync state for UI loading indicators
     */
    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _lastSyncTime = MutableStateFlow<Long?>(null)
    val lastSyncTime: StateFlow<Long?> = _lastSyncTime.asStateFlow()

    /**
     * Sync error message
     */
    private val _syncError = MutableStateFlow<String?>(null)
    val syncError: StateFlow<String?> = _syncError.asStateFlow()

    init {
        Log.d(TAG, "Repository initializing...")

        // STEP 1: Authenticate with Firebase FIRST
        repositoryScope.launch {
            authenticateFirebase()
        }

        // STEP 2: Auto-reconnect to saved BLE device on startup
        repositoryScope.launch {
            delay(2000) // Wait for BLE manager to initialize
            attemptAutoReconnect()
        }

        // Monitor device ID and start Firebase listener + FCM registration
        repositoryScope.launch {
            preferences.deviceId
                .filterNotNull()
                .filter { it.isNotEmpty() && it.startsWith("GasGuard") }
                .distinctUntilChanged()
                .collectLatest { deviceId ->
                    Log.d(TAG, "★ Device ID available: $deviceId")

                    // Wait for auth before doing anything with Firebase
                    waitForAuth()

                    // FIX: Use retry-enabled listener start
                    startFirebaseStatusListenerWithRetry(deviceId)
                    registerFcmTokenWithRetry(deviceId)

                    // Sync history on startup
                    delay(1000)
                    syncHistoryFromCloud()
                }
        }

        // Listen to BLE device ID and save it
        repositoryScope.launch {
            bleManager.deviceIdFlow
                .filterNotNull()
                .filter { it.isNotEmpty() }
                .distinctUntilChanged()
                .collectLatest { id ->
                    Log.d(TAG, "Device ID from BLE: $id")
                    preferences.saveDeviceId(id)
                }
        }

        // Also register FCM token on app start if device ID already exists
        repositoryScope.launch {
            delay(3000) // Wait for app initialization
            waitForAuth() // Wait for auth

            val existingDeviceId = preferences.deviceId.firstOrNull()
            if (!existingDeviceId.isNullOrEmpty() && existingDeviceId.startsWith("GasGuard")) {
                Log.d(TAG, "Existing device ID found on startup: $existingDeviceId")
                registerFcmTokenWithRetry(existingDeviceId)
            }
        }
    }

    // ==========================================
    // AUTO-RECONNECT
    // ==========================================

    /**
     * Attempt to auto-reconnect to saved BLE device on app startup.
     */
    private suspend fun attemptAutoReconnect() {
        val savedAddress = preferences.getBleDeviceAddressDirect()
        if (savedAddress.isNullOrEmpty()) {
            Log.d(TAG, "No saved BLE address for auto-reconnect")
            return
        }

        Log.d(TAG, "★ Auto-reconnect: Found saved BLE address: $savedAddress")

        // Check if already connected
        if (bleManager.connectionState.value == BleConnectionState.CONNECTED) {
            Log.d(TAG, "Already connected, skipping auto-reconnect")
            return
        }

        // Attempt reconnection
        Log.d(TAG, "★ Initiating auto-reconnect...")
        val success = bleManager.reconnect()
        if (success) {
            Log.d(TAG, "✓ Auto-reconnect initiated")
        } else {
            Log.w(TAG, "✗ Auto-reconnect failed to initiate")
        }
    }

    /**
     * Manual reconnect - call this when user taps "Reconnect" button.
     * @return true if reconnection was initiated, false if no saved device
     */
    suspend fun reconnect(): Boolean {
        Log.d(TAG, "Manual reconnect requested")

        // First, check if we have a saved address
        val savedAddress = preferences.getBleDeviceAddressDirect()
        if (savedAddress.isNullOrEmpty()) {
            Log.w(TAG, "No saved BLE address - user needs to re-scan")
            return false
        }

        // Attempt reconnection
        return bleManager.reconnect()
    }

    /**
     * Check if we have a saved device for reconnection.
     */
    fun hasSavedDevice(): Boolean {
        return bleManager.hasSavedDevice()
    }

    // ==========================================
    // FIREBASE AUTHENTICATION
    // ==========================================

    private suspend fun authenticateFirebase() {
        if (isAuthenticated || isAuthenticating) return

        isAuthenticating = true
        Log.d(TAG, "🔐 Authenticating with Firebase...")

        try {
            val currentUser = firebaseAuth.currentUser
            if (currentUser != null) {
                Log.d(TAG, "✅ Already signed in as: ${currentUser.email}")
                isAuthenticated = true
                isAuthenticating = false

                // FIX: Try to start pending listener now that we're authenticated
                tryStartPendingListener()
                return
            }

            val result = firebaseAuth.signInWithEmailAndPassword(
                FIREBASE_EMAIL,
                FIREBASE_PASSWORD
            ).await()

            if (result.user != null) {
                Log.d(TAG, "✅ Firebase Auth SUCCESS! User: ${result.user?.email}")
                isAuthenticated = true

                // FIX: Start pending listener now that we're authenticated
                tryStartPendingListener()
            } else {
                Log.e(TAG, "❌ Firebase Auth failed - no user returned")
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ Firebase Auth FAILED: ${e.message}", e)
            delay(5000)
            isAuthenticating = false
            authenticateFirebase()
        } finally {
            isAuthenticating = false
        }
    }

    private suspend fun waitForAuth(timeoutMs: Long = 30000) {
        val startTime = System.currentTimeMillis()
        while (!isAuthenticated && (System.currentTimeMillis() - startTime) < timeoutMs) {
            delay(500)
        }
        if (!isAuthenticated) {
            Log.w(TAG, "⚠️ Auth timeout - proceeding anyway")
        }
    }

    private fun ensureAuthenticated(): Boolean {
        if (firebaseAuth.currentUser == null) {
            Log.w(TAG, "⚠️ Not authenticated - Firebase operations may fail")
            repositoryScope.launch { authenticateFirebase() }
            return false
        }
        return true
    }

    // ==========================================
    // FIX: FIREBASE STATUS LISTENER WITH RETRY
    // ==========================================

    /**
     * Start Firebase status listener with automatic retry on failure.
     * This ensures the listener eventually starts even if auth is delayed.
     */
    private fun startFirebaseStatusListenerWithRetry(deviceId: String) {
        // Cancel any existing retry job
        listenerRetryJob?.cancel()

        // Store the device ID for pending retry
        pendingListenerDeviceId = deviceId

        // Try to start immediately
        if (tryStartListenerInternal(deviceId)) {
            Log.d(TAG, "✅ Firebase listener started immediately")
            pendingListenerDeviceId = null
            return
        }

        // FIX: Start retry loop
        Log.d(TAG, "⏳ Firebase listener will retry with backoff...")
        listenerRetryJob = repositoryScope.launch {
            var retryCount = 0
            var delayMs = INITIAL_RETRY_DELAY_MS

            while (retryCount < MAX_LISTENER_RETRIES && pendingListenerDeviceId != null) {
                delay(delayMs)
                retryCount++

                Log.d(TAG, "🔄 Firebase listener retry #$retryCount for: $deviceId")

                if (tryStartListenerInternal(deviceId)) {
                    Log.d(TAG, "✅ Firebase listener started on retry #$retryCount")
                    pendingListenerDeviceId = null
                    return@launch
                }

                // Exponential backoff
                delayMs = (delayMs * 1.5).toLong().coerceAtMost(30000L)
            }

            if (pendingListenerDeviceId != null) {
                Log.e(TAG, "❌ Firebase listener failed after $MAX_LISTENER_RETRIES retries")
            }
        }
    }

    /**
     * Try to start pending listener (called when auth succeeds).
     */
    private fun tryStartPendingListener() {
        val deviceId = pendingListenerDeviceId ?: return

        Log.d(TAG, "🔄 Trying to start pending Firebase listener for: $deviceId")

        if (tryStartListenerInternal(deviceId)) {
            Log.d(TAG, "✅ Pending Firebase listener started successfully")
            pendingListenerDeviceId = null
            listenerRetryJob?.cancel()
        }
    }

    /**
     * Internal method to actually start the listener.
     * @return true if listener was started successfully
     */
    private fun tryStartListenerInternal(deviceId: String): Boolean {
        if (!ensureAuthenticated()) {
            Log.w(TAG, "Cannot start listener - not authenticated yet")
            return false
        }

        Log.d(TAG, "Starting Firebase listener for: $deviceId")
        stopFirebaseStatusListener()

        return try {
            val ref = firebaseDatabase.getReference("devices/$deviceId")
            statusListenerRef = ref

            statusListener = object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    try {
                        val status = snapshot.child("status").getValue(String::class.java)
                        val gasPpm = snapshot.child("gas_ppm").getValue(Int::class.java)
                        val acknowledged = snapshot.child("acknowledged").getValue(Boolean::class.java)

                        Log.d(TAG, "📡 Firebase update: status=$status, gas=$gasPpm, ack=$acknowledged")

                        _cloudStatus.value = status
                        _cloudGasPpm.value = gasPpm
                        _cloudAcknowledged.value = acknowledged
                    } catch (e: Exception) {
                        Log.e(TAG, "Error parsing Firebase data", e)
                    }
                }

                override fun onCancelled(error: DatabaseError) {
                    Log.e(TAG, "Firebase listener cancelled: ${error.message}")
                }
            }

            ref.addValueEventListener(statusListener!!)
            Log.d(TAG, "✅ Firebase status listener active for: $deviceId")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error starting Firebase listener", e)
            false
        }
    }

    private fun stopFirebaseStatusListener() {
        statusListener?.let { listener ->
            statusListenerRef?.removeEventListener(listener)
        }
        statusListener = null
        statusListenerRef = null
    }

    // ==========================================
    // FCM TOKEN REGISTRATION
    // ==========================================

    private fun registerFcmTokenWithRetry(deviceId: String) {
        repositoryScope.launch {
            waitForAuth()

            if (!ensureAuthenticated()) {
                Log.e(TAG, "❌ Cannot upload FCM token - not authenticated")
                return@launch
            }

            var retries = 0
            val maxRetries = 3

            while (retries < maxRetries && !fcmTokenUploaded) {
                try {
                    Log.d(TAG, "Getting FCM token (attempt ${retries + 1})...")
                    val token = FirebaseMessaging.getInstance().token.await()
                    Log.d(TAG, "FCM token obtained: ${token.take(30)}...")

                    if (token == lastUploadedToken && fcmTokenUploaded) {
                        Log.d(TAG, "FCM token already uploaded, skipping")
                        return@launch
                    }

                    val path = "devices/$deviceId/config/fcm_token"
                    firebaseDatabase.getReference(path).setValue(token).await()

                    fcmTokenUploaded = true
                    lastUploadedToken = token
                    Log.d(TAG, "✅ FCM token uploaded successfully!")
                    return@launch

                } catch (e: Exception) {
                    retries++
                    Log.e(TAG, "❌ FCM token upload failed (attempt $retries): ${e.message}")

                    if (retries < maxRetries) {
                        delay(2000L * retries)
                    }
                }
            }

            if (!fcmTokenUploaded) {
                Log.e(TAG, "❌ FCM token upload FAILED after $maxRetries attempts")
            }
        }
    }

    fun onNewFcmToken(token: String) {
        Log.d(TAG, "New FCM token received: ${token.take(20)}...")
        fcmTokenUploaded = false

        repositoryScope.launch {
            waitForAuth()

            val deviceId = preferences.deviceId.firstOrNull()
            if (!deviceId.isNullOrEmpty() && deviceId.startsWith("GasGuard")) {
                registerFcmTokenWithRetry(deviceId)
            } else {
                Log.w(TAG, "Device ID not available for new FCM token")
            }
        }
    }

    suspend fun retryPendingFcmToken() {
        if (!fcmTokenUploaded) {
            waitForAuth()

            val deviceId = preferences.deviceId.firstOrNull()
            if (!deviceId.isNullOrEmpty() && deviceId.startsWith("GasGuard")) {
                Log.d(TAG, "Retrying FCM token upload for: $deviceId")
                registerFcmTokenWithRetry(deviceId)
            }
        }
    }

    // ==========================================
    // CLOUD OPERATIONS
    // ==========================================

    suspend fun acknowledgeAlertCloud(): Boolean {
        return try {
            waitForAuth(5000)

            val deviceId = preferences.deviceId.firstOrNull()
            if (deviceId.isNullOrEmpty()) {
                Log.w(TAG, "Cannot acknowledge - no device ID")
                return false
            }

            if (!ensureAuthenticated()) {
                Log.e(TAG, "Cannot acknowledge - not authenticated")
                return false
            }

            Log.d(TAG, "📤 Sending cloud acknowledgment for: $deviceId")
            firebaseDatabase.getReference("devices/$deviceId/acknowledged")
                .setValue(true).await()
            Log.d(TAG, "✅ Cloud acknowledgement successful")
            true
        } catch (e: Exception) {
            Log.e(TAG, "❌ Cloud acknowledgement failed", e)
            false
        }
    }

    // ==========================================
    // COOKING HISTORY - SYNC FROM FIREBASE TO ROOM
    // ==========================================

    /**
     * Sync cooking history from Firebase to local Room database.
     * This is the main sync function that should be called on:
     * - App startup
     * - Manual refresh
     * - After cooking session ends
     */
    suspend fun syncHistoryFromCloud() {
        if (_isSyncing.value) {
            Log.d(TAG, "Sync already in progress, skipping")
            return
        }

        _isSyncing.value = true
        _syncError.value = null

        try {
            waitForAuth(5000)

            val deviceId = preferences.deviceId.firstOrNull()
            if (deviceId.isNullOrEmpty()) {
                Log.w(TAG, "Cannot sync history - no device ID")
                _syncError.value = "No device configured"
                return
            }

            if (!ensureAuthenticated()) {
                Log.w(TAG, "Cannot sync history - not authenticated")
                _syncError.value = "Authentication failed"
                return
            }

            Log.d(TAG, "🔄 Syncing history for: $deviceId")

            val path = "devices/$deviceId/history/sessions"
            val snapshot = withTimeout(20000) {
                firebaseDatabase.getReference(path).get().await()
            }

            if (!snapshot.exists()) {
                Log.d(TAG, "No history found at $path")
                _lastSyncTime.value = System.currentTimeMillis()
                return
            }

            Log.d(TAG, "History snapshot has ${snapshot.childrenCount} children")

            val sessions = mutableListOf<CookingSession>()

            for (child in snapshot.children) {
                try {
                    val startTime = child.child("start_time").getValue(Long::class.java)
                        ?: child.child("startTime").getValue(Long::class.java)
                        ?: child.child("start").getValue(Long::class.java)
                        ?: 0L

                    val endTime = child.child("end_time").getValue(Long::class.java)
                        ?: child.child("endTime").getValue(Long::class.java)
                        ?: child.child("end").getValue(Long::class.java)
                        ?: 0L

                    val duration = child.child("duration_sec").getValue(Long::class.java)
                        ?: child.child("duration").getValue(Long::class.java)
                        ?: child.child("durationSeconds").getValue(Long::class.java)
                        ?: 0L

                    val weightConsumed = parseWeight(child, "weight_consumed_kg")
                        ?: parseWeight(child, "weightConsumed")
                        ?: parseWeight(child, "weight_consumed")
                        ?: parseWeight(child, "consumed")
                        ?: 0f

                    if (startTime > 0) {
                        sessions.add(CookingSession(
                            sessionId = child.key ?: startTime.toString(),
                            startTime = startTime,
                            endTime = if (endTime > 0) endTime else startTime,
                            durationSeconds = duration,
                            weightConsumed = weightConsumed
                        ))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error parsing session: ${child.key}", e)
                }
            }

            // Save to local Room database
            if (sessions.isNotEmpty()) {
                cookingSessionDao.insertAll(sessions)
                Log.d(TAG, "✅ Saved ${sessions.size} sessions to local database")
            }

            _lastSyncTime.value = System.currentTimeMillis()
            Log.d(TAG, "✅ Sync complete!")

        } catch (e: Exception) {
            Log.e(TAG, "❌ Error syncing history", e)
            _syncError.value = "Sync failed: ${e.message}"
        } finally {
            _isSyncing.value = false
        }
    }

    /**
     * Alias for syncHistoryFromCloud for backward compatibility
     */
    suspend fun syncHistory() {
        syncHistoryFromCloud()
    }

    /**
     * Force refresh - clears local cache and syncs from cloud
     */
    suspend fun forceRefreshHistory() {
        Log.d(TAG, "Force refresh requested")
        // Don't clear local data - just sync (merge)
        syncHistoryFromCloud()
    }

    private fun parseWeight(snapshot: DataSnapshot, fieldName: String): Float? {
        val child = snapshot.child(fieldName)
        if (!child.exists()) return null

        return when (val raw = child.value) {
            is Double -> raw.toFloat()
            is Long -> raw.toFloat()
            is Float -> raw
            is Int -> raw.toFloat()
            is String -> raw.toFloatOrNull()
            else -> null
        }
    }

    // ==========================================
    // AGGREGATED DATA FOR CHARTS
    // ==========================================

    /**
     * Get sessions for the last N days
     */
    suspend fun getSessionsForLastDays(days: Int): List<CookingSession> {
        val calendar = Calendar.getInstance()
        calendar.add(Calendar.DAY_OF_YEAR, -days)
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)

        return cookingSessionDao.getSessionsSince(calendar.timeInMillis)
    }

    /**
     * Get all sessions from local database
     */
    suspend fun getAllSessionsFromLocal(): List<CookingSession> {
        return cookingSessionDao.getAllSessionsOnce()
    }

    /**
     * Get average consumption per session
     */
    suspend fun getAverageConsumption(): Float {
        return cookingSessionDao.getAverageConsumption() ?: 0f
    }

    /**
     * Get total consumption for a time range
     */
    suspend fun getTotalConsumptionInRange(startTime: Long, endTime: Long): Float {
        return cookingSessionDao.getTotalConsumptionInRange(startTime, endTime) ?: 0f
    }

    /**
     * Get session count
     */
    suspend fun getSessionCount(): Int {
        return cookingSessionDao.getSessionCount()
    }

    // ==========================================
    // DEVICE ID MANAGEMENT
    // ==========================================

    suspend fun saveDeviceId(deviceId: String) {
        preferences.saveDeviceId(deviceId)
    }

    suspend fun getDeviceIdDirect(): String? {
        return preferences.deviceId.firstOrNull()
    }

    // ==========================================
    // EMAIL & WIFI
    // ==========================================

    suspend fun saveEmergencyEmail(email: String) {
        try {
            waitForAuth(5000)

            val deviceId = preferences.deviceId.firstOrNull()
            if (!deviceId.isNullOrEmpty() && ensureAuthenticated()) {
                firebaseDatabase.getReference("devices/$deviceId/config/email")
                    .setValue(email).await()
                Log.d(TAG, "✅ Emergency email saved to Firebase: $email")
            }
            preferences.saveEmergencyEmail(email)
        } catch (e: Exception) {
            Log.e(TAG, "Error saving email", e)
        }
    }

    suspend fun provisionNewDevice(ssid: String, pass: String) {
        try {
            Log.d(TAG, "Sending WiFi credentials via BLE")
            saveWifiConfig(ssid, pass)
            delay(300)
            bleManager.sendCommand("PROV:$ssid|$pass")
        } catch (e: Exception) {
            Log.e(TAG, "Provision error", e)
        }
    }

    suspend fun updateWifiCredentials(ssid: String, pass: String) {
        try {
            saveWifiConfig(ssid, pass)
            delay(300)
            bleManager.sendCommand("PROV:$ssid|$pass")
        } catch (e: Exception) {
            Log.e(TAG, "WiFi update error", e)
        }
    }

    // ==========================================
    // BLE OPERATIONS
    // ==========================================

    fun startScan(onDeviceFound: (BluetoothDevice) -> Unit) = bleManager.startScan(onDeviceFound)
    fun stopScan() = bleManager.stopScan()
    fun connect(address: String) = bleManager.connect(address)
    fun disconnect() = bleManager.disconnect()
    fun disconnectAndForget() = bleManager.disconnectAndForget()
    fun tareScale() = bleManager.sendCommand("TARE")
    fun sendCommand(cmd: String) = bleManager.sendCommand(cmd)
    fun acknowledgeAlarmBle() = bleManager.acknowledgeAlarm()
    fun isConnectionHealthy(): Boolean = bleManager.isConnectionHealthy()
    fun requestDeviceId() = bleManager.requestDeviceId()

    fun cleanup() {
        listenerRetryJob?.cancel()
        stopFirebaseStatusListener()
        repositoryScope.cancel()
    }
}
