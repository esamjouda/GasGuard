package com.example.gasguard.ui.screens.onboarding

import android.bluetooth.BluetoothDevice
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.gasguard.data.local.datastore.AppPreferences
import com.example.gasguard.data.repository.GasRepository
import com.example.gasguard.domain.model.ConnectionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import javax.inject.Inject

data class WizardUiState(
    val currentStep: Int = 0,
    val isScanning: Boolean = false,
    val isConnecting: Boolean = false,
    val isConnected: Boolean = false,
    val foundDevice: BluetoothDevice? = null,
    val deviceId: String? = null,
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    val emergencyEmail: String = "",
    val tareInput: String = "14.5",
    val netInput: String = "14.2",
    val validationError: String? = null,
    val isSetupComplete: Boolean = false
)

/**
 * WizardViewModel - FINAL VERSION with Cylinder Config Saving
 *
 * KEY FIXES:
 * 1. Device ID is now obtained during BLE scanning (from device name).
 * 2. Cylinder configuration is now saved to local storage.
 * 3. WiFi configuration is now saved to local storage.
 */
@HiltViewModel
class WizardViewModel @Inject constructor(
    private val repository: GasRepository,
    private val preferences: AppPreferences
) : ViewModel() {

    companion object {
        private const val TAG = "WizardViewModel"
    }

    private val _uiState = MutableStateFlow(WizardUiState())
    val uiState: StateFlow<WizardUiState> = _uiState.asStateFlow()

    val currentStep: StateFlow<Int> = _uiState.map { it.currentStep }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val isScanning: StateFlow<Boolean> = _uiState.map { it.isScanning }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val wifiSsid: StateFlow<String> = _uiState.map { it.wifiSsid }.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val wifiPassword: StateFlow<String> = _uiState.map { it.wifiPassword }.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val emergencyEmail: StateFlow<String> = _uiState.map { it.emergencyEmail }.stateIn(viewModelScope, SharingStarted.Eagerly, "")
    val tareInput: StateFlow<String> = _uiState.map { it.tareInput }.stateIn(viewModelScope, SharingStarted.Eagerly, "14.5")
    val netInput: StateFlow<String> = _uiState.map { it.netInput }.stateIn(viewModelScope, SharingStarted.Eagerly, "14.2")

    val connectionState: StateFlow<ConnectionState> = repository.connectionState

    private var connectJob: Job? = null

    init {
        // Observe connection state
        viewModelScope.launch {
            repository.connectionState.collectLatest { state ->
                Log.d(TAG, "Connection state: $state")
                _uiState.update { it.copy(
                    isConnecting = state == ConnectionState.CONNECTING,
                    isConnected = state == ConnectionState.CONNECTED
                )}
            }
        }

        // Observe Device ID from BLE
        // With the new fix, this is populated during scanning (from device name)
        viewModelScope.launch {
            repository.deviceIdFromBle
                .filterNotNull()
                .filter { it.isNotEmpty() && it.startsWith("GasGuard") }
                .distinctUntilChanged()
                .collectLatest { id ->
                    Log.d(TAG, "★★★ Device ID received: $id ★★★")
                    _uiState.update { it.copy(deviceId = id, validationError = null) }

                    // Save immediately
                    try {
                        repository.saveDeviceId(id)
                        Log.d(TAG, "Device ID saved to repository")
                    } catch (e: Exception) {
                        Log.e(TAG, "Error saving device ID", e)
                    }
                }
        }

        // Load any previously saved values (in case user re-enters setup)
        viewModelScope.launch {
            loadSavedValues()
        }
    }

    /**
     * Load previously saved values from preferences.
     * This helps if user re-enters the setup wizard.
     */
    private suspend fun loadSavedValues() {
        try {
            // Load saved WiFi config
            val savedSsid = preferences.wifiSsid.firstOrNull()
            val savedPassword = preferences.wifiPassword.firstOrNull()
            val savedEmail = preferences.emergencyEmail.firstOrNull()
            val savedTare = preferences.tareWeight.firstOrNull() ?: AppPreferences.DEFAULT_TARE_WEIGHT
            val savedNet = preferences.netCapacity.firstOrNull() ?: AppPreferences.DEFAULT_NET_CAPACITY

            _uiState.update { it.copy(
                wifiSsid = savedSsid ?: "",
                wifiPassword = savedPassword ?: "",
                emergencyEmail = savedEmail ?: "",
                tareInput = savedTare.toString(),
                netInput = savedNet.toString()
            )}

            Log.d(TAG, "Loaded saved values: ssid=$savedSsid, tare=$savedTare, net=$savedNet")
        } catch (e: Exception) {
            Log.e(TAG, "Error loading saved values", e)
        }
    }

    fun nextStep() {
        _uiState.update { it.copy(validationError = null, currentStep = it.currentStep + 1) }
    }

    fun previousStep() {
        if (_uiState.value.currentStep > 0) {
            _uiState.update { it.copy(currentStep = it.currentStep - 1) }
        }
    }

    fun startScanning() {
        _uiState.update { it.copy(
            isScanning = true,
            validationError = null,
            foundDevice = null,
            deviceId = null
        )}

        repository.startScan { device ->
            val deviceName = device.name ?: "Unknown"
            Log.d(TAG, "Device found: $deviceName")

            // FIX: Extract Device ID from device name immediately!
            val deviceId = if (deviceName.startsWith("GasGuard_")) deviceName else null
            Log.d(TAG, "★★★ Device ID from scan: $deviceId ★★★")

            _uiState.update { it.copy(
                isScanning = false,
                foundDevice = device,
                deviceId = deviceId  // Set Device ID immediately!
            )}

            // Save Device ID
            if (deviceId != null) {
                viewModelScope.launch {
                    try {
                        repository.saveDeviceId(deviceId)
                        Log.d(TAG, "Device ID saved from scan callback")
                    } catch (e: Exception) {
                        Log.e(TAG, "Error saving device ID", e)
                    }
                }
            }

            viewModelScope.launch {
                delay(500)
                connectToDevice(device)
            }
        }

        // Scan timeout
        viewModelScope.launch {
            delay(15000)
            if (_uiState.value.isScanning) {
                stopScanning()
                _uiState.update { it.copy(
                    validationError = "No GasGuard device found. Make sure it's powered on."
                )}
            }
        }
    }

    fun stopScanning() {
        repository.stopScan()
        _uiState.update { it.copy(isScanning = false) }
    }

    fun connectToDevice(device: BluetoothDevice) {
        Log.d(TAG, "Connecting to: ${device.name}")
        connectJob?.cancel()

        // FIX: Extract Device ID from device name BEFORE connecting
        val deviceName = device.name
        if (deviceName != null && deviceName.startsWith("GasGuard_")) {
            Log.d(TAG, "★ Device ID from BLE name: $deviceName")
            _uiState.update { it.copy(deviceId = deviceName) }

            // Save immediately
            viewModelScope.launch {
                try {
                    repository.saveDeviceId(deviceName)
                    Log.d(TAG, "Device ID saved: $deviceName")
                } catch (e: Exception) {
                    Log.e(TAG, "Error saving device ID", e)
                }
            }
        }

        connectJob = viewModelScope.launch {
            // FIX: Do NOT clear deviceId here!
            _uiState.update { it.copy(isConnecting = true, validationError = null) }
            repository.connect(device.address)

            // Wait for connection with timeout
            var timeout = 25000L // 25 seconds total (includes Device ID read time)
            while (_uiState.value.isConnecting && timeout > 0) {
                delay(500)
                timeout -= 500
            }

            if (timeout <= 0 && !_uiState.value.isConnected) {
                _uiState.update { it.copy(
                    isConnecting = false,
                    validationError = "Connection timeout. Please try again."
                )}
            }
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        repository.disconnect()
        _uiState.update { it.copy(isConnected = false, isConnecting = false, deviceId = null) }
    }

    fun performTare() {
        repository.tareScale()
    }

    fun updateCylinderInputs(tareWeight: String, netWeight: String) {
        _uiState.update { it.copy(tareInput = tareWeight, netInput = netWeight, validationError = null) }
    }

    fun updateNetworkConfig(ssid: String, password: String, email: String) {
        _uiState.update { it.copy(wifiSsid = ssid, wifiPassword = password, emergencyEmail = email, validationError = null) }
    }

    fun finishSetup() {
        viewModelScope.launch {
            Log.d(TAG, "=== FINISHING SETUP ===")
            val state = _uiState.value

            // Get Device ID - should already be in state from BLE flow
            var deviceId = state.deviceId
            Log.d(TAG, "Device ID from state: $deviceId")

            // Fallback: check repository/preferences
            if (deviceId.isNullOrEmpty()) {
                Log.d(TAG, "Trying to get Device ID from repository...")
                deviceId = withTimeoutOrNull(3000) {
                    repository.deviceId.filterNotNull().first()
                }
                Log.d(TAG, "Device ID from repository: $deviceId")
            }

            // Still null? Try one more read
            if (deviceId.isNullOrEmpty() && state.isConnected) {
                Log.d(TAG, "Requesting Device ID read...")
                repository.requestDeviceId()
                deviceId = withTimeoutOrNull(5000) {
                    repository.deviceIdFromBle
                        .filterNotNull()
                        .filter { it.startsWith("GasGuard") }
                        .first()
                }
                Log.d(TAG, "Device ID from final read: $deviceId")
            }

            if (deviceId.isNullOrEmpty()) {
                Log.e(TAG, "Device ID still null!")
                _uiState.update { it.copy(validationError = "Device ID not found. Please tap Retry or reconnect.") }
                return@launch
            }

            Log.d(TAG, "✓ Device ID confirmed: $deviceId")

            // Save Device ID
            try {
                repository.saveDeviceId(deviceId)
            } catch (e: Exception) {
                Log.e(TAG, "Error saving device ID", e)
            }

            // ==========================================
            // SAVE CYLINDER CONFIGURATION - NEW!
            // ==========================================
            try {
                val tareWeight = state.tareInput.toFloatOrNull()
                val netCapacity = state.netInput.toFloatOrNull()

                if (tareWeight != null && tareWeight > 0 && netCapacity != null && netCapacity > 0) {
                    repository.saveCylinderConfig(tareWeight, netCapacity)
                    Log.d(TAG, "✓ Cylinder config saved: tare=$tareWeight, net=$netCapacity")
                } else {
                    Log.w(TAG, "Invalid cylinder config, using defaults")
                    repository.saveCylinderConfig(
                        AppPreferences.DEFAULT_TARE_WEIGHT,
                        AppPreferences.DEFAULT_NET_CAPACITY
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error saving cylinder config", e)
            }

            // ==========================================
            // SAVE WIFI CONFIGURATION - NEW!
            // ==========================================
            if (state.wifiSsid.isNotBlank()) {
                try {
                    repository.saveWifiConfig(state.wifiSsid, state.wifiPassword)
                    Log.d(TAG, "✓ WiFi config saved locally")
                } catch (e: Exception) {
                    Log.e(TAG, "Error saving WiFi config", e)
                }
            }

            // Save emergency email
            if (state.emergencyEmail.isNotBlank()) {
                try {
                    repository.saveEmergencyEmail(state.emergencyEmail)
                } catch (e: Exception) {
                    Log.e(TAG, "Error saving email", e)
                }
            }

            // Mark setup complete
            try {
                preferences.setSetupComplete(true)
            } catch (e: Exception) {
                Log.e(TAG, "Error marking setup complete", e)
            }

            // Send WiFi credentials to device via BLE
            if (state.wifiSsid.isNotBlank()) {
                try {
                    repository.provisionNewDevice(state.wifiSsid, state.wifiPassword)
                    delay(500)
                } catch (e: Exception) {
                    Log.e(TAG, "WiFi send error", e)
                }
            }

            // Navigate to dashboard
            _uiState.update { it.copy(
                isSetupComplete = true,
                deviceId = deviceId,
                currentStep = 5
            )}

            Log.d(TAG, "=== SETUP COMPLETE ===")
        }
    }

    fun clearError() {
        _uiState.update { it.copy(validationError = null) }
    }

    // Manual retry - triggers a new Device ID read
    fun retryDeviceId() {
        if (_uiState.value.isConnected) {
            _uiState.update { it.copy(validationError = null) }
            repository.requestDeviceId()
        } else {
            _uiState.update { it.copy(validationError = "Not connected to device") }
        }
    }

    override fun onCleared() {
        super.onCleared()
        connectJob?.cancel()
    }
}