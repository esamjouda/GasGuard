// Stand-in for the Arduino core: only the parts that the firmware uses.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <string>
#include "kitchen.h"

using std::abs;     // like the real core: abs() must not cut off decimals

// ---------------------------------------------------------------- text
class String : public std::string {
public:
    String(const char* text = "") : std::string(text) {}
    String(const std::string& text) : std::string(text) {}
    explicit String(int number) : std::string(std::to_string(number)) {}
    explicit String(unsigned long number) : std::string(std::to_string(number)) {}

    char charAt(size_t i) const { return i < size() ? (*this)[i] : 0; }
    String substring(size_t from, size_t to = npos) const { return String(substr(from, to - from)); }
    bool startsWith(const char* text) const { return rfind(text, 0) == 0; }
    void trim() {
        while (!empty() && isspace((unsigned char)back())) pop_back();
        while (!empty() && isspace((unsigned char)front())) erase(0, 1);
    }
    void replace(const std::string& old, const std::string& now) {
        for (size_t at = 0; (at = find(old, at)) != npos; at += now.size()) std::string::replace(at, old.size(), now);
    }
};

inline char* dtostrf(double number, int width, int decimals, char* target) {
    std::sprintf(target, "%*.*f", width, decimals, number);
    return target;
}

// ---------------------------------------------------------------- time
inline unsigned long millis() { return uint32_t(kitchen.ms); }      // 32 bits: starts again at 0 after 49.7 days
inline void delay(unsigned long ms) {
    kitchen.ms += ms;
    if (kitchen.ms > kitchen.loop_must_end) { std::puts("the firmware HANGS"); std::exit(3); }
}

inline void configTime(long, int, const char*) { kitchen.clock_is_set = true; }
inline bool getLocalTime(tm*, uint32_t) { return kitchen.clock_is_set; }
inline time_t kitchen_time(time_t* now) { return *now = time_t(kitchen.started_at + kitchen.ms / 1000); }
#define time(now) kitchen_time(now)                                 // otherwise the firmware would see the clock of the PC

// ---------------------------------------------------------------- pins
constexpr int LOW = 0, HIGH = 1, INPUT = 0, OUTPUT = 1;
inline void pinMode(int, int) {}
inline void digitalWrite(int pin, int level) { kitchen.pins[pin] = level; }
inline void analogReadResolution(int) {}
inline int analogRead(int) {                                        // 12 bits: 0 to 4095
    if (wild_value()) return 4095;
    return std::clamp(int(std::lround(kitchen.gas + noise(kitchen.gas_noise))), 0, 4095);
}

// ---------------------------------------------------------------- serial port and chip
class Stream {
public:
    virtual ~Stream() = default;
    virtual size_t write(uint8_t byte) = 0;
};

class SerialPort : public Stream {
public:
    void begin(long) {}
    size_t write(uint8_t byte) override { if (kitchen.show_serial) std::putchar(byte); return 1; }
    void print(const String& text) { if (kitchen.show_serial) std::printf("%s", text.c_str()); }
    void println(const String& text) { if (kitchen.show_serial) std::printf("%9.1f s  %s\n", kitchen.ms / 1000.0, text.c_str()); }
    template <class... Values> void printf(const char* format, Values... values) {
        if (kitchen.show_serial) std::printf(format, values...);
    }
};
inline SerialPort Serial;

struct Chip {
    int getFreeHeap() { return 100000; }                            // memory problems cannot be found on the PC
    void restart() { std::exit(3); }                                // no scenario may get here
};
inline Chip ESP;
