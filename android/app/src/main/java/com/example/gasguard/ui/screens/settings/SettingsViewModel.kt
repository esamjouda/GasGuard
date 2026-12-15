package com.example.gasguard.ui.screens.settings

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.gasguard.data.local.datastore.AppPreferences
import com.example.gasguard.data.repository.GasRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * SettingsViewModel - Fixed Version with Persistent Storage
 *
 * KEY FIXES:
 * 1. Loads saved values on init (cylinder config, WiFi, email)
 * 2. Saves cylinder configuration when saving settings
 * 3. Saves WiFi configuration when saving settings
 * 4. Shows current values in fields when opening settings
 *
 * Matches SettingsScreen.kt expectations exactly:
 * - deviceId (String, not String?)
 * - tareWeight, netCapacity (String fields)
 * - wifiSsid, wifiPassword, emergencyEmail (String fields)
 * - saveSuccess, isLoading, errorMessage
 * - updateCylinderState(), updateNetworkState(), saveSettings()
 * - sendTareCommand(), clearMessages()
 */

data class SettingsUiState(
    val deviceId: String = "",
    val tareWeight: String = "14.5",
    val netCapacity: String = "14.2",
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    val emergencyEmail: String = "",
    val isLoading: Boolean = true,  // Start with loading = true while we fetch saved values
    val saveSuccess: Boolean = false,
    val errorMessage: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: GasRepository,
    private val preferences: AppPreferences
) : ViewModel() {

    companion object {
        private const val TAG = "SettingsViewModel"
    }

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        Log.d(TAG, "SettingsViewModel init")
        loadAllSavedValues()
    }

    /**
     * Load all saved values from preferences/repository.
     * This ensures the Settings screen shows current values when opened.
     */
    private fun loadAllSavedValues() {
        viewModelScope.launch {
            try {
                Log.d(TAG, "Loading all saved values...")

                // Load Device ID
                repository.deviceId
                    .filterNotNull()
                    .distinctUntilChanged()
                    .collect { id ->
                        Log.d(TAG, "Device ID loaded: $id")
                        _uiState.update { it.copy(deviceId = id) }
                    }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading device ID", e)
            }
        }

        // Load cylinder configuration
        viewModelScope.launch {
            try {
                preferences.tareWeight.collect { tare ->
                    Log.d(TAG, "Tare weight loaded: $tare")
                    _uiState.update { it.copy(tareWeight = tare.toString()) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading tare weight", e)
            }
        }

        viewModelScope.launch {
            try {
                preferences.netCapacity.collect { net ->
                    Log.d(TAG, "Net capacity loaded: $net")
                    _uiState.update { it.copy(netCapacity = net.toString()) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading net capacity", e)
            }
        }

        // Load WiFi configuration
        viewModelScope.launch {
            try {
                preferences.wifiSsid.collect { ssid ->
                    Log.d(TAG, "WiFi SSID loaded: $ssid")
                    _uiState.update { it.copy(wifiSsid = ssid ?: "") }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading WiFi SSID", e)
            }
        }

        viewModelScope.launch {
            try {
                preferences.wifiPassword.collect { password ->
                    Log.d(TAG, "WiFi password loaded: ${if (password != null) "****" else "null"}")
                    _uiState.update { it.copy(wifiPassword = password ?: "") }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading WiFi password", e)
            }
        }

        // Load emergency email
        viewModelScope.launch {
            try {
                preferences.emergencyEmail.collect { email ->
                    Log.d(TAG, "Emergency email loaded: $email")
                    _uiState.update { it.copy(emergencyEmail = email ?: "") }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading emergency email", e)
            }
        }

        // Mark loading as complete after a short delay to allow flows to emit
        viewModelScope.launch {
            kotlinx.coroutines.delay(500)
            _uiState.update { it.copy(isLoading = false) }
            Log.d(TAG, "All values loaded, isLoading = false")
        }
    }

    // --- UPDATE METHODS (match SettingsScreen calls) ---

    fun updateCylinderState(tareWeight: String, netCapacity: String) {
        _uiState.update { it.copy(
            tareWeight = tareWeight,
            netCapacity = netCapacity,
            errorMessage = null,
            saveSuccess = false
        )}
    }

    fun updateNetworkState(ssid: String, password: String, email: String) {
        _uiState.update { it.copy(
            wifiSsid = ssid,
            wifiPassword = password,
            emergencyEmail = email,
            errorMessage = null,
            saveSuccess = false
        )}
    }

    // --- SAVE SETTINGS ---

    fun saveSettings() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, saveSuccess = false) }

            try {
                val state = _uiState.value

                // ==========================================
                // VALIDATE & SAVE CYLINDER CONFIGURATION
                // ==========================================
                val tare = state.tareWeight.toFloatOrNull()
                val capacity = state.netCapacity.toFloatOrNull()

                if (tare == null || tare <= 0) {
                    _uiState.update { it.copy(
                        isLoading = false,
                        errorMessage = "Invalid tare weight"
                    )}
                    return@launch
                }

                if (capacity == null || capacity <= 0) {
                    _uiState.update { it.copy(
                        isLoading = false,
                        errorMessage = "Invalid net capacity"
                    )}
                    return@launch
                }

                // Save cylinder configuration to local storage
                try {
                    repository.saveCylinderConfig(tare, capacity)
                    Log.d(TAG, "✓ Cylinder config saved: tare=$tare, net=$capacity")
                } catch (e: Exception) {
                    Log.e(TAG, "Error saving cylinder config", e)
                    _uiState.update { it.copy(
                        isLoading = false,
                        errorMessage = "Failed to save cylinder configuration"
                    )}
                    return@launch
                }

                // ==========================================
                // VALIDATE & SAVE EMAIL
                // ==========================================
                if (state.emergencyEmail.isNotBlank()) {
                    if (!android.util.Patterns.EMAIL_ADDRESS.matcher(state.emergencyEmail).matches()) {
                        _uiState.update { it.copy(
                            isLoading = false,
                            errorMessage = "Invalid email address"
                        )}
                        return@launch
                    }

                    // Save email to Firebase and local storage
                    try {
                        repository.saveEmergencyEmail(state.emergencyEmail)
                        Log.d(TAG, "✓ Emergency email saved: ${state.emergencyEmail}")
                    } catch (e: Exception) {
                        Log.e(TAG, "Error saving email", e)
                        // Don't fail the whole save for email error
                    }
                }

                // ==========================================
                // SAVE & SEND WIFI CREDENTIALS
                // ==========================================
                if (state.wifiSsid.isNotBlank()) {
                    try {
                        // Save WiFi config locally first
                        repository.saveWifiConfig(state.wifiSsid, state.wifiPassword)
                        Log.d(TAG, "✓ WiFi config saved locally")

                        // Send WiFi credentials to device via BLE
                        repository.updateWifiCredentials(state.wifiSsid, state.wifiPassword)
                        Log.d(TAG, "✓ WiFi credentials sent to device")
                    } catch (e: Exception) {
                        Log.e(TAG, "Error with WiFi config", e)
                        // Don't fail the whole save for WiFi error
                    }
                }

                Log.d(TAG, "Settings saved successfully")
                _uiState.update { it.copy(isLoading = false, saveSuccess = true) }

            } catch (e: Exception) {
                Log.e(TAG, "Error saving settings", e)
                _uiState.update { it.copy(
                    isLoading = false,
                    errorMessage = "Failed to save settings: ${e.message}"
                )}
            }
        }
    }

    // --- TARE COMMAND ---

    fun sendTareCommand() {
        Log.d(TAG, "Sending tare command")
        repository.tareScale()
    }

    // --- CLEAR MESSAGES ---

    fun clearMessages() {
        _uiState.update { it.copy(errorMessage = null, saveSuccess = false) }
    }
}