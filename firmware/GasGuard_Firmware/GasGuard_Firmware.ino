/**
 * GasGuard Firmware - On-Demand Firebase Connection v3
 * 
 * CRITICAL FIX: Added warmup protection to prevent false alarms
 * 
 * KEY CHANGE: Firebase connects ONLY when needed, then disconnects.
 * This prevents stale SSL connections that cause crashes.
 * 
 * Architecture:
 * - WiFi: Always connected (ready to go)
 * - Firebase: Disconnected by default
 * - On LEAK: Connect -> Write -> Poll for ACK -> Disconnect
 * - On cooking session end: Connect -> Write -> Disconnect
 * 
 * Benefits:
 * - No stale SSL connections
 * - More free heap when idle
 * - Fresh connection for critical writes
 * - More reliable leak notifications
 * 
 * WARMUP FIX (v3.1):
 * - No leak detection during first 60 seconds
 * - StateMachine receives 0 for gas during warmup
 * - BLE sends actual reading but with warmup flag consideration
 * - Serial debug shows warmup status
 */

#include <Arduino.h>
#include <WiFi.h>
#include <Firebase_ESP_Client.h> 
#include <time.h> 

#include "Config.h"
#include "ScaleManager.h"
#include "GasSensor.h"
#include "BleService.h"
#include "StorageMgr.h"
#include "StateMachine.h"

// Provide the token generation process info
#include "addons/TokenHelper.h"
// Provide the RTDB payload printing info (optional)
#include "addons/RTDBHelper.h"

ScaleManager scale;
GasSensor    gasSensor;
BleService   bleService;
StorageMgr   storage;
StateMachine machine;

FirebaseData fbDO;
FirebaseAuth auth;
FirebaseConfig config;

// --- STATE TRACKING ---
String dbRoot = "";
bool isAlertAcknowledged = false; 
bool firebaseConfigured = false;

// --- ON-DEMAND CONNECTION STATE ---
enum class FirebaseState {
    DISCONNECTED,       // Not connected, SSL buffers freed
    CONNECTING,         // Firebase.begin() called, waiting for auth
    CONNECTED,          // Ready to use
    DISCONNECTING       // About to disconnect
};
FirebaseState fbState = FirebaseState::DISCONNECTED;
unsigned long fbConnectStartTime = 0;
const unsigned long FB_CONNECT_TIMEOUT = 15000; // 15 second timeout

// --- WHY WE NEED FIREBASE ---
bool needFirebaseForLeak = false;      // LEAK status pending
bool needFirebaseForSafe = false;      // SAFE status pending  
bool needFirebaseForAck = false;       // ACK upload pending
bool needFirebaseForSession = false;   // Cooking session pending
bool needFirebaseForRetry = false;     // Retry queue pending

// --- PENDING DATA ---
int  pendingGasValue = 0;              // Reading that belongs to the pending LEAK
bool pendingLeakUpdate = false;
bool pendingSafeUpdate = false;
bool pendingAckUpdate = false;

// --- TIMERS ---
unsigned long lastBleUpdate = 0;
unsigned long lastDebugPrint = 0;
unsigned long lastWifiCheck = 0;
unsigned long lastRetryCheck = 0;
unsigned long lastAckPoll = 0;
unsigned long lastSampleTime = 0;
unsigned long lastFirebaseActivity = 0;  // Track last Firebase operation

bool isWifiConnecting = false;

// --- LEAK AND SAFE ORDER ---
// Give the cloud function time to store a new alert before SAFE closes it again
const unsigned long SAFE_AFTER_LEAK_DELAY = 15000;
unsigned long lastLeakUpload = 0;

// --- ACK POLLING ---
const unsigned long ACK_POLL_INTERVAL = 3000; // Poll every 3 seconds

// --- AUTO-DISCONNECT TIMEOUT ---
const unsigned long FB_IDLE_TIMEOUT = 30000; // Disconnect after 30s of no activity

