package com.example.gasguard.data.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import com.example.gasguard.data.local.datastore.AppPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.*
import java.util.concurrent.LinkedBlockingQueue
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GasBleManager - Enhanced Version with Persistent Reconnection
 *
 * KEY FEATURES:
 * 1. Device ID extracted from BLE device NAME during scanning (reliable)
 * 2. BLE device address persisted to DataStore for reconnection
 * 3. Auto-reconnect on unexpected disconnection (up to 5 retries)
 * 4. Manual reconnect using stored address
 * 5. Connection health monitoring
 *
 * The firmware advertises with name "GasGuard_XXXXXXXXXXXX" where XX... is the MAC-based ID.
 */

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED
}

@Singleton
@SuppressLint("MissingPermission")
class GasBleManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appPreferences: AppPreferences
) {
    companion object {
        private const val TAG = "GasBleManager"
        private const val SCAN_TIMEOUT = 15000L
        private const val OPERATION_TIMEOUT = 3000L
        private const val DATA_STALE_THRESHOLD = 15000L
        private const val MAX_AUTO_RETRY = 5
        private const val RETRY_DELAY_BASE = 2000L
    }

    private val bluetoothAdapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var bluetoothGatt: BluetoothGatt? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bleScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // --- STATE FLOWS ---
    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _weightFlow = MutableStateFlow(0f)
    val weightFlow: StateFlow<Float> = _weightFlow.asStateFlow()

    private val _gasFlow = MutableStateFlow(0)
    val gasFlow: StateFlow<Int> = _gasFlow.asStateFlow()

    private val _statusFlow = MutableStateFlow(0)
    val statusFlow: StateFlow<Int> = _statusFlow.asStateFlow()

    private val _deviceIdFlow = MutableStateFlow<String?>(null)
    val deviceIdFlow: StateFlow<String?> = _deviceIdFlow.asStateFlow()

    // --- RECONNECTION STATE (NEW) ---
    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting: StateFlow<Boolean> = _isReconnecting.asStateFlow()

    private val _reconnectAttempt = MutableStateFlow(0)
    val reconnectAttempt: StateFlow<Int> = _reconnectAttempt.asStateFlow()

    // --- INTERNAL STATE ---
    private var targetDeviceAddress: String? = null
    private var isUserDisconnect = false
    private var retryCount = 0
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var lastDataReceivedTime = 0L

    // --- BLE OPERATION QUEUE ---
    private val operationQueue = LinkedBlockingQueue<() -> Unit>()
    private var isOperationInProgress = false

    init {
        // Load saved device address on init
        bleScope.launch {
            val savedAddress = appPreferences.getBleDeviceAddressDirect()
            if (!savedAddress.isNullOrEmpty()) {
                Log.d(TAG, "Loaded saved BLE address: $savedAddress")
                targetDeviceAddress = savedAddress
            }
        }
    }

    fun isConnectionHealthy(): Boolean {
        if (_connectionState.value != ConnectionState.CONNECTED) return false
        if (lastDataReceivedTime == 0L) return true
        return (System.currentTimeMillis() - lastDataReceivedTime) < DATA_STALE_THRESHOLD
    }

    /**
     * Check if we have a saved device address for reconnection
     */
    fun hasSavedDevice(): Boolean {
        return !targetDeviceAddress.isNullOrEmpty()
    }

    /**
     * Get the saved device address
     */
    fun getSavedDeviceAddress(): String? {
        return targetDeviceAddress
    }

    private fun enqueueOperation(operation: () -> Unit) {
        operationQueue.offer(operation)
        processNextOperation()
    }

    private fun processNextOperation() {
        synchronized(this) {
            if (isOperationInProgress) return
            val operation = operationQueue.poll() ?: return
            isOperationInProgress = true

            mainHandler.post {
                try {
                    operation()
                } catch (e: Exception) {
                    Log.e(TAG, "Operation failed", e)
                    operationComplete()
                }
            }

            mainHandler.postDelayed({
                if (isOperationInProgress) {
                    operationComplete()
                }
            }, OPERATION_TIMEOUT)
        }
    }

    private fun operationComplete() {
        synchronized(this) {
            isOperationInProgress = false
        }
        mainHandler.postDelayed({ processNextOperation() }, 50)
    }

    // --- SCANNING ---
    fun startScan(onDeviceFound: (BluetoothDevice) -> Unit) {
        Log.d(TAG, "Starting BLE scan...")

        scanner = bluetoothAdapter?.bluetoothLeScanner
        if (scanner == null) {
            Log.e(TAG, "BLE Scanner is null")
            return
        }

        scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                val name = device.name ?: return

                Log.d(TAG, "Found: $name (${device.address})")

                // FIX: Device name IS the Device ID (firmware now advertises as "GasGuard_XXXX")
                if (name.startsWith("GasGuard_")) {
                    Log.d(TAG, "")
                    Log.d(TAG, "★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★")
                    Log.d(TAG, "★ DEVICE FOUND: $name")
                    Log.d(TAG, "★ Address: ${device.address}")
                    Log.d(TAG, "★ Device ID extracted from BLE name!")
                    Log.d(TAG, "★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★★")
                    Log.d(TAG, "")

                    // The device name IS the Device ID!
                    _deviceIdFlow.value = name

                    // Save immediately (both device ID and BLE address)
                    bleScope.launch {
                        try {
                            appPreferences.saveDeviceId(name)
                            appPreferences.saveBleDeviceInfo(device.address, name)
                            Log.d(TAG, "✓ Device ID and BLE address saved")
                        } catch (e: Exception) {
                            Log.e(TAG, "Error saving device info", e)
                        }
                    }

                    stopScan()
                    onDeviceFound(device)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.e(TAG, "Scan failed: $errorCode")
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        val filters = listOf(
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(GattAttributes.SERVICE_UUID))
                .build()
        )

        try {
            scanner?.startScan(filters, settings, scanCallback)
            mainHandler.postDelayed({
                if (scanCallback != null) {
                    Log.d(TAG, "Scan timeout")
                    stopScan()
                }
            }, SCAN_TIMEOUT)
        } catch (e: Exception) {
            Log.e(TAG, "startScan failed", e)
        }
    }

    fun stopScan() {
        try {
            scanCallback?.let { scanner?.stopScan(it) }
        } catch (e: Exception) {
            Log.e(TAG, "stopScan error", e)
        }
        scanCallback = null
    }

    // --- CONNECTION ---
    fun connect(deviceAddress: String) {
        Log.d(TAG, "=== CONNECT: $deviceAddress ===")
        Log.d(TAG, "Device ID already known from scan: ${_deviceIdFlow.value}")

        isUserDisconnect = false
        targetDeviceAddress = deviceAddress
        retryCount = 0
        lastDataReceivedTime = 0L
        _isReconnecting.value = false
        _reconnectAttempt.value = 0

        operationQueue.clear()
        isOperationInProgress = false

        // Save the address for future reconnection
        bleScope.launch {
            try {
                appPreferences.saveBleDeviceInfo(deviceAddress, _deviceIdFlow.value)
                Log.d(TAG, "BLE address saved for reconnection: $deviceAddress")
            } catch (e: Exception) {
                Log.e(TAG, "Error saving BLE address", e)
            }
        }

        performConnect(deviceAddress)
    }

    /**
     * Reconnect using saved device address.
     * Call this when the device disconnects unexpectedly or when user taps reconnect.
     * @return true if reconnection was initiated, false if no saved address
     */
    fun reconnect(): Boolean {
        val address = targetDeviceAddress
        if (address.isNullOrEmpty()) {
            Log.w(TAG, "No saved device address for reconnection")
            // Try to load from preferences
            bleScope.launch {
                val savedAddress = appPreferences.getBleDeviceAddressDirect()
                if (!savedAddress.isNullOrEmpty()) {
                    Log.d(TAG, "Found saved address in preferences: $savedAddress")
                    targetDeviceAddress = savedAddress
                    mainHandler.post { reconnect() }
                }
            }
            return false
        }

        if (_connectionState.value == ConnectionState.CONNECTED) {
            Log.d(TAG, "Already connected, ignoring reconnect")
            return true
        }

        if (_connectionState.value == ConnectionState.CONNECTING) {
            Log.d(TAG, "Already connecting, ignoring reconnect")
            return true
        }

        Log.d(TAG, "=== RECONNECTING to: $address ===")
        isUserDisconnect = false
        retryCount = 0
        _isReconnecting.value = true
        _reconnectAttempt.value = 1

        performConnect(address)
        return true
    }

    private fun performConnect(deviceAddress: String) {
        try {
            val device = bluetoothAdapter?.getRemoteDevice(deviceAddress)
            if (device == null) {
                Log.e(TAG, "Could not get remote device")
                _connectionState.value = ConnectionState.DISCONNECTED
                _isReconnecting.value = false
                return
            }

            _connectionState.value = ConnectionState.CONNECTING

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (androidx.core.content.ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.BLUETOOTH_CONNECT
                    ) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    Log.e(TAG, "Missing BLUETOOTH_CONNECT permission")
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _isReconnecting.value = false
                    return
                }
            }

            bluetoothGatt?.let {
                try {
                    it.disconnect()
                    it.close()
                } catch (e: Exception) { }
            }
            bluetoothGatt = null

            mainHandler.postDelayed({
                try {
                    bluetoothGatt = device.connectGatt(
                        context, false, gattCallback, BluetoothDevice.TRANSPORT_LE
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "connectGatt failed", e)
                    _connectionState.value = ConnectionState.DISCONNECTED
                    _isReconnecting.value = false
                }
            }, 300)

        } catch (e: Exception) {
            Log.e(TAG, "Connection error", e)
            _connectionState.value = ConnectionState.DISCONNECTED
            _isReconnecting.value = false
        }
    }

    fun disconnect() {
        Log.d(TAG, "disconnect() - user initiated")
        isUserDisconnect = true
        _isReconnecting.value = false
        _reconnectAttempt.value = 0
        operationQueue.clear()
        isOperationInProgress = false

        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (e: Exception) { }

        bluetoothGatt = null
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    /**
     * Full disconnect that also clears saved device info.
     * Use when user wants to pair with a different device.
     */
    fun disconnectAndForget() {
        Log.d(TAG, "disconnectAndForget() - clearing saved device")
        disconnect()
        targetDeviceAddress = null
        bleScope.launch {
            appPreferences.clearBleDeviceInfo()
        }
    }

    private fun handleDisconnection() {
        Log.d(TAG, "handleDisconnection() - isUserDisconnect=$isUserDisconnect, retryCount=$retryCount")

        operationQueue.clear()
        isOperationInProgress = false

        try {
            bluetoothGatt?.close()
        } catch (e: Exception) { }

        bluetoothGatt = null
        _connectionState.value = ConnectionState.DISCONNECTED

        // Auto-reconnect if not user-initiated disconnect
        if (!isUserDisconnect && retryCount < MAX_AUTO_RETRY) {
            retryCount++
            _isReconnecting.value = true
            _reconnectAttempt.value = retryCount

            val delay = RETRY_DELAY_BASE * retryCount
            Log.d(TAG, "⟳ Auto-reconnect attempt #$retryCount in ${delay}ms...")

            mainHandler.postDelayed({
                targetDeviceAddress?.let { address ->
                    if (_connectionState.value == ConnectionState.DISCONNECTED) {
                        Log.d(TAG, "Executing auto-reconnect to: $address")
                        performConnect(address)
                    }
                }
            }, delay)
        } else {
            _isReconnecting.value = false
            _reconnectAttempt.value = 0

            if (retryCount >= MAX_AUTO_RETRY) {
                Log.w(TAG, "Max auto-reconnect attempts reached ($MAX_AUTO_RETRY)")
            }
        }
    }

    // --- GATT CALLBACK ---
    private val gattCallback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "onConnectionStateChange: status=$status, newState=$newState")

            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.d(TAG, "GATT connected")
                    retryCount = 0
                    _isReconnecting.value = false
                    _reconnectAttempt.value = 0

                    mainHandler.postDelayed({
                        try {
                            gatt.discoverServices()
                        } catch (e: Exception) {
                            handleDisconnection()
                        }
                    }, 600)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    handleDisconnection()
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            Log.d(TAG, "onServicesDiscovered: status=$status")

            if (status == BluetoothGatt.GATT_SUCCESS) {
                val service = gatt.getService(GattAttributes.SERVICE_UUID)
                if (service != null) {
                    Log.d(TAG, "GasGuard service found")
                    mainHandler.postDelayed({
                        try {
                            gatt.requestMtu(256)
                        } catch (e: Exception) {
                            setupNotifications(gatt)
                        }
                    }, 200)
                } else {
                    Log.e(TAG, "Service NOT found")
                    handleDisconnection()
                }
            } else {
                handleDisconnection()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            Log.d(TAG, "MTU: $mtu")
            setupNotifications(gatt)
        }

        // Notification callback (new API - Android 13+)
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotification(characteristic.uuid, value)
        }

        // Notification callback (legacy API - Android 12 and below)
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            @Suppress("DEPRECATION")
            handleNotification(characteristic.uuid, characteristic.value ?: ByteArray(0))
        }

        private fun handleNotification(uuid: UUID, value: ByteArray) {
            if (value.isEmpty()) return
            lastDataReceivedTime = System.currentTimeMillis()

            val strValue = try { String(value, Charsets.UTF_8).trim() } catch (e: Exception) { "" }

            when (uuid) {
                GattAttributes.UUID_WEIGHT -> {
                    strValue.toFloatOrNull()?.let { _weightFlow.value = it }
                }
                GattAttributes.UUID_GAS -> {
                    strValue.toIntOrNull()?.let { _gasFlow.value = it }
                }
                GattAttributes.UUID_STATUS -> {
                    if (value.isNotEmpty()) {
                        _statusFlow.value = value[0].toInt() and 0xFF
                    }
                }
                GattAttributes.UUID_DEVICE_ID -> {
                    // Backup: if we somehow get Device ID via notification
                    if (strValue.startsWith("GasGuard") && _deviceIdFlow.value == null) {
                        Log.d(TAG, "Device ID from notification (backup): $strValue")
                        _deviceIdFlow.value = strValue
                        bleScope.launch {
                            appPreferences.saveDeviceId(strValue)
                        }
                    }
                }
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            Log.d(TAG, "Descriptor write: status=$status")
            operationComplete()
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            operationComplete()
        }
    }

    // --- SETUP NOTIFICATIONS ---
    private fun setupNotifications(gatt: BluetoothGatt) {
        Log.d(TAG, "=== SETUP NOTIFICATIONS ===")
        Log.d(TAG, "Device ID (from scan): ${_deviceIdFlow.value}")

        val service = gatt.getService(GattAttributes.SERVICE_UUID) ?: run {
            handleDisconnection()
            return
        }

        // Enable notifications for data characteristics
        listOf(
            GattAttributes.UUID_WEIGHT to "Weight",
            GattAttributes.UUID_GAS to "Gas",
            GattAttributes.UUID_STATUS to "Status"
        ).forEach { (uuid, name) ->
            enqueueOperation {
                enableNotificationSafe(gatt, service, uuid, name)
            }
        }

        // Transition to CONNECTED after setup
        // We already have Device ID from the scan - no need to wait for reads!
        mainHandler.postDelayed({
            if (_connectionState.value == ConnectionState.CONNECTING) {
                Log.d(TAG, "")
                Log.d(TAG, "========================================")
                Log.d(TAG, "SETUP COMPLETE!")
                Log.d(TAG, "Device ID: ${_deviceIdFlow.value}")
                Log.d(TAG, "========================================")

                _connectionState.value = ConnectionState.CONNECTED
                lastDataReceivedTime = System.currentTimeMillis()
            }
        }, 3000)
    }

    private fun enableNotificationSafe(
        gatt: BluetoothGatt,
        service: BluetoothGattService,
        uuid: UUID,
        name: String
    ) {
        try {
            val char = service.getCharacteristic(uuid) ?: run {
                operationComplete()
                return
            }

            gatt.setCharacteristicNotification(char, true)

            val descriptor = char.getDescriptor(GattAttributes.CCCD) ?: run {
                operationComplete()
                return
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val result = gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                if (result != BluetoothStatusCodes.SUCCESS) {
                    operationComplete()
                }
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                if (!gatt.writeDescriptor(descriptor)) {
                    operationComplete()
                }
            }
        } catch (e: Exception) {
            operationComplete()
        }
    }

    // --- COMMANDS ---
    fun sendCommand(command: String) {
        val gatt = bluetoothGatt ?: return

        enqueueOperation {
            try {
                val service = gatt.getService(GattAttributes.SERVICE_UUID)
                val char = service?.getCharacteristic(GattAttributes.UUID_COMMAND)

                if (char == null) {
                    operationComplete()
                    return@enqueueOperation
                }

                val data = command.toByteArray(Charsets.UTF_8)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val result = gatt.writeCharacteristic(
                        char, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    )
                    if (result != BluetoothStatusCodes.SUCCESS) {
                        operationComplete()
                    }
                } else {
                    @Suppress("DEPRECATION")
                    char.value = data
                    @Suppress("DEPRECATION")
                    char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    @Suppress("DEPRECATION")
                    if (!gatt.writeCharacteristic(char)) {
                        operationComplete()
                    }
                }

                Log.d(TAG, "Command sent: ${if (command.startsWith("PROV:")) "PROV:<redacted>" else command}")
            } catch (e: Exception) {
                operationComplete()
            }
        }
    }

    fun acknowledgeAlarm() = sendCommand("ACK")

    fun requestDeviceId() {
        // Device ID is already available from scan
        Log.d(TAG, "requestDeviceId() - already have from scan: ${_deviceIdFlow.value}")
    }
}
