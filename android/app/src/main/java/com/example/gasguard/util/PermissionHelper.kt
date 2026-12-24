package com.example.gasguard.util

import android.Manifest
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.MultiplePermissionsState
import com.google.accompanist.permissions.rememberMultiplePermissionsState

object PermissionHelper {

    // 1. Determine which permissions are needed based on Android Version
    val requiredBluetoothPermissions: List<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ (Modern)
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            // Android 11 and below (Legacy)
            // We need Fine Location to find BLE devices
            listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN
            )
        }
}

/**
 * A Composable Wrapper that automatically requests permissions when the screen opens.
 * Usage:
 * PermissionGuard(
 * onGranted = { Text("Scanning...") },
 * onDenied = { Text("We need permission to connect.") }
 * )
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun PermissionGuard(
    onGranted: @Composable () -> Unit,
    onDenied: @Composable (text: String) -> Unit
) {
    val permissionsState = rememberMultiplePermissionsState(
        permissions = PermissionHelper.requiredBluetoothPermissions
    )

    // Automatically launch request on first composition
    LaunchedEffect(Unit) {
        if (!permissionsState.allPermissionsGranted) {
            permissionsState.launchMultiplePermissionRequest()
        }
    }

    if (permissionsState.allPermissionsGranted) {
        onGranted()
    } else {
        // Provide a rationale message based on the status
        val text = if (permissionsState.shouldShowRationale) {
            "GasGuard needs Bluetooth access to connect to your safety device. Please grant the permission."
        } else {
            "Bluetooth permission is required. Please enable it in Settings."
        }
        onDenied(text)
    }
}