// --- DATA COLLECTION ---
float minuteBuffer[12] = {0};
int sampleIndex = 0;

// --- TEST LOGIC ---
unsigned long testModeEnd = 0;
int testPin = -1;

// --- SESSION TRACKING ---
unsigned long sessionStartEpoch = 0;
float sessionStartWeight = 0.0f;
String pendingSessionJson = "";  // Store session JSON if upload fails

// --- NTP TIME ---
const char* ntpServer = "pool.ntp.org";
const long  gmtOffset_sec = 0;
const int   daylightOffset_sec = 0; 
bool ntpSynced = false;

GasState lastReportedState = GasState::UNKNOWN;

// ============================================================
// HELPER FUNCTIONS
// ============================================================

String generateDeviceId() {
    String mac = WiFi.macAddress();
    mac.replace(":", "");
    if (mac == "000000000000" || mac == "") {
        return "GasGuard_Unknown";
    }
    return "GasGuard_" + mac;
}

unsigned long getCurrentEpoch() {
    time_t now;
    struct tm timeinfo;
    if (!getLocalTime(&timeinfo, 100)) { 
        ntpSynced = false;
        return 0;
    }
    ntpSynced = true;
    time(&now);
    return (unsigned long)now;
}

String uint64ToString(uint64_t value) {
    if (value == 0) return "0";
    char buf[21];
    char* p = buf + sizeof(buf) - 1;
    *p = '\0';
    while (value > 0) {
        *--p = '0' + (value % 10);
        value /= 10;
    }
    return String(p);
}

// ============================================================
// FIREBASE CONFIGURATION (Called once, doesn't connect)
// ============================================================

void configureFirebase() {
    if (firebaseConfigured) return;
    if (device_id == "" || device_id == "GasGuard_Unknown") {
        Serial.println("[CLOUD] Config abort: Invalid Device ID");
        return;
    }
    
    dbRoot = "/devices/" + device_id;
    
    config.api_key = FIREBASE_API_KEY;
    config.database_url = FIREBASE_HOST;
    auth.user.email = FIREBASE_USER;
    auth.user.password = FIREBASE_PASS;
    config.token_status_callback = tokenStatusCallback;
    
    // Timeouts
    config.timeout.wifiReconnect = 10 * 1000;
    config.timeout.socketConnection = 10 * 1000;  // Reduced from 30s
    config.timeout.serverResponse = 10 * 1000;
    config.timeout.rtdbKeepAlive = 45 * 1000;
    
    // Minimal buffer sizes to save RAM
    fbDO.setBSSLBufferSize(512, 512);
    fbDO.setResponseSize(1024);
    
    firebaseConfigured = true;
    Serial.println("[CLOUD] Firebase configured. DB Root: " + dbRoot);
    Serial.println("[CLOUD] Connection mode: ON-DEMAND");
}

// ============================================================
// ON-DEMAND FIREBASE CONNECTION MANAGEMENT
// ============================================================

// Check if we need Firebase for anything
bool isFirebaseNeeded() {
    return needFirebaseForLeak || 
           needFirebaseForSafe || 
           needFirebaseForAck || 
           needFirebaseForSession ||
           needFirebaseForRetry ||
           pendingLeakUpdate ||
           pendingSafeUpdate ||
           pendingAckUpdate;
}

// Request Firebase connection (non-blocking)
void requestFirebaseConnect() {
    if (fbState != FirebaseState::DISCONNECTED) return;
    if (WiFi.status() != WL_CONNECTED) return;
    if (!firebaseConfigured) return;
    
    // Check heap before connecting
    if (ESP.getFreeHeap() < 25000) {
        Serial.printf("[CLOUD] Low heap (%d), delaying connection\n", ESP.getFreeHeap());
        return;
    }
    
    Serial.println("[CLOUD] Connecting to Firebase (on-demand)...");
    Serial.printf("[CLOUD] Free heap before connect: %d\n", ESP.getFreeHeap());
    
    Firebase.begin(&config, &auth);
    Firebase.reconnectWiFi(true);
    
    fbState = FirebaseState::CONNECTING;
    fbConnectStartTime = millis();
}

