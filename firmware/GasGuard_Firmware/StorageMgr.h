#ifndef STORAGE_MGR_H
#define STORAGE_MGR_H

#include <Arduino.h>
#include "FS.h"
#include "LittleFS.h"
#include <Preferences.h> 
#include "Config.h"

#define MAX_LOG_SIZE 20000 
#define LOG_FILE_CURRENT "/log_curr.csv"
#define LOG_FILE_OLD     "/log_old.csv"
#define QUEUE_FILE       "/queue.txt"

class StorageMgr {
private:
    bool mounted;
    Preferences prefs; 
    void rotateLogs(); 

public:
    StorageMgr();
    bool begin();
    
    // Data Logging
    bool logEvent(unsigned long timestamp, float weight, int gas, uint8_t state);
    void dumpHistory(Stream &outStream);
    void format();
    
    // Store-and-Forward
    void saveFailedUpload(String jsonPayload);
    bool hasPendingUploads();
    String popPendingUpload();
    
    // Settings (UPDATED: Removed uid)
    void saveCredentials(String ssid, String pass, String did);
    void loadCredentials(); 
};

#endif // STORAGE_MGR_H