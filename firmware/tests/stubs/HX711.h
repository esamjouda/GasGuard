// Stand-in for the HX711 library: load cell, amplifier and 24-bit converter.
#pragma once
#include <Arduino.h>

class HX711 {
    long offset = 0;
    float scale = 1;
    uint64_t next_number = 0;                                       // the chip measures 10 times per second

    long read() {
        while (!is_ready()) delay(1);                               // like the library: it waits for ever if the scale does not answer
        next_number = kitchen.ms + 100;
        double kg = kitchen.kg + noise(kitchen.scale_noise);
        long counts = std::lround(kg * 49835 + 120000);             // counts per kg, and counts of the empty scale
        return wild_value() ? 2 * counts : counts;                  // a missed clock pulse shifts all bits by one place
    }

    long read_average(int times) {
        long sum = 0;
        for (int i = 0; i < times; i++) sum += read();
        return sum / times;
    }

public:
    void begin(int, int) {}
    bool is_ready() { return kitchen.scale_answers && kitchen.ms >= next_number; }
    bool wait_ready_timeout(unsigned long timeout) {
        for (unsigned long start = millis(); millis() - start < timeout; delay(1)) if (is_ready()) return true;
        return false;
    }
    void set_scale(float counts_per_kg) { scale = counts_per_kg; }
    void tare(int times = 10) { offset = read_average(times); }
    float get_units(int times = 1) { return (read_average(times) - offset) / scale; }
    void power_down() {}
    void power_up() {}
};