// Disconnect Firebase and free resources
void disconnectFirebase() {
    if (fbState == FirebaseState::DISCONNECTED) return;
    
    Serial.println("[CLOUD] Disconnecting Firebase (freeing resources)...");
    
    // End Firebase session
    Firebase.reset(&config);
    fbDO.clear();
    
    fbState = FirebaseState::DISCONNECTED;
    
    // Clear need flags
    needFirebaseForLeak = false;
    needFirebaseForSafe = false;
    needFirebaseForAck = false;
    needFirebaseForSession = false;
    needFirebaseForRetry = false;
    
    Serial.printf("[CLOUD] Disconnected. Free heap: %d\n", ESP.getFreeHeap());
}

// Update Firebase connection state (call in loop)
void updateFirebaseConnection() {
    unsigned long now = millis();
    
    switch (fbState) {
        case FirebaseState::DISCONNECTED:
            // Connect only if we need Firebase
            if (isFirebaseNeeded() && WiFi.status() == WL_CONNECTED) {
                requestFirebaseConnect();
            }
            break;
            
        case FirebaseState::CONNECTING:
            // Check if ready
            if (Firebase.ready()) {
                Serial.println("[CLOUD] Firebase connected!");
                Serial.printf("[CLOUD] Free heap after connect: %d\n", ESP.getFreeHeap());
                fbState = FirebaseState::CONNECTED;
                lastFirebaseActivity = now;
            }
            // Check for timeout
            else if (now - fbConnectStartTime > FB_CONNECT_TIMEOUT) {
                Serial.println("[CLOUD] Connection timeout, will retry...");
                disconnectFirebase();
            }
            break;
            
        case FirebaseState::CONNECTED:
            // Auto-disconnect if idle and nothing pending
            if (!isFirebaseNeeded()) {
                if (now - lastFirebaseActivity > FB_IDLE_TIMEOUT) {
                    Serial.println("[CLOUD] Idle timeout, disconnecting...");
                    disconnectFirebase();
                }
            }
            break;
            
        case FirebaseState::DISCONNECTING:
            disconnectFirebase();
            break;
    }
}

// Check if Firebase is ready to use
bool isFirebaseReady() {
    return (fbState == FirebaseState::CONNECTED && Firebase.ready());
}

// ============================================================
// NON-BLOCKING STATUS UPDATES
// ============================================================

void tryUpdateLeakStatus() {
    if (!pendingLeakUpdate) return;
    
    needFirebaseForLeak = true;
    
    if (!isFirebaseReady()) return;
    
    Serial.println("[CLOUD] Uploading LEAK status...");
    
    // One write for all three: the cloud function reads the gas value as soon as the status changes,
    // and an old acknowledgement must not survive a half-finished upload
    FirebaseJson leak;
    leak.set("status", "LEAK");
    leak.set("gas_ppm", pendingGasValue);
    leak.set("acknowledged", false);
    
    if (Firebase.RTDB.updateNode(&fbDO, dbRoot.c_str(), &leak)) {
        Serial.println("[CLOUD] LEAK status uploaded!");
        pendingLeakUpdate = false;
        needFirebaseForLeak = false;  // Still need for ACK polling
        lastFirebaseActivity = millis();
        lastLeakUpload = millis();
    } else {
        Serial.println("[CLOUD] LEAK upload failed: " + fbDO.errorReason());
    }
}

