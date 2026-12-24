#ifndef GAS_SENSOR_H
#define GAS_SENSOR_H

#include <Arduino.h>
#include "Config.h"

class GasSensor {
private:
    uint8_t pin;
    unsigned long bootTime;
    bool warm = false;
    int rawValue;
    float voltage;

public:
    GasSensor();

    // Setup
    void begin();

    // Reading
    void update();      // Call this in the main loop
    int getRaw();       // Returns 0-4095
    float getVoltage(); // Returns estimated sensor voltage (0-5V)
    
    // State Checks
    bool isWarmingUp(); // Returns true if inside the safety window [cite: 79]
    bool isWarning();   // Returns true if > 300 PPM (approx)
    bool isAlarm();     // Returns true if > 500 PPM (approx)
};

#endif // GAS_SENSOR_H