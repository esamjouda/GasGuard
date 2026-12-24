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

// Weight lost in the last `minutes` minutes (positive = consumption).
// Call it before the new weight is stored in the buffer.
float StateMachine::getWeightLoss(int minutes) {
    if (!bufferFilled && bufferIndex < 1) return 0.0f;
    
    int oldIndex = (bufferIndex - minutes + BUFFER_SIZE) % BUFFER_SIZE;
    return (weightBuffer[oldIndex] - currentSmoothedWeight);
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

bool StateMachine::isConsuming(float windowLoss) {
    // Hysteresis to prevent rapid state flipping
    if (wasConsuming) {
        // Need lower threshold to STOP detecting consumption
        if (windowLoss < StateConfig::STOP_CONSUMPTION) {
            wasConsuming = false;
        }
    } else {
        // Need higher threshold to START detecting consumption
        if (windowLoss > StateConfig::START_CONSUMPTION) {
            wasConsuming = true;
        }
    }
    return wasConsuming;
}

bool StateMachine::isAlarmActive(int gasPPM) {
    return gasPPM >= (currentState == GasState::LEAK ? StateConfig::GAS_CLEAR_PPM : GAS_THRESHOLD_ALARM);
}

// Force LEAK state without touching history buffer
// Returns true if state changed
// 
// NOTE: The caller (main loop) should check isWarmingUp() before calling this!
// This function trusts that gasPPM is valid (i.e., not during warmup)
bool StateMachine::setAlarmState(int gasPPM, unsigned long now) {
    if (isAlarmActive(gasPPM)) {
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

    // Sanity check: the cylinder was lifted or moved. Start the history again from the new weight.
    // This must run BEFORE the new weight is stored, otherwise it is compared with itself.
    if (getWeightLoss(1) > StateConfig::MAX_REALISTIC_RATE_1MIN) {
        Serial.printf("[SM] Unrealistic rate detected: %.4f kg/min. Resetting.\n", getWeightLoss(1));
        for(int i = 0; i < BUFFER_SIZE; i++) {
            weightBuffer[i] = currentSmoothedWeight;
        }
        wasConsuming = false;
        if (currentState == GasState::COOKING_STARTING || currentState == GasState::COOKING_ACTIVE ||
            currentState == GasState::COOKING_ENDING) {
            currentState = GasState::IDLE;
            stateEntryTime = now;
        }
        return (currentState != oldState);
    }

    // Check consumption BEFORE advancing buffer (uses previous minutes' data)
    float windowLoss = getWeightLoss(StateConfig::CONSUMPTION_WINDOW_MINUTES);
    bool consuming = isConsuming(windowLoss);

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
        // The minute in which the refill was noticed can mix the old and the new cylinder. This one shows
        // only the new weight, so the history starts with it. Otherwise cooking stays unseen for five minutes.
        for(int i = 0; i < BUFFER_SIZE; i++) {
            weightBuffer[i] = currentSmoothedWeight;
        }
        if (now - stateEntryTime > StateConfig::REFILL_DISPLAY_TIME) {
            currentState = GasState::IDLE;
        }
        return (currentState != oldState);
    }

    // --- COOKING LOGIC ---
    cookingEndWeight = currentSmoothedWeight;
    
    switch (currentState) {
        case GasState::IDLE:
            if (consuming) {
                currentState = GasState::COOKING_STARTING;
                stateEntryTime = now;
                lastConsumptionTime = now; 
                cookingStartWeight = currentSmoothedWeight + windowLoss;
            }
            break;

        case GasState::COOKING_STARTING:
            if (consuming) {
                // The weight must keep falling. A single step (the hose was moved, something was taken off
                // the cylinder) also stays in the window for minutes, but it does not grow. It can spread
                // over two one-minute averages, so compare with the first one after cooking was noticed.
                if (lastConsumptionTime == stateEntryTime) {
                    confirmBaseWeight = currentSmoothedWeight;
                } else if (confirmBaseWeight - currentSmoothedWeight > StateConfig::CONFIRM_CONSUMPTION) {
                    currentState = GasState::COOKING_ACTIVE;
                    Serial.println("[SM] Cooking confirmed - ACTIVE");
                }
                lastConsumptionTime = now;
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

float StateMachine::getCookingStartWeight() {
    return cookingStartWeight;
}

float StateMachine::getCookingEndWeight() {
    return cookingEndWeight;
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