void tryUpdateSafeStatus() {
    if (!pendingSafeUpdate) return;
    
    needFirebaseForSafe = true;
    
    if (!isFirebaseReady()) return;
    if (pendingLeakUpdate) return;  // Report the leak first, even if it is already over
    if (lastLeakUpload != 0 && millis() - lastLeakUpload < SAFE_AFTER_LEAK_DELAY) return;
    
    Serial.println("[CLOUD] Uploading SAFE status...");
    
    if (Firebase.RTDB.setString(&fbDO, dbRoot + "/status", "SAFE")) {
        Firebase.RTDB.setInt(&fbDO, dbRoot + "/gas_ppm", gasSensor.getRaw());
        Serial.println("[CLOUD] SAFE status uploaded!");
        pendingSafeUpdate = false;
        needFirebaseForSafe = false;
        lastFirebaseActivity = millis();
    } else {
        Serial.println("[CLOUD] SAFE upload failed: " + fbDO.errorReason());
    }
}

void tryUpdateAcknowledgement() {
    if (!pendingAckUpdate) return;
    
    needFirebaseForAck = true;
    
    if (!isFirebaseReady()) return;
    
    Serial.println("[CLOUD] Uploading ACK to cloud...");
    
    if (Firebase.RTDB.setBool(&fbDO, dbRoot + "/acknowledged", true)) {
        Serial.println("[CLOUD] ACK uploaded!");
        pendingAckUpdate = false;
        needFirebaseForAck = false;
        lastFirebaseActivity = millis();
    } else {
        Serial.println("[CLOUD] ACK upload failed: " + fbDO.errorReason());
    }
}

// ============================================================
// NON-BLOCKING ACK POLLING
// ============================================================

void pollForAcknowledgement() {
    if (machine.getState() != GasState::LEAK) return;
    if (isAlertAcknowledged) return;
    if (pendingLeakUpdate) return;  // Until then the cloud still holds the answer to the previous leak
    
    // Keep Firebase connected while polling
    needFirebaseForLeak = true;
    
    if (!isFirebaseReady()) return;
    
    bool remoteAck = false;
    if (Firebase.RTDB.getBool(&fbDO, dbRoot + "/acknowledged", &remoteAck)) {
        lastFirebaseActivity = millis();
        if (remoteAck) {
            Serial.println("[POLL] Cloud ACK received!");
            isAlertAcknowledged = true;
            digitalWrite(PIN_BUZZER, LOW);
            needFirebaseForLeak = false;  // Can disconnect now
        }
    }
}

// ============================================================
// COOKING SESSION UPLOAD
// ============================================================

void uploadCookingSession(float endWeight) {
    if (sessionStartEpoch == 0) return;
    if (ESP.getFreeHeap() < 20000) {
        sessionStartEpoch = 0;
        return;
    }
    
    unsigned long endEpoch = getCurrentEpoch();
    // The end is noticed only after a whole window without consumption
    // (at once if the cylinder was moved or exchanged in the middle of it)
    if (endEpoch != 0 && lastReportedState != GasState::COOKING_ACTIVE) {
        endEpoch -= StateConfig::CONSUMPTION_WINDOW_MINUTES * 60;
    }
    if (endEpoch == 0 || endEpoch < sessionStartEpoch) {
        sessionStartEpoch = 0;
        return;
    }
    
    unsigned long duration = endEpoch - sessionStartEpoch;
    float consumed = sessionStartWeight - endWeight;

    if (consumed < 0.005f || duration < 60) {
        sessionStartEpoch = 0;
        return;
    }

    uint64_t startMs = (uint64_t)sessionStartEpoch * 1000ULL;
    uint64_t endMs   = (uint64_t)endEpoch * 1000ULL;
    
    FirebaseJson json;
    json.set("start_time", (double)startMs);
    json.set("end_time", (double)endMs);
    json.set("duration_sec", (int)duration);
    json.set("weight_consumed_kg", consumed);

    String timestampStr = uint64ToString(startMs);
    
    // Request Firebase connection
    needFirebaseForSession = true;
    
    if (isFirebaseReady()) {
        String path = dbRoot + "/history/sessions/" + timestampStr;
        if (Firebase.RTDB.setJSON(&fbDO, path.c_str(), &json)) {
            Serial.println("[CLOUD] Session uploaded successfully");
            needFirebaseForSession = false;
            lastFirebaseActivity = millis();
        } else {
            Serial.println("[CLOUD] Session upload failed, queuing for retry");
            storage.saveFailedUpload(json.raw());
            needFirebaseForSession = false;
        }
    } else {
        // Queue for later
        Serial.println("[CLOUD] Firebase not ready, queuing session");
        storage.saveFailedUpload(json.raw());
        needFirebaseForSession = false;
    }

    sessionStartEpoch = 0;
}

