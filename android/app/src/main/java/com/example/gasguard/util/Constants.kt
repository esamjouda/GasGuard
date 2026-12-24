package com.example.gasguard.util

/**
 * Constants - Updated for Firebase AI Logic
 *
 * NOTE: GEMINI_API_KEY has been removed!
 * Firebase AI Logic handles API keys securely on the server side.
 * Your API key is managed in Firebase Console, not in your app code.
 */
object Constants {
    // DataStore Keys
    const val PREF_NAME = "gasguard_prefs"
    const val KEY_TARE_WEIGHT = "tare_weight"
    const val KEY_CYLINDER_WEIGHT = "cylinder_weight"
    const val KEY_NET_CAPACITY = "net_capacity"

    // BLE Service & Characteristic UUIDs (Must match Firmware/BleService.h)
    const val SERVICE_UUID = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
    const val CHAR_WEIGHT_UUID = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
    const val CHAR_GAS_UUID = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"
    const val CHAR_STATUS_UUID = "6E400004-B5A3-F393-E0A9-E50E24DCCA9E"
    const val CHAR_COMMAND_UUID = "6E400005-B5A3-F393-E0A9-E50E24DCCA9E"
    const val CHAR_HISTORY_UUID = "6E400006-B5A3-F393-E0A9-E50E24DCCA9E"
    const val CHAR_DEVICE_ID_UUID = "6E400007-B5A3-F393-E0A9-E50E24DCCA9E"

    // NOTE: No more GEMINI_API_KEY here!
    // Firebase AI Logic handles API authentication securely.
}