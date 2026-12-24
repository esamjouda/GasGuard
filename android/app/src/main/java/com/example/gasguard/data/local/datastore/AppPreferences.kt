package com.example.gasguard.data.local.datastore

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AppPreferences - Enhanced Version with BLE Address Persistence
 *
 * KEY FEATURES:
 * 1. Error handling on all Flow operations
 * 2. Verbose logging for debugging
 * 3. Clear documentation
 * 4. Added cylinder configuration storage (tare weight, net capacity)
 * 5. Added WiFi credentials storage (SSID, password)
 * 6. NEW: BLE device address persistence for auto-reconnect
 */

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "gasguard_prefs")

@Singleton
class AppPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "AppPreferences"

        // Keys - Device
        private val KEY_DEVICE_ID = stringPreferencesKey("device_id")
        private val KEY_LAST_KNOWN_DEVICE_ID = stringPreferencesKey("last_known_device_id")
        private val KEY_SETUP_COMPLETE = booleanPreferencesKey("setup_complete")

        // Keys - BLE Connection (NEW)
        private val KEY_BLE_DEVICE_ADDRESS = stringPreferencesKey("ble_device_address")
        private val KEY_BLE_DEVICE_NAME = stringPreferencesKey("ble_device_name")

        // Keys - Emergency Contact
        private val KEY_EMERGENCY_EMAIL = stringPreferencesKey("emergency_email")

        // Keys - Cylinder Configuration
        private val KEY_TARE_WEIGHT = floatPreferencesKey("tare_weight")
        private val KEY_NET_CAPACITY = floatPreferencesKey("net_capacity")

        // Keys - WiFi Configuration
        private val KEY_WIFI_SSID = stringPreferencesKey("wifi_ssid")
        private val KEY_WIFI_PASSWORD = stringPreferencesKey("wifi_password")

        // Default values for cylinder
        const val DEFAULT_TARE_WEIGHT = 14.5f
        const val DEFAULT_NET_CAPACITY = 14.2f
    }

    // ==========================================
    // DEVICE ID
    // ==========================================

    /**
     * Flow of the current device ID.
     * Emits null if no device ID is set.
     */
    val deviceId: Flow<String?> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading device ID", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val id = preferences[KEY_DEVICE_ID]
            Log.v(TAG, "deviceId Flow emit: $id")
            id
        }

    /**
     * Save the device ID.
     * This is the primary device ID used throughout the app.
     */
    suspend fun saveDeviceId(deviceId: String) {
        Log.d(TAG, "saveDeviceId called with: $deviceId")

        if (deviceId.isBlank()) {
            Log.w(TAG, "Attempted to save blank device ID - ignoring")
            return
        }

        try {
            context.dataStore.edit { preferences ->
                preferences[KEY_DEVICE_ID] = deviceId
                preferences[KEY_LAST_KNOWN_DEVICE_ID] = deviceId
                Log.d(TAG, "Device ID saved to DataStore: $deviceId")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving device ID", e)
            throw e
        }
    }

    /**
     * Save as last known device ID (backup).
     */
    suspend fun saveLastKnownDeviceId(deviceId: String) {
        if (deviceId.isBlank()) return

        try {
            context.dataStore.edit { preferences ->
                preferences[KEY_LAST_KNOWN_DEVICE_ID] = deviceId
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving last known device ID", e)
        }
    }

    /**
     * Get the last known device ID (fallback).
     */
    val lastKnownDeviceId: Flow<String?> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading last known device ID", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            preferences[KEY_LAST_KNOWN_DEVICE_ID]
        }

    // ==========================================
    // BLE DEVICE ADDRESS (NEW)
    // ==========================================

    /**
     * Flow of the saved BLE device MAC address.
     * Used for auto-reconnect functionality.
     */
    val bleDeviceAddress: Flow<String?> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading BLE device address", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val address = preferences[KEY_BLE_DEVICE_ADDRESS]
            Log.v(TAG, "bleDeviceAddress Flow emit: $address")
            address
        }

    /**
     * Flow of the saved BLE device name.
     */
    val bleDeviceName: Flow<String?> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading BLE device name", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            preferences[KEY_BLE_DEVICE_NAME]
        }

    /**
     * Save BLE device connection info for auto-reconnect.
     * @param address MAC address of the BLE device
     * @param name Name of the BLE device (optional)
     */
    suspend fun saveBleDeviceInfo(address: String, name: String? = null) {
        Log.d(TAG, "Saving BLE device info: address=$address, name=$name")

        if (address.isBlank()) {
            Log.w(TAG, "Attempted to save blank BLE address - ignoring")
            return
        }

        try {
            context.dataStore.edit { preferences ->
                preferences[KEY_BLE_DEVICE_ADDRESS] = address
                name?.let { preferences[KEY_BLE_DEVICE_NAME] = it }
                Log.d(TAG, "BLE device info saved to DataStore")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving BLE device info", e)
            throw e
        }
    }

    /**
     * Get BLE device address synchronously (for reconnect logic).
     */
    suspend fun getBleDeviceAddressDirect(): String? {
        return try {
            context.dataStore.data.first()[KEY_BLE_DEVICE_ADDRESS]
        } catch (e: Exception) {
            Log.e(TAG, "Error getting BLE device address directly", e)
            null
        }
    }

    /**
     * Clear BLE device info (for manual disconnect or device change).
     */
    suspend fun clearBleDeviceInfo() {
        Log.d(TAG, "Clearing BLE device info")
        try {
            context.dataStore.edit { preferences ->
                preferences.remove(KEY_BLE_DEVICE_ADDRESS)
                preferences.remove(KEY_BLE_DEVICE_NAME)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing BLE device info", e)
        }
    }

    // ==========================================
    // EMERGENCY EMAIL
    // ==========================================

    val emergencyEmail: Flow<String?> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading emergency email", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            preferences[KEY_EMERGENCY_EMAIL]
        }

    suspend fun saveEmergencyEmail(email: String) {
        Log.d(TAG, "Saving emergency email: $email")
        try {
            context.dataStore.edit { preferences ->
                preferences[KEY_EMERGENCY_EMAIL] = email
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving emergency email", e)
            throw e
        }
    }

    // ==========================================
    // SETUP STATUS
    // ==========================================

    val isSetupComplete: Flow<Boolean> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading setup status", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            preferences[KEY_SETUP_COMPLETE] ?: false
        }

    suspend fun setSetupComplete(complete: Boolean) {
        Log.d(TAG, "Setting setup complete: $complete")
        try {
            context.dataStore.edit { preferences ->
                preferences[KEY_SETUP_COMPLETE] = complete
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving setup status", e)
            throw e
        }
    }

    // ==========================================
    // CYLINDER CONFIGURATION
    // ==========================================

    /**
     * Flow of the tare weight (empty cylinder weight in kg).
     * Returns default value if not set.
     */
    val tareWeight: Flow<Float> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading tare weight", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val weight = preferences[KEY_TARE_WEIGHT] ?: DEFAULT_TARE_WEIGHT
            Log.v(TAG, "tareWeight Flow emit: $weight")
            weight
        }

    /**
     * Flow of the net capacity (maximum gas weight in kg).
     * Returns default value if not set.
     */
    val netCapacity: Flow<Float> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading net capacity", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val capacity = preferences[KEY_NET_CAPACITY] ?: DEFAULT_NET_CAPACITY
            Log.v(TAG, "netCapacity Flow emit: $capacity")
            capacity
        }

    /**
     * Save cylinder configuration.
     * @param tareWeight Empty cylinder weight in kg
     * @param netCapacity Maximum gas weight in kg
     */
    suspend fun saveCylinderConfig(tareWeight: Float, netCapacity: Float) {
        Log.d(TAG, "Saving cylinder config: tare=$tareWeight, net=$netCapacity")

        if (tareWeight <= 0) {
            Log.w(TAG, "Invalid tare weight: $tareWeight")
            return
        }
        if (netCapacity <= 0) {
            Log.w(TAG, "Invalid net capacity: $netCapacity")
            return
        }

        try {
            context.dataStore.edit { preferences ->
                preferences[KEY_TARE_WEIGHT] = tareWeight
                preferences[KEY_NET_CAPACITY] = netCapacity
                Log.d(TAG, "Cylinder config saved to DataStore")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving cylinder config", e)
            throw e
        }
    }

    // ==========================================
    // WIFI CONFIGURATION
    // ==========================================

    /**
     * Flow of the saved WiFi SSID.
     * Emits null if not set.
     */
    val wifiSsid: Flow<String?> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading WiFi SSID", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val ssid = preferences[KEY_WIFI_SSID]
            Log.v(TAG, "wifiSsid Flow emit: $ssid")
            ssid
        }

    /**
     * Flow of the saved WiFi password.
     * Emits null if not set.
     */
    val wifiPassword: Flow<String?> = context.dataStore.data
        .catch { exception ->
            Log.e(TAG, "Error reading WiFi password", exception)
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val password = preferences[KEY_WIFI_PASSWORD]
            Log.v(TAG, "wifiPassword Flow emit: ${if (password != null) "****" else "null"}")
            password
        }

    /**
     * Save WiFi configuration.
     * @param ssid WiFi network name
     * @param password WiFi password
     */
    suspend fun saveWifiConfig(ssid: String, password: String) {
        Log.d(TAG, "Saving WiFi config: ssid=$ssid, password=****")

        try {
            context.dataStore.edit { preferences ->
                preferences[KEY_WIFI_SSID] = ssid
                preferences[KEY_WIFI_PASSWORD] = password
                Log.d(TAG, "WiFi config saved to DataStore")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error saving WiFi config", e)
            throw e
        }
    }

    // ==========================================
    // CLEAR ALL
    // ==========================================

    /**
     * Clear all preferences. Use with caution!
     */
    suspend fun clearAll() {
        Log.w(TAG, "Clearing ALL preferences!")
        try {
            context.dataStore.edit { preferences ->
                preferences.clear()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error clearing preferences", e)
            throw e
        }
    }
}
