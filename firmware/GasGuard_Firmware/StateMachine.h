#ifndef STATE_MACHINE_H
#define STATE_MACHINE_H

#include <Arduino.h>
#include "Config.h"

struct StateConfig {
    // --- Consumption Physics (Change per 1 MINUTE) ---
    static constexpr float LOW_CONSUMPTION_1MIN  = 0.006f;   
    static constexpr float STOP_CONSUMPTION_1MIN = 0.006f;   
    
    static constexpr float MAX_REALISTIC_RATE_1MIN = 0.008f; 

    // --- Time Thresholds ---
    static constexpr unsigned long COOKING_CONFIRM_TIME = 60000;   // 1 min
    static constexpr unsigned long COOKING_END_TIMEOUT  = 60000;   // 1 min
    static constexpr unsigned long REFILL_DISPLAY_TIME  = 5000;     // 5 sec
    
    // --- Thresholds ---
    static constexpr float REFILL_THRESHOLD = 0.5f;  // 500 g increase (kg)
    static constexpr int GAS_CLEAR_PPM      = 300;      // Below this = safe
    
    // --- Refill Detection Window (shorter than full history) ---
    static constexpr int REFILL_WINDOW_MINUTES = 5;
};

// Explicit IDs to match App expectation (1-based)
enum class GasState : uint8_t {
    UNKNOWN = 0,
    IDLE = 1,
    COOKING_STARTING = 2,
    COOKING_ACTIVE = 3,
    COOKING_ENDING = 4,
    REFILL = 5,
    LEAK = 6
};

class StateMachine {
private:
    GasState currentState = GasState::UNKNOWN;
    
    // Buffer stores MINUTES of history (called once per minute)
    static constexpr int BUFFER_SIZE = 60; 
    float weightBuffer[BUFFER_SIZE];
    int bufferIndex = 0;
    bool bufferFilled = false;
    
    float currentSmoothedWeight = 0.0f;

    unsigned long stateEntryTime = 0;
    unsigned long lastConsumptionTime = 0;

    bool wasConsuming = false;

    // Internal helpers
    float getRateOfChange();     
    float getShortTermDelta();
    float getRefillDelta();
    bool isConsuming();          
    void setOutputs(bool led, bool buzzer);

public:
    void begin();
    
    // Main update - call ONCE PER MINUTE only!
    bool update(float rawWeight, int gasPPM, unsigned long now);
    
    // Force alarm state without corrupting history buffer
    // Call this in rapid loops when gas alarm is detected
    bool setAlarmState(int gasPPM, unsigned long now);
    
    // Check if gas has cleared and transition out of LEAK
    // Returns true if state changed
    bool checkAlarmClear(int gasPPM, unsigned long now);
    
    GasState getState();
    String getStateName();

    // Statistical Helper for the Main Loop
    static float calculateTrimmedMean(float* data, int size);
};

#endif // STATE_MACHINE_H
