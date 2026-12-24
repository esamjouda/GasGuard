#ifndef CONFIG_H
#define CONFIG_H

#include <Arduino.h>

// --- HARDWARE PINS ---
#define PIN_LOADCELL_DOUT   18
#define PIN_LOADCELL_SCK    4
#define PIN_GAS_SENSOR      36 
#define PIN_BUZZER          13
#define PIN_LED_STATUS      14  

// --- SETTINGS ---
#define GAS_THRESHOLD_WARN    300 
#define GAS_THRESHOLD_ALARM   300
#define GAS_WARMUP_TIME_MS    60000
#define DEFAULT_SCALE_FACTOR  49835.0f 
#define SERIAL_BAUD_RATE      115200

// --- DYNAMIC SETTINGS ---
extern String wifi_ssid;
extern String wifi_pass;
extern String device_id;

// --- FIREBASE CONFIG ---
// FIREBASE_HOST, FIREBASE_API_KEY, FIREBASE_USER and FIREBASE_PASS live in secrets.h,
// which is not committed. Copy secrets.example.h to secrets.h and fill in your values.
#include "secrets.h"

#endif // CONFIG_H