// ============================================================
// RETRY QUEUE PROCESSING
// ============================================================

void processRetryQueue() {
    if (!isFirebaseReady()) return;
    
    // Check if there are pending uploads
    if (!storage.hasPendingUploads()) return;
    
    // Pop the pending upload (this removes it from the queue)
    String failedData = storage.popPendingUpload();
    if (failedData.length() == 0) {
        needFirebaseForRetry = false;  // Nothing to send: let the connection close
        return;
    }
    
    needFirebaseForRetry = true;
    
    Serial.println("[RETRY] Processing failed upload...");
    
    FirebaseJson json;
    json.setJsonData(failedData);
    
    // Same path as in uploadCookingSession(): the start time names the session,
    // so a session that is sent twice is still stored once
    FirebaseJsonData startTime;
    json.get(startTime, "start_time");
    String key = startTime.success ? uint64ToString((uint64_t)startTime.to<double>()) : String(millis());
    String path = dbRoot + "/history/sessions/" + key;
    
    if (Firebase.RTDB.setJSON(&fbDO, path.c_str(), &json)) {
        Serial.println("[RETRY] Upload successful!");
        lastFirebaseActivity = millis();
    } else {
        Serial.println("[RETRY] Upload still failing: " + fbDO.errorReason());
        // Re-save to queue for next retry
        storage.saveFailedUpload(failedData);
    }
    
    needFirebaseForRetry = false;
}

// ============================================================
// WIFI HANDLING
// ============================================================

void handleWiFi() {
    unsigned long now = millis();
    
    if (now - lastWifiCheck < 5000) return;
    lastWifiCheck = now;
    
    if (WiFi.status() == WL_CONNECTED) {
        if (isWifiConnecting) {
            isWifiConnecting = false;
            Serial.println("[WIFI] Connected! IP: " + WiFi.localIP().toString());
            
            // Sync time
            configTime(gmtOffset_sec, daylightOffset_sec, ntpServer);
            
            // Configure Firebase (but don't connect yet)
            configureFirebase();
        }
    } else {
        if (!isWifiConnecting && wifi_ssid.length() > 0) {
            Serial.println("[WIFI] Reconnecting...");
            WiFi.begin(wifi_ssid.c_str(), wifi_pass.c_str());
            isWifiConnecting = true;
        }
    }
}

// ============================================================
// BLE COMMAND HANDLING
// ============================================================

