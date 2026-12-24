#ifndef SCALE_MANAGER_H
#define SCALE_MANAGER_H

#include <Arduino.h>
#include <HX711.h>
#include "Config.h"

// Reduced from 5 to 3 for faster "live" responsiveness.
// The heavy filtering is now done in StateMachine via Trimmed Mean.
#define FILTER_SAMPLES 5

class ScaleManager {
private:
    HX711 scale;
    float currentWeight;
    float calibrationFactor;
    
    void sort(float *arr, int n);

public:
    ScaleManager();

    void begin();
    bool checkConnection();     
    float readWeight();         
    void tare();                
    void setCalibrationFactor(float factor);
    float getCalibrationFactor();
    void powerDown();
    void powerUp();
};

#endif // SCALE_MANAGER_H