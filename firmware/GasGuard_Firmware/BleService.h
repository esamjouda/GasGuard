#ifndef BLE_SERVICE_H
#define BLE_SERVICE_H

#include <Arduino.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include "StorageMgr.h" 

// UUIDs
#define SERVICE_UUID           "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_UUID_WEIGHT       "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_UUID_GAS          "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_UUID_STATUS       "6E400004-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_UUID_COMMAND      "6E400005-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_UUID_HISTORY      "6E400006-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_UUID_DEVICE_ID    "6E400007-B5A3-F393-E0A9-E50E24DCCA9E"

class BleService : public BLEServerCallbacks, public BLECharacteristicCallbacks {
private:
    BLEServer* pServer;
    BLECharacteristic* pWeightChar;
    BLECharacteristic* pGasChar;
    BLECharacteristic* pStatusChar;
    BLECharacteristic* pCommandChar;
    BLECharacteristic* pHistoryChar;
    BLECharacteristic* pDeviceIdChar;

    bool deviceConnected;
    bool oldDeviceConnected;
    
    unsigned long lastAdvertiseCheck;

    volatile bool newCommandAvailable; 
    String lastCommand;
    
    // Store Device ID
    String storedDeviceId;
    
    // Periodic Device ID notification tracking
    unsigned long lastDeviceIdNotify;
    int deviceIdNotifyCount;

    String getValue(String data, char separator, int index);
    StorageMgr* storageRef; 

public:
    bool shouldRestart = false;
    BleService();
    
    // FIX: Now takes device ID to use in BLE name
    void begin(StorageMgr* storage, String deviceId); 
    void update();
    
    void updateWeight(float weight);
    void updateGas(int gasRaw);
    void updateStatus(uint8_t stateId);
    void sendHistoryChunk(String data);
    
    // Update Device ID in characteristic (for compatibility)
    void updateDeviceId(String id);
    
    bool isConnected();
    bool hasCommand();
    String getCommand();
    
    void onConnect(BLEServer* pServer) override;
    void onDisconnect(BLEServer* pServer) override;
    void onWrite(BLECharacteristic* pCharacteristic) override;
};

#endif // BLE_SERVICE_H
