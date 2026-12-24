#include "ScaleManager.h"

ScaleManager::ScaleManager() {
    calibrationFactor = DEFAULT_SCALE_FACTOR;
    currentWeight = 0.0f;
}

void ScaleManager::begin() {
    // 1. Start Hardware
    scale.begin(PIN_LOADCELL_DOUT, PIN_LOADCELL_SCK);
    
    // 2. Set calibration factor
    scale.set_scale(calibrationFactor);
    
    // 3. Wait for hardware to stabilize
    delay(500); 
    
    // 4. TARE the scale (Assumes start with empty scale or known weight)
    tare();
    
    Serial.println("ScaleManager: Hardware started and tared.");
}

bool ScaleManager::checkConnection() {
    return scale.is_ready();
}

// Helper: Bubble Sort for median calculation
void ScaleManager::sort(float *arr, int n) {
    for (int i = 0; i < n - 1; i++) {
        for (int j = 0; j < n - i - 1; j++) {
            if (arr[j] > arr[j + 1]) {
                float temp = arr[j];
                arr[j] = arr[j + 1];
                arr[j + 1] = temp;
            }
        }
    }
}

float ScaleManager::readWeight() {
    float samples[FILTER_SAMPLES];

    // 1. Gather Samples
    for (int i = 0; i < FILTER_SAMPLES; i++) {
        // If the scale does not answer (loose cable, no power), get_units() waits for ever, and the
        // gas alarm with it. The main loop refuses NAN as a weight and goes on.
        if (!scale.wait_ready_timeout(500)) return NAN;
        
        // scale.get_units(1) reads a single conversion
        samples[i] = scale.get_units(1);
        // Small delay to allow ADC to settle
        delay(2); 
    }

    // 2. Sort samples to find median
    sort(samples, FILTER_SAMPLES);

    // 3. Pick the middle value (Median)
    float medianValue = samples[FILTER_SAMPLES / 2];

    // 4. Tiny noise filter (ignore near-zero noise)
    if (abs(medianValue) < 0.05) {
        medianValue = 0.0f;
    }

    currentWeight = medianValue;
    return currentWeight;
}

void ScaleManager::tare() {
    Serial.println("CMD: Taring Scale...");
    if (scale.wait_ready_timeout(1000)) {
        scale.tare();
    } else {
        Serial.println("ScaleManager: The scale does not answer.");
    }
}

void ScaleManager::setCalibrationFactor(float factor) {
    calibrationFactor = factor;
    scale.set_scale(calibrationFactor);
}

float ScaleManager::getCalibrationFactor() {
    return calibrationFactor;
}

void ScaleManager::powerDown() {
    scale.power_down();
}

void ScaleManager::powerUp() {
    scale.power_up();
}
