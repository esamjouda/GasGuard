#include "StorageMgr.h"

String wifi_ssid = "";
String wifi_pass = "";
String device_id = "";

StorageMgr::StorageMgr() {
    mounted = false;
}

bool StorageMgr::begin() {
    if (!LittleFS.begin(true)) {
        Serial.println("ERR: LittleFS Mount Failed");
        mounted = false;
        return false;
    }
    mounted = true;
    loadCredentials();
    return true;
}

void StorageMgr::saveCredentials(String ssid, String pass, String did) {
    prefs.begin("gasguard", false); 
    prefs.putString("ssid", ssid);
    prefs.putString("pass", pass);
    prefs.putString("did", did);
    prefs.end();
    
    wifi_ssid = ssid;
    wifi_pass = pass;
    device_id = did;
    Serial.println("Storage: Credentials & Device ID Saved!");
}

void StorageMgr::loadCredentials() {
    prefs.begin("gasguard", true); 
    wifi_ssid = prefs.getString("ssid", "");
    wifi_pass = prefs.getString("pass", "");
    device_id = prefs.getString("did", "");
    prefs.end();
    
    Serial.printf("Storage: Loaded Device: %s\n", device_id.c_str());
}

void StorageMgr::rotateLogs() {
    if (LittleFS.exists(LOG_FILE_OLD)) {
        LittleFS.remove(LOG_FILE_OLD);
    }
    if (LittleFS.exists(LOG_FILE_CURRENT)) {
        LittleFS.rename(LOG_FILE_CURRENT, LOG_FILE_OLD);
    }
}

bool StorageMgr::logEvent(unsigned long timestamp, float weight, int gas, uint8_t state) {
    if (!mounted) return false;
    
    File f = LittleFS.open(LOG_FILE_CURRENT, "a");
    if (!f) {
        Serial.println("Storage: Failed to open log file");
        return false;
    }

    // Check if rotation needed
    if (f.size() > MAX_LOG_SIZE) {
        f.close();
        rotateLogs();
        // FIX: Re-open and verify after rotation
        f = LittleFS.open(LOG_FILE_CURRENT, "a");
        if (!f) {
            Serial.println("Storage: Failed to open log file after rotation");
            return false;
        }
    }
    
    f.printf("%lu,%.2f,%d,%d\n", timestamp, weight, gas, state);
    f.close();
    return true;
}

void StorageMgr::dumpHistory(Stream &outStream) {
    if (!mounted) return;
    
    if (LittleFS.exists(LOG_FILE_OLD)) {
        File f = LittleFS.open(LOG_FILE_OLD, "r");
        if (f) {
            while(f.available()) {
                outStream.write(f.read());
            }
            f.close();
        }
    }
    
    if (LittleFS.exists(LOG_FILE_CURRENT)) {
        File f = LittleFS.open(LOG_FILE_CURRENT, "r");
        if (f) {
            while(f.available()) {
                outStream.write(f.read());
            }
            f.close();
        }
    }
}

void StorageMgr::format() {
    if (mounted) {
        LittleFS.format();
        Serial.println("Storage: Formatted.");
    }
}

void StorageMgr::saveFailedUpload(String jsonPayload) {
    if (!mounted) return;
    if (jsonPayload.length() == 0) return;
    
    File f = LittleFS.open(QUEUE_FILE, "a"); 
    if (f) {
        f.println(jsonPayload);
        f.close();
    } else {
        Serial.println("Storage: Failed to save to queue");
    }
}

bool StorageMgr::hasPendingUploads() {
    if (!mounted) return false;
    return LittleFS.exists(QUEUE_FILE);
}

String StorageMgr::popPendingUpload() {
    if (!mounted || !LittleFS.exists(QUEUE_FILE)) return "";
    
    // Rename to temp file for atomic operation
    if (!LittleFS.rename(QUEUE_FILE, "/temp_queue.txt")) {
        Serial.println("Storage: Failed to rename queue file");
        return "";
    }
    
    File fSrc = LittleFS.open("/temp_queue.txt", "r");
    if (!fSrc) {
        Serial.println("Storage: Failed to open temp queue");
        // Try to restore original file
        LittleFS.rename("/temp_queue.txt", QUEUE_FILE);
        return "";
    }
    
    // Read the first line
    String payload = fSrc.readStringUntil('\n');
    payload.trim();
    
    // FIX: Check if there's more content to preserve
    if (fSrc.available()) {
        File fDest = LittleFS.open(QUEUE_FILE, "w");
        if (fDest) {
            while (fSrc.available()) {
                fDest.write(fSrc.read());
            }
            fDest.close();
        } else {
            Serial.println("Storage: Failed to create new queue file");
        }
    }
    // If no more content, queue file stays deleted (correct behavior)
    
    fSrc.close();
    
    // Clean up temp file
    if (LittleFS.exists("/temp_queue.txt")) {
        LittleFS.remove("/temp_queue.txt");
    }
    
    return payload;
}
