#include "BleService.h"

BleService::BleService() {
    deviceConnected = false;
    oldDeviceConnected = false;
    newCommandAvailable = false;
    lastAdvertiseCheck = 0;
    lastDeviceIdNotify = 0;
    deviceIdNotifyCount = 0;
}

// FIX: Accept device ID to use in BLE name
void BleService::begin(StorageMgr* storage, String deviceId) {
    storageRef = storage;
    storedDeviceId = deviceId;
    
    // FIX: Use Device ID as BLE name so Android can get it from scan results
    // This is the most reliable way - no need for characteristic reads/notifications
    String bleName = deviceId.length() > 0 ? deviceId : "GasGuard_Unknown";
    
    // Truncate if too long (BLE name max is ~29 chars, our IDs are ~24)
    if (bleName.length() > 29) {
        bleName = bleName.substring(0, 29);
    }
    
    Serial.println("[BLE] Initializing with name: " + bleName);
    BLEDevice::init(bleName.c_str());
    
    pServer = BLEDevice::createServer();
    pServer->setCallbacks(this);
    BLEService *pService = pServer->createService(SERVICE_UUID);

    pWeightChar = pService->createCharacteristic(CHAR_UUID_WEIGHT, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
    pWeightChar->addDescriptor(new BLE2902());
    
    pGasChar = pService->createCharacteristic(CHAR_UUID_GAS, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
    pGasChar->addDescriptor(new BLE2902());
    
    pStatusChar = pService->createCharacteristic(CHAR_UUID_STATUS, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
    pStatusChar->addDescriptor(new BLE2902());
    
    pCommandChar = pService->createCharacteristic(CHAR_UUID_COMMAND, BLECharacteristic::PROPERTY_WRITE);
    pCommandChar->setCallbacks(this);
    
    pHistoryChar = pService->createCharacteristic(CHAR_UUID_HISTORY, BLECharacteristic::PROPERTY_NOTIFY);
    pHistoryChar->addDescriptor(new BLE2902());

    // Device ID Characteristic (Read + Notify) - kept for compatibility
    pDeviceIdChar = pService->createCharacteristic(CHAR_UUID_DEVICE_ID, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
    pDeviceIdChar->addDescriptor(new BLE2902());
    
    // Set the Device ID value in the characteristic
    if (storedDeviceId.length() > 0) {
        pDeviceIdChar->setValue(storedDeviceId.c_str());
    }

    pService->start();
    BLEAdvertising *pAdvertising = BLEDevice::getAdvertising();
    pAdvertising->addServiceUUID(SERVICE_UUID);
    pAdvertising->setScanResponse(true); 
    pAdvertising->setMinPreferred(0x06); 
    pAdvertising->setMaxPreferred(0x12);
    BLEDevice::startAdvertising();
    
    Serial.println("[BLE] Service started. Device ID in name: " + bleName);
}

void BleService::update() {
    unsigned long now = millis();
    
    // Handle advertising restart
    if (now - lastAdvertiseCheck > 500) {
        if (!deviceConnected && oldDeviceConnected) {
            pServer->startAdvertising(); 
            oldDeviceConnected = deviceConnected;
        }
        if (deviceConnected && !oldDeviceConnected) {
            oldDeviceConnected = deviceConnected;
        }
        lastAdvertiseCheck = now;
    }
    
    // Periodic Device ID notification during first 30 seconds after connection
    if (deviceConnected && storedDeviceId.length() > 0) {
        if (deviceIdNotifyCount < 10 && (now - lastDeviceIdNotify > 3000)) {
            pDeviceIdChar->notify();
            lastDeviceIdNotify = now;
            deviceIdNotifyCount++;
            Serial.printf("[BLE] Device ID notify #%d: %s\n", deviceIdNotifyCount, storedDeviceId.c_str());
        }
    }
}

void BleService::updateWeight(float weight) {
    if (deviceConnected) {
        char str[10];
        dtostrf(weight, 4, 2, str);
        pWeightChar->setValue(str);
        pWeightChar->notify();
    }
}

void BleService::updateGas(int gasRaw) {
    if (deviceConnected) {
        String str = String(gasRaw);
        pGasChar->setValue(str); 
        pGasChar->notify();
    }
}

void BleService::updateStatus(uint8_t stateId) {
    if (deviceConnected) {
        uint8_t val[] = {stateId};
        pStatusChar->setValue(val, 1);
        pStatusChar->notify();
    }
}

// Update Device ID (for compatibility, but name is already set in begin())
void BleService::updateDeviceId(String id) {
    storedDeviceId = id;
    pDeviceIdChar->setValue(id.c_str());
    Serial.println("[BLE] Device ID characteristic updated: " + id);
}

void BleService::sendHistoryChunk(String data) {
    if (deviceConnected) {
        pHistoryChar->setValue(data);
        pHistoryChar->notify();
        delay(20);
    }
}

void BleService::onConnect(BLEServer* pServer) { 
    deviceConnected = true;
    Serial.println("[BLE] Device connected");
    
    deviceIdNotifyCount = 0;
    lastDeviceIdNotify = millis() - 1000;
    
    Serial.println("[BLE] Will send Device ID notifications as backup");
}

void BleService::onDisconnect(BLEServer* pServer) { 
    deviceConnected = false;
    deviceIdNotifyCount = 0;
    Serial.println("[BLE] Device disconnected");
}

String BleService::getValue(String data, char separator, int index) {
    int found = 0;
    int strIndex[] = {0, -1};
    int maxIndex = data.length() - 1;

    for (int i = 0; i <= maxIndex && found <= index; i++) {
        if (data.charAt(i) == separator || i == maxIndex) {
            found++;
            strIndex[0] = strIndex[1] + 1;
            strIndex[1] = (i == maxIndex) ? i + 1 : i;
        }
    }
    return found > index ? data.substring(strIndex[0], strIndex[1]) : "";
}

void BleService::onWrite(BLECharacteristic* pCharacteristic) {
    String value = pCharacteristic->getValue(); 
    
    if (value.length() > 0) {
        Serial.print("BLE CMD: ");
        // Never print provisioning payloads: they carry the Wi-Fi password.
        Serial.println(value.startsWith("PROV:") ? String("PROV:<redacted>") : value);

        if (value.startsWith("PROV:")) {
            String payload = value.substring(5); 
            String ssid = getValue(payload, '|', 0);
            String pass = getValue(payload, '|', 1);

            if (ssid.length() > 0) {
                if (storageRef) storageRef->saveCredentials(ssid, pass, ""); 
                Serial.println("PROV: Restarting...");
                shouldRestart = true;
            }
        }
        else if (value == "GET_ID") {
            if (storedDeviceId.length() > 0) {
                pDeviceIdChar->notify();
                Serial.println("[BLE] Device ID sent on request: " + storedDeviceId);
            }
        }
        else {
            lastCommand = value;
            newCommandAvailable = true;
        }
    }
}

bool BleService::hasCommand() { return newCommandAvailable; }
String BleService::getCommand() { newCommandAvailable = false; return lastCommand; }
bool BleService::isConnected() { return deviceConnected; }
