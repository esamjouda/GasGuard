#include "StateMachine.h"

void StateMachine::begin() {
    pinMode(PIN_LED_STATUS, OUTPUT);
    pinMode(PIN_BUZZER, OUTPUT);

    // Initialize weight buffer
    for(int i = 0; i < BUFFER_SIZE; i++) {
        weightBuffer[i] = 0.0f;
    }
    
    bufferIndex = 0;
    bufferFilled = false;
    currentSmoothedWeight = 0.0f;
    wasConsuming = false;
    stateEntryTime = 0;
    lastConsumptionTime = 0;
    
    currentState = GasState::IDLE; // Start in IDLE
}

void StateMachine::setOutputs(bool led, bool buzzer) {
    digitalWrite(PIN_LED_STATUS, led ? HIGH : LOW);
    digitalWrite(PIN_BUZZER, buzzer ? HIGH : LOW);
}

// STATIC HELPER: Calculate Trimmed Mean
// Creates a copy to avoid mutating the original array
float StateMachine::calculateTrimmedMean(float* data, int size) {
    if (size < 5) return 0.0f;
    if (size > 15) return 0.0f; // Limit to prevent stack overflow

    // 1. Create a local copy to sort
    float sorted[15]; 
    memcpy(sorted, data, size * sizeof(float));

    // 2. Sort the copy (Bubble sort)
    for (int i = 0; i < size - 1; i++) {
        for (int j = 0; j < size - i - 1; j++) {
            if (sorted[j] > sorted[j + 1]) {
                float temp = sorted[j];
                sorted[j] = sorted[j + 1];
                sorted[j + 1] = temp;
            }
        }
    }

    // 3. Discard 2 smallest and 2 largest
    float sum = 0.0f;
    int count = 0;
    
    int start = 2; 
    int end = size - 2; 

    for (int i = start; i < end; i++) {
        sum += sorted[i];
        count++;
    }

    if (count == 0) return 0.0f;
    return sum / count;
}

float StateMachine::getRateOfChange() {
    // Compare current weight to oldest available sample (up to 60 mins ago)
    if (!bufferFilled && bufferIndex < 1) return 0.0f; 
    
    int oldIndex = bufferFilled ? (bufferIndex + 1) % BUFFER_SIZE : 0;
    return (weightBuffer[oldIndex] - currentSmoothedWeight);
}

float StateMachine::getShortTermDelta() {
    // Compare to 1 minute ago
    if (!bufferFilled && bufferIndex < 1) return 0.0f;
    
    int previousMinuteIndex = (bufferIndex - 1 + BUFFER_SIZE) % BUFFER_SIZE;
    return (weightBuffer[previousMinuteIndex] - currentSmoothedWeight);
}

// FIX: Improved refill delta calculation with proper buffer handling
float StateMachine::getRefillDelta() {
    // Calculate how many valid samples we have
    int validSamples = bufferFilled ? BUFFER_SIZE : bufferIndex;
    
    // Need at least REFILL_WINDOW_MINUTES samples to compare
    if (validSamples < StateConfig::REFILL_WINDOW_MINUTES) {
        return 0.0f;
    }
    
    // Get the index for REFILL_WINDOW_MINUTES ago
    int oldIndex = (bufferIndex - StateConfig::REFILL_WINDOW_MINUTES + BUFFER_SIZE) % BUFFER_SIZE;
    
    // Return difference: oldWeight - currentWeight
    // Positive = consumption (weight decreased)
    // Negative = refill (weight increased)
    return (weightBuffer[oldIndex] - currentSmoothedWeight);
}

bool StateMachine::isConsuming() {
    float delta1Min = getShortTermDelta(); 

    // Hysteresis to prevent rapid state flipping
    if (wasConsuming) {
        // Need lower threshold to STOP detecting consumption
        if (delta1Min < StateConfig::STOP_CONSUMPTION_1MIN) {
            wasConsuming = false;
        }
    } else {
        // Need higher threshold to START detecting consumption
        if (delta1Min > StateConfig::LOW_CONSUMPTION_1MIN) {
            wasConsuming = true;
        }
    }
    return wasConsuming;
}

// Force LEAK state without touching history buffer
// Returns true if state changed
// 
// NOTE: The caller (main loop) should check isWarmingUp() before calling this!
// This function trusts that gasPPM is valid (i.e., not during warmup)
bool StateMachine::setAlarmState(int gasPPM, unsigned long now) {
    // Use >= for consistency with GasSensor::isAlarm()
    if (gasPPM >= GAS_THRESHOLD_ALARM) {
        if (currentState != GasState::LEAK) {
            currentState = GasState::LEAK;
            stateEntryTime = now;
            wasConsuming = false;
            setOutputs(true, true); // LED and Buzzer ON
            return true; // State changed
        }
        // Already in LEAK, just ensure outputs are on
        setOutputs(true, true);
    }
    return false; // No state change
}

// Check if we should exit LEAK state
// Returns true if state changed
bool StateMachine::checkAlarmClear(int gasPPM, unsigned long now) {
    if (currentState == GasState::LEAK) {
        if (gasPPM < StateConfig::GAS_CLEAR_PPM) {
            currentState = GasState::IDLE;
            stateEntryTime = now;
            setOutputs(false, false); // LED and Buzzer OFF
            return true; // State changed
        }
    }
    return false;
}

