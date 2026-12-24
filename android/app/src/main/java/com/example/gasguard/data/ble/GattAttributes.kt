package com.example.gasguard.data.ble

import com.example.gasguard.util.Constants
import java.util.UUID

/**
 * GattAttributes - BLE GATT Attribute Definitions
 *
 * Provides UUID objects for efficient comparison in BLE operations.
 * All UUIDs must match the firmware definitions in BleService.h
 */
object GattAttributes {
    // Convert Strings to UUID objects for efficient comparison
    val SERVICE_UUID: UUID = UUID.fromString(Constants.SERVICE_UUID)

    val UUID_WEIGHT: UUID = UUID.fromString(Constants.CHAR_WEIGHT_UUID)
    val UUID_GAS: UUID = UUID.fromString(Constants.CHAR_GAS_UUID)
    val UUID_STATUS: UUID = UUID.fromString(Constants.CHAR_STATUS_UUID)
    val UUID_COMMAND: UUID = UUID.fromString(Constants.CHAR_COMMAND_UUID)
    val UUID_HISTORY: UUID = UUID.fromString(Constants.CHAR_HISTORY_UUID)
    // FIX: Added Device ID characteristic UUID
    val UUID_DEVICE_ID: UUID = UUID.fromString(Constants.CHAR_DEVICE_ID_UUID)

    // Descriptors (Standard BLE UUIDs)
    val CLIENT_CHARACTERISTIC_CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    // Alias for compatibility
    val CCCD: UUID = CLIENT_CHARACTERISTIC_CONFIG

    // Helper to check if a UUID belongs to GasGuard
    fun isGasGuardService(uuid: UUID): Boolean {
        return SERVICE_UUID == uuid
    }
}