void handleBleCommands() {
    if (!bleService.hasCommand()) return;
    
    String cmd = bleService.getCommand();
    unsigned long now = millis();
    
    if (cmd == "TARE") { 
        scale.tare();
        Serial.println("[CMD] TARE executed");
    }
    else if (cmd == "TEST_LED") { 
        if (testPin != -1) digitalWrite(testPin, LOW);
        digitalWrite(PIN_LED_STATUS, HIGH);
        testPin = PIN_LED_STATUS;
        testModeEnd = now + 1000;
    }
    else if (cmd == "TEST_BUZZER") { 
        if (testPin != -1) digitalWrite(testPin, LOW);
        digitalWrite(PIN_BUZZER, HIGH);
        testPin = PIN_BUZZER;
        testModeEnd = now + 500;
    }
    else if ((cmd == "ACK" || cmd == "SILENCE") && machine.getState() == GasState::LEAK) {
        // Only during an alarm: an early ACK would silence the buzzer of the next leak
        isAlertAcknowledged = true;
        digitalWrite(PIN_BUZZER, LOW);
        Serial.println("[CMD] Alarm acknowledged via BLE - buzzer OFF");
        pendingAckUpdate = true;
    }
    else if (cmd == "STATUS") {
        Serial.println("=== STATUS REQUEST ===");
        Serial.println("Device ID: " + device_id);
        Serial.println("WiFi: " + String(WiFi.status() == WL_CONNECTED ? "Connected" : "Disconnected"));
        Serial.println("Firebase State: " + String(
            fbState == FirebaseState::DISCONNECTED ? "DISCONNECTED" :
            fbState == FirebaseState::CONNECTING ? "CONNECTING" :
            fbState == FirebaseState::CONNECTED ? "CONNECTED" : "DISCONNECTING"));
        Serial.println("DB Root: " + dbRoot);
        Serial.printf("Free Heap: %d bytes\n", ESP.getFreeHeap());
        Serial.printf("Warmup: %s\n", gasSensor.isWarmingUp() ? "YES" : "NO");
        Serial.println("======================");
    }
}

// ============================================================
// SETUP
// ============================================================

void setup() {
    Serial.begin(115200);
    delay(1000);
    Serial.println("\n=== GasGuard (On-Demand Firebase v3.1 - Warmup Fix) ===");
    Serial.printf("Initial Free Heap: %d bytes\n", ESP.getFreeHeap());
    Serial.printf("Warmup Period: %d seconds\n", GAS_WARMUP_TIME_MS / 1000);
    
    WiFi.mode(WIFI_STA);
    storage.begin();
    device_id = generateDeviceId();
    Serial.println("Device ID: " + device_id);
    
    scale.begin();
    gasSensor.begin();
    machine.begin();

    pinMode(PIN_LED_STATUS, OUTPUT);
    pinMode(PIN_BUZZER, OUTPUT);
    digitalWrite(PIN_LED_STATUS, LOW);
    digitalWrite(PIN_BUZZER, LOW);
    
    bleService.begin(&storage, device_id);
    Serial.println("[BLE] Service started with Device ID");
    
    if (wifi_ssid.length() > 0) {
        Serial.println("[WIFI] Starting connection to: " + wifi_ssid);
        WiFi.begin(wifi_ssid.c_str(), wifi_pass.c_str());
        isWifiConnecting = true;
    } else {
        Serial.println("[WIFI] No credentials stored");
    }
    
    // FIX: Remove boot check during warmup - sensor readings are unreliable
    // The old code checked gasSensor.isAlarm() here, but isAlarm() already 
    // returns false during warmup, so this is safe. However, we add explicit
    // logging for clarity.
    Serial.println("[BOOT] Sensor is in warmup period - leak detection disabled for 60 seconds");
    
    Serial.printf("Setup complete. Free Heap: %d bytes\n", ESP.getFreeHeap());
}

// ============================================================
// MAIN LOOP
// ============================================================

