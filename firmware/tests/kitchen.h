// The simulated kitchen: everything around the device that is not its own code.
// The stand-ins in stubs/ read and write it, the scenarios control it.
#pragma once
#include <cstdint>
#include <map>
#include <string>
#include <vector>

struct Write { double time; std::string name, value; };     // one value that arrived in the database

struct Kitchen {
    int play = 0;                                           // the same scenario again, but some seconds later and with other noise

    // The clock moves only when the firmware waits in delay(), so a month passes in seconds
    uint64_t ms = 0;                                        // since the device was switched on
    uint64_t loop_must_end = UINT64_MAX;                    // later than this, the firmware hangs
    double started_at = 1760000000;                         // on the wall clock, in seconds since 1970
    bool clock_is_set = false;                              // the device asks the internet for the time

    // What the sensors feel
    double gas = 100, gas_noise = 4;                        // reading of the gas sensor (0-4095) and its trembling
    double kg = 20, scale_noise = 0.0028;                   // weight on the scale and its trembling, in kg
    double wild_values = 0;                                 // chance of each reading to be nonsense, e.g. 0.005
    bool scale_answers = true;                              // false: a loose cable

    // What the device does
    int pins[64] = {};
    bool show_serial = false;                               // print what it writes to the serial port

    // Phone, network and database
    bool phone_connected = false;
    bool wifi = true;
    std::map<std::string, std::string> cloud;               // path -> value
    std::vector<Write> writes;                              // everything that arrived, in order
    std::map<std::string, int> fail_writes;                 // the next n writes of this name do not arrive
    std::map<std::string, int> lose_answers;                // the next n arrive, but the device does not hear of it

    // Flash memory: it keeps its content without power
    std::map<std::string, std::string> files, settings = {{"ssid", "home"}, {"pass", "demo"}};
};
inline Kitchen kitchen;

// Random numbers from 0 to 1. An own generator instead of <random>, because every computer must get
// the same numbers: only then can a failure be repeated.
class Random {
    uint32_t state;

public:
    explicit Random(uint32_t seed) : state(seed) {}
    double next() { return (state = state * 1664525u + 1013904223u) / 4294967296.0; }
    double between(double low, double high) { return low + (high - low) * next(); }
    bool chance(double share) { return next() < share; }
};

// Trembling around 0 with standard deviation sd: the sum of 12 uniform numbers is nearly normal
inline double noise(double sd) {
    static Random random(7 + 1000003 * kitchen.play);
    double sum = 0;
    for (int i = 0; i < 12; i++) sum += random.next();
    return (sum - 6) * sd;
}

// Is this reading nonsense? See kitchen.wild_values
inline bool wild_value() {
    static Random random(8 + 1000003 * kitchen.play);
    return kitchen.wild_values > 0 && random.chance(kitchen.wild_values);
}
