// Stand-in for the Wi-Fi library: kitchen.wifi says whether the router can be reached.
#pragma once
#include <Arduino.h>

constexpr int WL_CONNECTED = 3, WL_DISCONNECTED = 6, WIFI_STA = 1;

struct IPAddress { String toString() { return "192.168.0.7"; } };

struct WiFiClass {
    bool started = false;
    void mode(int) {}
    void begin(const char*, const char*) { started = true; }
    int status() { return started && kitchen.wifi ? WL_CONNECTED : WL_DISCONNECTED; }
    String macAddress() { return "A4:CF:12:00:00:01"; }
    IPAddress localIP() { return {}; }
};
inline WiFiClass WiFi;