// MAIN UPDATE - Call this ONCE PER MINUTE only!
// 
// NOTE: The caller (main loop) should check isWarmingUp() before calling this!
// During warmup, either don't call this function, or pass gasPPM = 0
bool StateMachine::update(float rawWeight, int gasPPM, unsigned long now) {
    GasState oldState = currentState;

    // Store current weight
    currentSmoothedWeight = rawWeight; 
    
    // Auto-fill buffer on first valid reading to prevent false deltas
    if (!bufferFilled && bufferIndex == 0 && weightBuffer[0] == 0.0f) {
        if (currentSmoothedWeight > 0.1f) {
            for(int i = 0; i < BUFFER_SIZE; i++) {
                weightBuffer[i] = currentSmoothedWeight;
            }
            bufferFilled = true;
            Serial.printf("[SM] Buffer initialized with %.4f kg\n", currentSmoothedWeight);
        }
    }

    // Check consumption BEFORE advancing buffer (uses previous minute's data)
    bool consuming = isConsuming();

    // Advance the history buffer (THIS IS WHY update() must be called once/minute)
    weightBuffer[bufferIndex] = currentSmoothedWeight;
    bufferIndex = (bufferIndex + 1) % BUFFER_SIZE;
    if (bufferIndex == 0) bufferFilled = true;

    // --- LEAK LOGIC ---
    // Use >= for consistency with GasSensor::isAlarm()
    // NOTE: Caller should ensure gasPPM is 0 or not provided during warmup
    if (gasPPM >= GAS_THRESHOLD_ALARM) {
        if (currentState != GasState::LEAK) {
            currentState = GasState::LEAK;
            stateEntryTime = now;
            wasConsuming = false; 
        }
        setOutputs(true, true);
        return (currentState != oldState);
    }
    
    // Check if we're exiting LEAK state
    if (currentState == GasState::LEAK) {
        if (gasPPM < StateConfig::GAS_CLEAR_PPM) {
            currentState = GasState::IDLE;
            stateEntryTime = now;
        } else {
            return false; // Still in LEAK, no change
        }
    }
    
    // Normal operation - outputs off
    setOutputs(false, false);

    // --- REFILL LOGIC ---
    // Use shorter window for more responsive refill detection
    float refillChange = getRefillDelta();
    // Negative refillChange = weight increased (refill)
    if (refillChange < -StateConfig::REFILL_THRESHOLD) { 
        if (currentState != GasState::REFILL) {
            currentState = GasState::REFILL;
            stateEntryTime = now;
            Serial.printf("[SM] REFILL detected: %.3f kg change\n", refillChange);
            
            // Reset buffer with new weight to prevent false consumption after refill
            for(int i = 0; i < BUFFER_SIZE; i++) {
                weightBuffer[i] = currentSmoothedWeight;
            }
            bufferFilled = false;
            bufferIndex = 0; 
            wasConsuming = false; 
        }
        return (currentState != oldState);
    }
    
    if (currentState == GasState::REFILL) {
        if (now - stateEntryTime > StateConfig::REFILL_DISPLAY_TIME) {
            currentState = GasState::IDLE;
        }
        return (currentState != oldState);
    }

    // --- COOKING LOGIC ---
    // Sanity check: reject unrealistic consumption rates (e.g., someone lifted cylinder)
    if (currentState == GasState::COOKING_STARTING || currentState == GasState::COOKING_ACTIVE) {
        float shortDelta = getShortTermDelta();
        if (shortDelta > StateConfig::MAX_REALISTIC_RATE_1MIN) {
            Serial.printf("[SM] Unrealistic rate detected: %.4f kg/min. Resetting.\n", shortDelta);
            currentState = GasState::IDLE;
            wasConsuming = false; 
            return (currentState != oldState);
        }
    }

    switch (currentState) {
        case GasState::IDLE:
            if (consuming) {
                currentState = GasState::COOKING_STARTING;
                stateEntryTime = now;
                lastConsumptionTime = now; 
            }
            break;

        case GasState::COOKING_STARTING:
            if (consuming) {
                lastConsumptionTime = now;
                if (now - stateEntryTime >= StateConfig::COOKING_CONFIRM_TIME) {
                    currentState = GasState::COOKING_ACTIVE;
                    Serial.println("[SM] Cooking confirmed - ACTIVE");
                }
            } else {
                // If no consumption for 1 minute, cancel cooking detection
                if (now - lastConsumptionTime >= 60000) {
                    currentState = GasState::IDLE;
                    wasConsuming = false; 
                }
            }
            break;

        case GasState::COOKING_ACTIVE:
            if (consuming) {
                lastConsumptionTime = now;
            } else {
                currentState = GasState::COOKING_ENDING;
                stateEntryTime = now;
            }
            break;

        case GasState::COOKING_ENDING:
            if (consuming) {
                // Resume cooking
                currentState = GasState::COOKING_ACTIVE;
                lastConsumptionTime = now;
            } else {
                if (now - stateEntryTime >= StateConfig::COOKING_END_TIMEOUT) {
                    currentState = GasState::IDLE;
                    wasConsuming = false;
                    Serial.println("[SM] Cooking session ended");
                }
            }
            break;

        default: 
            break;
    }

    return (currentState != oldState);
}

GasState StateMachine::getState() { 
    return currentState; 
}

String StateMachine::getStateName() {
    switch (currentState) {
        case GasState::IDLE:             return "Safe";
        case GasState::COOKING_STARTING: return "Cooking"; 
        case GasState::COOKING_ACTIVE:   return "Cooking";
        case GasState::COOKING_ENDING:   return "Cooking";
        case GasState::REFILL:           return "Refill";
        case GasState::LEAK:             return "LEAK ALERT";
        default:                         return "Unknown";
    }
}
