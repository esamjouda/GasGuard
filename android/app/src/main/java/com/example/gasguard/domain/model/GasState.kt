package com.example.gasguard.domain.model

/**
 * GasState - Fixed Version
 *
 * FIX: UNKNOWN now displays "Initializing..." instead of "Connecting..."
 * This prevents confusion when the device is connected but status not yet received
 */
enum class GasState(val id: Int, val displayName: String) {
    UNKNOWN(0, "Initializing..."),
    IDLE(1, "Safe"),
    COOKING(2, "Cooking"),
    REFILL(5, "Refilling"),
    LEAK(6, "🚨 LEAK ALERT");

    companion object {
        fun fromId(id: Int): GasState {
            return when (id) {
                0 -> UNKNOWN
                1 -> IDLE
                2, 3, 4 -> COOKING // Firmware states 2, 3, 4 all map to COOKING
                5 -> REFILL
                6 -> LEAK
                else -> IDLE // FIX: Default to IDLE instead of UNKNOWN
            }
        }
    }
}