void loop() {
    unsigned long now = millis();
    
    // === ALWAYS RUN ===
    gasSensor.update();
    bleService.update();
    handleBleCommands();
    handleWiFi();
    updateFirebaseConnection();  // Manage on-demand connection
    
    // Handle test mode timeout
    if (testPin != -1 && (long)(now - testModeEnd) > 0) {  // Also right when millis() starts again at 0
        digitalWrite(testPin, LOW);
        testPin = -1;
    }
    
    // Handle restart request
    if (bleService.shouldRestart) {
        Serial.println("[SYSTEM] Restart requested...");
        disconnectFirebase();  // Clean disconnect before restart
        delay(500);
        ESP.restart();
    }
    
    // =========================================================
    // FIX: WARMUP PROTECTION
    // During warmup, skip ALL alarm/leak processing
    // =========================================================
    if (gasSensor.isWarmingUp()) {
        // Ensure outputs are OFF during warmup
        digitalWrite(PIN_BUZZER, LOW);
        digitalWrite(PIN_LED_STATUS, LOW);
        
        // Still send BLE updates so app can show readings (but app should also know about warmup)
        if (now - lastBleUpdate > 2000) {
            bleService.updateWeight(scale.readWeight());
            bleService.updateGas(gasSensor.getRaw());
            // Send IDLE status during warmup - don't confuse the app
            bleService.updateStatus((uint8_t)GasState::IDLE);
            lastBleUpdate = now;
        }
        
        // Debug output during warmup
        if (now - lastDebugPrint > 5000) {
            unsigned long warmupRemaining = (GAS_WARMUP_TIME_MS - (now - 0)) / 1000; // Approximate
            unsigned long elapsed = now / 1000;
            unsigned long remaining = (GAS_WARMUP_TIME_MS / 1000) > elapsed ? 
                                      (GAS_WARMUP_TIME_MS / 1000) - elapsed : 0;
            
            Serial.printf("[WARMUP] %lu sec remaining | Gas ADC: %d | Heap: %d\n",
                remaining,
                gasSensor.getRaw(),
                ESP.getFreeHeap());
            lastDebugPrint = now;
        }
        
        delay(20);
        return;  // Skip all leak detection during warmup
    }
    
    // =========================================================
    // NORMAL OPERATION (After warmup)
    // =========================================================
    
    // Tell the cloud the true state once after every start. After a power cut during a leak
    // it still says LEAK, and the next leak would not be a change that triggers an alert.
    static bool startReported = false;
    if (!startReported) {
        startReported = true;
        if (!machine.isAlarmActive(gasSensor.getRaw())) pendingSafeUpdate = true;
    }
    
    // === ALARM LOGIC ===
    if (machine.isAlarmActive(gasSensor.getRaw())) {
        bool stateChanged = machine.setAlarmState(gasSensor.getRaw(), now);
        if (stateChanged) {
            // Every new leak starts unacknowledged. An ACK for the last one must not be sent any more.
            isAlertAcknowledged = false;
            pendingAckUpdate = false;
            needFirebaseForAck = false;
        }
        
        // Respect acknowledgement
        if (isAlertAcknowledged) {
            digitalWrite(PIN_BUZZER, LOW);
        }

        if (stateChanged) {
            Serial.println("!!! LEAK DETECTED !!!");
            pendingLeakUpdate = true;
            pendingGasValue = gasSensor.getRaw();
            lastReportedState = GasState::LEAK;
            bleService.updateStatus((uint8_t)GasState::LEAK);
        }
        
        // Try to upload LEAK status
        tryUpdateLeakStatus();
        
        // Poll for cloud acknowledgement
        if (!isAlertAcknowledged && (now - lastAckPoll > ACK_POLL_INTERVAL)) {
            lastAckPoll = now;
            pollForAcknowledgement();
        }
        
        // Try to sync BLE ACK to cloud
        tryUpdateAcknowledgement();
        
        // BLE updates during alarm
        if (now - lastBleUpdate > 1000) {
            bleService.updateGas(gasSensor.getRaw());
            bleService.updateStatus((uint8_t)GasState::LEAK);  // For a phone that connects during the leak
            lastBleUpdate = now;
        }
        
        delay(20);
        return;
    }
    
    // === CLEAR LOGIC ===
    if (machine.getState() == GasState::LEAK) {
        if (machine.checkAlarmClear(gasSensor.getRaw(), now)) {
            Serial.println("[STATE] Gas cleared -> SAFE");
            pendingSafeUpdate = true;
            bleService.updateStatus((uint8_t)GasState::IDLE);
            lastReportedState = GasState::IDLE;
            isAlertAcknowledged = false;
            needFirebaseForLeak = false;  // Done with leak handling
        }
    }
    
    // Try pending cloud updates
    tryUpdateLeakStatus();  // A short leak may be over before the connection is ready
    tryUpdateSafeStatus();
    tryUpdateAcknowledgement();
    
    // === PERIODIC SAMPLING ===
    if (now - lastSampleTime >= 5000) {
        lastSampleTime = now;
        float currentReading = scale.readWeight();
        
        if (currentReading >= -1.0f && currentReading < 100.0f) {
            if (sampleIndex < 12) {
                minuteBuffer[sampleIndex] = currentReading;
                sampleIndex++;
            }
        }
        
        if (sampleIndex >= 12) {
            float trimmedWeight = StateMachine::calculateTrimmedMean(minuteBuffer, 12);
            if (machine.getState() != GasState::LEAK) {
                // FIX: Pass 0 for gas during normal operation if we want to be extra safe
                // But actually, isAlarm() already checked, so this is fine
                machine.update(trimmedWeight, gasSensor.getRaw(), now);
            }
            sampleIndex = 0;
        }
    }

    // === COOKING SESSION CHECK ===
    GasState currentState = machine.getState();
    if (currentState != lastReportedState) {
        if (lastReportedState == GasState::IDLE && 
           (currentState == GasState::COOKING_STARTING || currentState == GasState::COOKING_ACTIVE)) {
            unsigned long epoch = getCurrentEpoch();
            if (epoch > 0) {
                sessionStartEpoch = epoch;
                sessionStartWeight = machine.getCookingStartWeight();
                Serial.println("[SESSION] Cooking started");
            }
        }
        
        bool wasCooking = (lastReportedState == GasState::COOKING_STARTING || 
                          lastReportedState == GasState::COOKING_ACTIVE || 
                          lastReportedState == GasState::COOKING_ENDING);
        bool isCooking  = (currentState == GasState::COOKING_STARTING || 
                          currentState == GasState::COOKING_ACTIVE || 
                          currentState == GasState::COOKING_ENDING);
        
        if (lastReportedState == GasState::COOKING_STARTING && !isCooking) {
            sessionStartEpoch = 0;  // Never confirmed
        } else if (wasCooking && !isCooking) {
            Serial.println("[SESSION] Cooking ended - uploading");
            uploadCookingSession(machine.getCookingEndWeight());
        }
        
        bleService.updateStatus((uint8_t)currentState);
        lastReportedState = currentState;
    }

    // === RETRY QUEUE ===
    if (now - lastRetryCheck > 30000) {
        lastRetryCheck = now;
        if (machine.getState() == GasState::IDLE) {
            // Stored sessions must ask for a connection themselves, otherwise they wait for the next leak
            if (storage.hasPendingUploads()) needFirebaseForRetry = true;
            processRetryQueue();
        }
    }
    
    // === BLE DATA UPDATE ===
    if (now - lastBleUpdate > 2000) {
        bleService.updateWeight(scale.readWeight());
        bleService.updateGas(gasSensor.getRaw());
        bleService.updateStatus((uint8_t)machine.getState());
        lastBleUpdate = now;
    }
    
    // === DEBUG OUTPUT ===
    if (now - lastDebugPrint > 5000) {
        const char* fbStateStr = 
            fbState == FirebaseState::DISCONNECTED ? "OFF" :
            fbState == FirebaseState::CONNECTING ? "CONN..." :
            fbState == FirebaseState::CONNECTED ? "READY" : "DISC...";
            
        Serial.printf("[DEBUG] State: %s | Gas: %d | Ack: %d | WiFi: %s | Firebase: %s | Heap: %d\n",
            machine.getStateName().c_str(),
            gasSensor.getRaw(),
            isAlertAcknowledged,
            WiFi.status() == WL_CONNECTED ? "OK" : "NO",
            fbStateStr,
            ESP.getFreeHeap());
        lastDebugPrint = now;
    }
    
    delay(20);
}
