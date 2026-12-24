// Stand-in for Bluetooth Low Energy: no radio, the phone is a function call (phone_connects() in scenarios.cpp).
#pragma once
#include <Arduino.h>

class BLEServer;
class BLECharacteristic;

struct BLEServerCallbacks {
    virtual ~BLEServerCallbacks() = default;
    virtual void onConnect(BLEServer*) {}
    virtual void onDisconnect(BLEServer*) {}
};

struct BLECharacteristicCallbacks {
    virtual ~BLECharacteristicCallbacks() = default;
    virtual void onWrite(BLECharacteristic*) {}
};

struct BLE2902 {};      // the switch with which a phone turns notifications on

class BLECharacteristic {
    String value, on_the_phone;
    BLECharacteristicCallbacks* callbacks = nullptr;

public:
    static constexpr uint32_t PROPERTY_READ = 1, PROPERTY_WRITE = 2, PROPERTY_NOTIFY = 4;
    void addDescriptor(BLE2902*) {}
    void setCallbacks(BLECharacteristicCallbacks* target) { callbacks = target; }
    void setValue(const String& text) { value = text; }
    void setValue(const uint8_t* bytes, size_t count) { value = String(std::string(bytes, bytes + count)); }
    String getValue() const { return value; }
    void notify() { if (kitchen.phone_connected) on_the_phone = value; }

    String shown_on_phone() const { return on_the_phone; }
    void written_by_phone(const String& text) { value = text; if (callbacks) callbacks->onWrite(this); }
};

struct BLEService {
    std::map<std::string, BLECharacteristic> characteristics;       // by UUID
    BLECharacteristic* createCharacteristic(const char* uuid, uint32_t) { return &characteristics[uuid]; }
    void start() {}
};

class BLEServer {
    BLEServerCallbacks* callbacks = nullptr;

public:
    BLEService service;
    void setCallbacks(BLEServerCallbacks* target) { callbacks = target; }
    BLEService* createService(const char*) { return &service; }
    void startAdvertising() {}

    void phone_connects() {
        if (!kitchen.phone_connected && callbacks) callbacks->onConnect(this);
        kitchen.phone_connected = true;
    }
};

struct BLEAdvertising {
    void addServiceUUID(const char*) {}
    void setScanResponse(bool) {}
    void setMinPreferred(int) {}
    void setMaxPreferred(int) {}
};

struct BLEDevice {
    static inline BLEServer server;
    static inline BLEAdvertising advertising;
    static void init(const char*) {}
    static BLEServer* createServer() { return &server; }
    static BLEAdvertising* getAdvertising() { return &advertising; }
    static void startAdvertising() {}
};
