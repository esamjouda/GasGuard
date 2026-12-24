// Stand-in for the small settings store in the flash memory (Wi-Fi name and password).
#pragma once
#include <Arduino.h>

class Preferences {
public:
    bool begin(const char*, bool) { return true; }
    void end() {}
    void putString(const char* key, const String& value) { kitchen.settings[key] = value; }
    String getString(const char* key, const char* otherwise) {
        return kitchen.settings.count(key) ? String(kitchen.settings[key]) : String(otherwise);
    }
};
