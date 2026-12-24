#ifndef STATE_MACHINE_H
#define STATE_MACHINE_H

#include <Arduino.h>
#include "Config.h"

struct StateConfig {
    // --- Consumption Physics ---
    // Compared over several minutes, not one: a normal 3 kW burner uses about 4 g per minute, too close
    // to the scale noise. After five minutes the loss is five times larger, the noise is not.
    static constexpr int   CONSUMPTION_WINDOW_MINUTES = 5;
    static constexpr float START_CONSUMPTION = 0.005f;    // kg lost within the window: probably cooking
    static constexpr float STOP_CONSUMPTION  = 0.0015f;   // Less than this within the window: probably finished
    static constexpr float CONFIRM_CONSUMPTION = 0.002f;  // Further loss that confirms it: a single step does not grow
    
    // A household burner uses 2 to 7 g per minute. A loss above 30 g is treated as a moved cylinder.
    static constexpr float MAX_REALISTIC_RATE_1MIN = 0.030f; 

    // --- Time Thresholds ---
    static constexpr unsigned long COOKING_END_TIMEOUT  = 60000;   // 1 min
    static constexpr unsigned long REFILL_DISPLAY_TIME  = 5000;     // 5 sec
    
    // --- Thresholds ---
    static constexpr float REFILL_THRESHOLD = 0.5f;  // 500 g increase (kg)
    static constexpr int GAS_CLEAR_PPM      = 270;      // Below this = safe. Lower than GAS_THRESHOLD_ALARM, so sensor noise rarely toggles the alarm
    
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
    float cookingStartWeight = 0.0f;
    float confirmBaseWeight = 0.0f;
    float cookingEndWeight = 0.0f;

    unsigned long stateEntryTime = 0;
    unsigned long lastConsumptionTime = 0;

    bool wasConsuming = false;

    // Internal helpers
    float getRateOfChange();     
    float getWeightLoss(int minutes);
    float getRefillDelta();
    bool isConsuming(float windowLoss);          
    void setOutputs(bool led, bool buzzer);

public:
    void begin();
    
    // Main update - call ONCE PER MINUTE only!
    bool update(float rawWeight, int gasPPM, unsigned long now);
    
    // Hysteresis: the alarm starts at GAS_THRESHOLD_ALARM and lasts until the gas falls below GAS_CLEAR_PPM
    bool isAlarmActive(int gasPPM);
    
    // Force alarm state without corrupting history buffer
    // Call this in rapid loops when gas alarm is detected
    bool setAlarmState(int gasPPM, unsigned long now);
    
    // Check if gas has cleared and transition out of LEAK
    // Returns true if state changed
    bool checkAlarmClear(int gasPPM, unsigned long now);
    
    // Weights for the session: one window before cooking was noticed (normally before the flame
    // was lit), and the last one before cooking ended or the cylinder was moved
    float getCookingStartWeight();
    float getCookingEndWeight();
    
    GasState getState();
    String getStateName();

    // Statistical Helper for the Main Loop
    static float calculateTrimmedMean(float* data, int size);
};

#endif // STATE_MACHINE_H
