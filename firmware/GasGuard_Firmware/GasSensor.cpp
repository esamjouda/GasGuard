#include "GasSensor.h"

GasSensor::GasSensor() {
    this->pin = PIN_GAS_SENSOR;
    this->rawValue = 0;
    this->voltage = 0.0f;
    this->bootTime = 0;
}

void GasSensor::begin() {
    pinMode(pin, INPUT);
    bootTime = millis();
    // ADC Resolution is 12-bit (0-4095) by default on ESP32 
    analogReadResolution(12);
}

// void GasSensor::update() {
//     // Read and smooth (Simple Moving Average of 10 samples)
//     // Note: This blocks for ~20ms (10 * 2ms delay)
//     long sum = 0;
//     for(int i = 0; i < 10; i++) {
//         sum += analogRead(pin);
//         delay(2);
//     }
//     rawValue = sum / 10;

//     // Convert to voltage (Logic from hardware connections) 
//     // 1. Convert ADC (0-4095) to ESP32 Pin Voltage (0-3.3V)
//     float v_pin = (rawValue / 4095.0f) * 3.3f;
    
//     // 2. Compensate for 2:1 Voltage Divider (10k/10k) 
//     //    Actual sensor voltage = pin voltage * 2
//     voltage = v_pin * 2.0f;
// }

void GasSensor::update() {
    // 1. OVERSAMPLING: Take more samples (e.g., 20)
    const int SAMPLES = 20;
    int values[SAMPLES];
    
    for(int i = 0; i < SAMPLES; i++) {
        // Use analogReadMilliVolts if available for factory calibration correction
        // Otherwise keep analogRead(pin)
        values[i] = analogRead(pin); 
        delay(2);
    }

    // 2. SORTING (Bubble sort for simplicity)
    for(int i = 0; i < SAMPLES - 1; i++) {
        for(int j = 0; j < SAMPLES - i - 1; j++) {
            if(values[j] > values[j + 1]) {
                int temp = values[j];
                values[j] = values[j + 1];
                values[j + 1] = temp;
            }
        }
    }

    // 3. TRIMMED MEAN: Ignore top 4 and bottom 4 samples (outliers)
    long sum = 0;
    int validSamples = 0;
    for(int i = 4; i < SAMPLES - 4; i++) {
        sum += values[i];
        validSamples++;
    }

    rawValue = sum / validSamples; // Smoother, spike-free raw value

    // Calculate voltage as before
    float v_pin = (rawValue / 4095.0f) * 3.3f;
    voltage = v_pin * 2.0f;
}

int GasSensor::getRaw() {
    return rawValue;
}

float GasSensor::getVoltage() {
    return voltage;
}

bool GasSensor::isWarmingUp() {
    // Once warm, always warm: millis() starts again at 0 after 49.7 days, and without
    // this memory the alarm would be off for another 60 seconds
    if (millis() - bootTime >= GAS_WARMUP_TIME_MS) warm = true;
    return !warm;
}

bool GasSensor::isWarning() {
    if (isWarmingUp()) return false; // Prevent false positives during boot
    // Use > for warning (above threshold)
    return rawValue > GAS_THRESHOLD_WARN;
}

bool GasSensor::isAlarm() {
    if (isWarmingUp()) return false;
    // Use >= to match StateMachine threshold check
    // At exactly 500 PPM, both isAlarm() and StateMachine will agree
    return rawValue >= GAS_THRESHOLD_ALARM;
}
