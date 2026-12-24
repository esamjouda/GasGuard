// 41 scenarios for the complete firmware in a simulated kitchen. README.md explains how it works.
//
// Each SCENARIO is one test: it lets the device live through something, looks at the buzzer and at what the
// cloud received, and says whether that is right. It runs in its own process, like a device that was just
// switched on. test_firmware.py starts them all.

#include "GasGuard_Firmware.ino"

#include <functional>

using std::string;

constexpr double MINUTE = 60, HOUR = 3600, DAY = 24 * HOUR;     // seconds
constexpr int CLEAN_AIR = 100, GAS_LEAK = 900;                  // sensor readings: the alarm starts at 300 and ends below 270

struct Result { bool ok; string text; };
std::map<string, Result (*)()> all_scenarios;

// Defines a function and puts it into the list above, like TEST() in GoogleTest
#define SCENARIO(name) Result name(); bool name##_listed = all_scenarios.emplace(#name, name).second; Result name()

// ================================================================ what a scenario can do

// Lets time pass: loop() runs again and again, and every delay() in it moves the clock.
// If loop() does not return within a minute, the firmware hangs, and the scenario ends
void run(double seconds, std::function<void()> look = [] {}) {
    double end = kitchen.ms + seconds * 1000;
    while (kitchen.ms < end) {
        look();
        kitchen.loop_must_end = kitchen.ms + 60000;
        loop();
    }
}

// Switches the device on. It sets the zero point of the scale at each start, so the cylinder must come afterwards
void power_on(bool cylinder_already_on_scale = false) {
    double cylinder = kitchen.kg;
    if (!cylinder_already_on_scale) kitchen.kg = 0;
    kitchen.loop_must_end = 60000;
    setup();
    kitchen.kg = cylinder;
    run(65 + 5 * kitchen.play);                                 // the gas sensor warms up for 60 seconds
}

// The stove burns: the cylinder becomes lighter
void burn(double minutes, double grams_per_minute) {
    uint64_t last = kitchen.ms;
    run(minutes * MINUTE, [&] {
        kitchen.kg -= grams_per_minute / 1000 * (kitchen.ms - last) / 60000.0;
        last = kitchen.ms;
    });
}

// The app sends a command over Bluetooth
void phone_connects() { BLEDevice::server.phone_connects(); }
void phone_sends(const char* command) {
    phone_connects();
    BLEDevice::server.service.characteristics[CHAR_UUID_COMMAND].written_by_phone(command);
}

// ================================================================ what a scenario can see

double now() { return kitchen.ms / 1000.0; }
bool buzzer() { return kitchen.pins[PIN_BUZZER] == HIGH; }
bool light() { return kitchen.pins[PIN_LED_STATUS] == HIGH; }
string cloud_status() { return kitchen.cloud[dbRoot + "/status"]; }
string phone_shows(const char* uuid) { return BLEDevice::server.service.characteristics[uuid].shown_on_phone(); }
const string PHONE_SAFE(1, 1), PHONE_LEAK(1, 6);                // the status is one byte, the app knows these numbers

// Counts how often the buzzer goes on or off. Give it to run()
struct BuzzerSwitches {
    int count = 0;
    bool before = false;
    void operator()() { count += buzzer() != before; before = buzzer(); }
};

// Everything of this name that the cloud received since then
std::vector<Write> received(const string& name, double since = 0) {
    std::vector<Write> found;
    for (auto& write : kitchen.writes) if (write.name == name && write.time >= since) found.push_back(write);
    return found;
}

// The cloud function (not part of these tests) sends an alert when the status CHANGES to LEAK
int alerts(double since) {
    int count = 0;
    string status = "SAFE";
    for (auto& write : received("status", since)) {
        count += write.value == "LEAK" && status != "LEAK";
        status = write.value;
    }
    return count;
}

// The cooking sessions in the database
struct Sessions { int count = 0; double grams = 0, minutes = 0, start_time = 0; string key; };
Sessions sessions() {
    Sessions all;
    for (auto& [path, value] : kitchen.cloud) {
        if (path.find("/sessions/") == string::npos) continue;
        FirebaseJson json;
        FirebaseJsonData kg, seconds, start;
        json.setJsonData(value);
        json.get(kg, "weight_consumed_kg");
        json.get(seconds, "duration_sec");
        json.get(start, "start_time");
        all.count++;
        all.grams += kg.number * 1000;
        all.minutes += seconds.number / 60;
        all.start_time = start.number;
        all.key = path.substr(path.rfind('/') + 1);
    }
    return all;
}

bool near(double value, double expected, double tolerance) { return std::abs(value - expected) <= tolerance; }
string say(double number, int decimals = 0) { char text[40]; std::snprintf(text, sizeof text, "%.*f", decimals, number); return text; }

// ================================================================ the alarm, and what the cloud learns

// An ACK without an alarm used to be remembered. It silenced the buzzer of the next real leak
SCENARIO(ack_without_alarm) {
    power_on();
    phone_sends("ACK");
    run(1 * HOUR);
    kitchen.gas = GAS_LEAK;
    run(10);
    return {buzzer(), buzzer() ? "buzzer on" : "buzzer SILENT"};
}

// "I have seen it" stops the noise, but the light stays on as long as there is gas
SCENARIO(ack_silences_only_this_leak) {
    power_on();
    kitchen.gas = GAS_LEAK;
    run(10);
    bool rings = buzzer() && light();
    phone_sends("ACK");
    run(5);
    bool silenced = !buzzer() && light();
    kitchen.gas = CLEAN_AIR;
    run(2 * MINUTE);
    bool dark = !light();
    kitchen.gas = GAS_LEAK;
    run(10);
    return {rings && silenced && dark && buzzer(), string(rings ? "rings" : "SILENT") + (silenced ? ", silenced with the light on" : ", NOT silenced with the light on") + (buzzer() ? ", the next one rings" : ", the next one is SILENT")};
}

// The leak is over before the connection to the cloud is open. It must arrive all the same, with its own gas
// value. SAFE follows 15 seconds later: the cloud function needs that time to store the alert that SAFE closes
SCENARIO(leak_of_three_seconds) {
    power_on();
    run(5 * MINUTE);
    double start = now();
    kitchen.gas = GAS_LEAK;
    run(3);
    kitchen.gas = CLEAN_AIR;
    run(2 * MINUTE);
    auto status = received("status", start), gas = received("gas_ppm", start);
    if (status.size() != 2 || gas.size() != 2) return {false, "the cloud received " + say(status.size()) + " status report(s)"};
    double pause = status[1].time - status[0].time;
    bool ok = status[0].value == "LEAK" && std::stoi(gas[0].value) > 700 && status[1].value == "SAFE" && std::stoi(gas[1].value) < 200 && pause >= 15;
    return {ok, "the cloud received " + status[0].value + " with " + gas[0].value + ", then " + status[1].value + " after " + say(pause) + " s"};
}

// The power failed during a leak, so the cloud still says LEAK. The next leak would not change
// the status, and nobody would get a message
SCENARIO(power_cut_during_leak) {
    kitchen.cloud["/devices/GasGuard_A4CF12000001/status"] = "LEAK";
    power_on();
    run(1 * MINUTE);
    return {cloud_status() == "SAFE", "the cloud says " + cloud_status()};
}

SCENARIO(restart_while_gas_leaks) {
    kitchen.gas = GAS_LEAK;
    power_on();
    run(30);
    auto status = received("status");
    bool ok = buzzer() && status.size() == 1 && status[0].value == "LEAK";
    return {ok, string(buzzer() ? "buzzer on" : "buzzer SILENT") + ", the cloud received " + (status.empty() ? "nothing" : status[0].value)};
}

// Finished sessions wait in the flash memory. They used to wait there until the next leak opened a connection.
// The name of a session is its start time in milliseconds, as the app expects it
SCENARIO(session_reaches_the_cloud) {
    power_on();
    run(10 * MINUTE);
    double flame_on = (kitchen.started_at + now()) * 1000;
    burn(20, 9.1);
    run(3 * HOUR);
    auto all = sessions();
    bool named = near(std::atof(all.key.c_str()), flame_on, 5 * MINUTE * 1000) && near(std::atof(all.key.c_str()), all.start_time, 1);
    return {all.count == 1 && named, all.count ? "stored as " + all.key : "nothing arrived"};
}

// The answer of the cloud gets lost, so the device sends the session again. The start time is its name:
// the second one replaces the first
SCENARIO(session_is_sent_twice) {
    kitchen.lose_answers["session"] = 1;
    power_on();
    run(10 * MINUTE);
    burn(20, 9.1);
    run(3 * HOUR);
    return {received("session").size() == 2 && sessions().count == 1, "sent " + say(received("session").size()) + " times, stored " + say(sessions().count) + " time(s)"};
}

// Two limits (on at 300, off below 270) keep the alarm steady. With one limit the buzzer switched all the time
SCENARIO(noise_at_the_limit) {
    power_on();
    double start = now(), drift = 0;
    BuzzerSwitches switches;
    kitchen.gas_noise = 15;
    run(1 * MINUTE, [&] {
        drift = 0.97 * drift + noise(1);                        // the air is nearly still: +-4 around the limit
        kitchen.gas = 300 + drift;
        switches();
    });
    bool rings = buzzer();
    kitchen.gas = CLEAN_AIR;
    run(1 * MINUTE);
    return {rings && switches.count == 1 && alerts(start) == 1, say(switches.count) + " buzzer switch(es), " + say(alerts(start)) + " alert(s)"};
}

// The button "Test Alarm" in the app rings for half a second. During a real alarm it must not stop the buzzer
SCENARIO(test_button_during_alarm) {
    power_on();
    phone_sends("TEST_BUZZER");
    run(0.3);
    bool test_rings = buzzer();
    run(2);
    test_rings = test_rings && !buzzer();
    kitchen.gas = GAS_LEAK;
    run(5);
    kitchen.gas = 285;                                          // between the two limits: the alarm goes on
    run(5);
    bool holds = buzzer(), goes_on = true;
    phone_sends("TEST_BUZZER");
    run(5, [&] { goes_on = goes_on && buzzer(); });
    return {test_rings && holds && goes_on, string(test_rings ? "the test rings" : "the test does NOT ring") + (holds ? ", the alarm holds at 285" : ", the alarm STOPS at 285") + (goes_on ? " and during the test" : ", INTERRUPTED by the test")};
}

SCENARIO(second_leak_after_five_seconds) {
    power_on();
    kitchen.gas = GAS_LEAK;
    run(10);
    phone_sends("ACK");
    run(2);
    kitchen.gas = CLEAN_AIR;
    run(5);
    kitchen.gas = GAS_LEAK;
    run(10);
    bool rings = buzzer();
    kitchen.gas = CLEAN_AIR;
    run(1 * MINUTE);
    return {rings && cloud_status() == "SAFE", string(rings ? "rings" : "SILENT") + ", in the end the cloud says " + cloud_status()};
}

// "acknowledged = true" of an old leak is still in the cloud, and the new report does not get through.
// The device must not take the old answer for the new one
SCENARIO(old_ack_in_the_cloud) {
    power_on();
    run(5 * MINUTE);
    kitchen.cloud[dbRoot + "/acknowledged"] = "true";
    kitchen.fail_writes["status"] = 200;
    kitchen.gas = GAS_LEAK;
    run(40);
    return {buzzer(), buzzer() ? "rings" : "SILENT"};
}

// The report waits until the Wi-Fi is back, and then the first try fails too. LEAK must still arrive before SAFE,
// otherwise the cloud says LEAK for ever
SCENARIO(leak_without_wifi) {
    power_on();
    run(2 * MINUTE);
    double start = now();
    kitchen.wifi = false;
    kitchen.fail_writes["status"] = 1;
    kitchen.gas = GAS_LEAK;
    run(1 * MINUTE);
    bool rings = buzzer();
    kitchen.gas = CLEAN_AIR;
    run(10 * MINUTE);
    kitchen.wifi = true;
    run(2 * MINUTE);
    auto status = received("status", start);
    bool reported = status.size() == 2 && status[0].value == "LEAK" && status[1].value == "SAFE";
    return {rings && reported, string(rings ? "rings" : "SILENT") + (reported ? ", LEAK and SAFE arrive later" : ", the cloud does NOT receive LEAK, then SAFE")};
}

// ================================================================ cooking

// 1.5, 3, 5 and 7 kW. A loss of 6 g in one minute used to be needed, so a normal burner was never noticed
SCENARIO(four_burners) {
    power_on();
    run(20 * MINUTE);
    bool ok = true;
    string text;
    for (double rate : {2.0, 3.9, 6.5, 9.1}) {
        auto before = sessions();
        burn(20, rate);
        run(1.5 * HOUR);
        auto after = sessions();
        double grams = after.grams - before.grams, minutes = after.minutes - before.minutes;
        ok = ok && after.count == before.count + 1 && near(grams, 20 * rate, 8) && near(minutes, 20, 4);
        text += (text.empty() ? "" : "; ") + say(rate, 1) + " g/min: " + say(grams) + " of " + say(20 * rate) + " g in " + say(minutes) + " min";
    }
    return {ok, text};
}

SCENARIO(month_without_cooking) {
    power_on();
    run(30 * DAY);
    return {sessions().count == 0, say(sessions().count) + " false sessions"};
}

SCENARIO(cylinder_lifted) {
    power_on();
    run(20 * MINUTE);
    double cylinder = kitchen.kg;
    bool cooking = false;
    auto look = [&] { cooking = cooking || machine.getStateName() == "Cooking"; };
    kitchen.kg = 0;
    run(3 * MINUTE, look);
    kitchen.kg = cylinder;
    run(30 * MINUTE, look);
    return {!cooking && sessions().count == 0, cooking ? "the app shows Cooking" : "no cooking"};
}

SCENARIO(cylinder_lifted_while_cooking) {
    power_on();
    run(20 * MINUTE);
    burn(15, 9.1);
    double cylinder = kitchen.kg;
    kitchen.kg = 0;
    run(3 * MINUTE);
    kitchen.kg = cylinder;
    run(1 * HOUR);
    auto all = sessions();
    return {all.count == 1 && near(all.grams, 136, 15), say(all.count) + " session(s), " + say(all.grams) + " of 136 g"};
}

SCENARIO(empty_cylinder_exchanged) {
    power_on();
    run(20 * MINUTE);
    kitchen.kg = 0;
    run(10 * MINUTE);
    kitchen.kg = 28;
    bool refill = false;
    run(20 * MINUTE, [&] { refill = refill || machine.getState() == GasState::REFILL; });
    burn(20, 9.1);
    run(1 * HOUR);
    return {refill && sessions().count == 1, string(refill ? "refill noticed, " : "refill NOT noticed, ") + say(sessions().count) + " session(s)"};
}

SCENARIO(one_week_of_meals) {
    power_on();
    run(20 * MINUTE);
    for (int day = 0; day < 7; day++) {
        for (double minutes : {10, 25, 40}) {
            burn(minutes, 3.9);
            run(5 * HOUR);
        }
    }
    auto all = sessions();
    double burned = 7 * (10 + 25 + 40) * 3.9;
    return {all.count == 21 && near(all.grams, burned, 0.05 * burned), say(all.count) + " of 21 sessions, " + say(all.grams) + " of " + say(burned) + " g"};
}

// After a power cut the cylinder is on the scale at the start, so the scale shows 0 and then negative weights
SCENARIO(zero_point_lost) {
    power_on(true);
    run(20 * MINUTE);
    for (int meal = 0; meal < 6; meal++) {
        burn(30, 3.9);
        run(3 * HOUR);
    }
    return {near(sessions().count, 6, 1) && near(sessions().grams, 702, 140), say(sessions().count) + " of 6 sessions, " + say(sessions().grams) + " of 702 g"};
}

SCENARIO(low_flame_in_between) {
    power_on();
    run(20 * MINUTE);
    burn(10, 3.9);
    burn(15, 0.8);
    burn(10, 3.9);
    run(1 * HOUR);
    return {sessions().count == 1 && near(sessions().grams, 90, 8), say(sessions().count) + " session(s), " + say(sessions().grams) + " of 90 g"};
}

SCENARIO(week_with_a_noisy_scale) {
    kitchen.scale_noise *= 2;
    power_on();
    run(7 * DAY);
    return {sessions().count == 0, say(sessions().count) + " false sessions"};
}

// ================================================================ found by asking "what else could happen?"

// Known problem: the alarm ends as soon as the gas falls below 270, so a cloud that comes and goes restarts it.
// The air moves at random around the limit, and the sensor follows slowly
SCENARIO(gas_cloud_drifts) {
    power_on();
    double start = now(), air = 0, sensor = 0;
    uint64_t last = kitchen.ms;
    run(10 * MINUTE, [&] {
        double seconds = (kitchen.ms - last) / 1000.0;
        last = kitchen.ms;
        air += -air * seconds / 3 + noise(100 * std::sqrt(2 * seconds / 3));
        sensor += (air - sensor) * seconds / 8;
        kitchen.gas = 300 + sensor;
    });
    kitchen.gas = CLEAN_AIR;
    run(3 * MINUTE);
    bool calm = alerts(start) == 1 || alerts(start) == 2;
    return {calm && cloud_status() == "SAFE", say(alerts(start)) + " alert(s) in ten minutes, in the end the cloud says " + cloud_status()};
}

// The ACK of leak 1 could not be sent. When the Wi-Fi comes back, it must not silence leak 2
SCENARIO(ack_that_was_never_sent) {
    power_on();
    run(2 * MINUTE);
    kitchen.wifi = false;
    kitchen.gas = GAS_LEAK;
    run(10);
    phone_sends("ACK");
    run(5);
    bool silenced = !buzzer();
    kitchen.gas = CLEAN_AIR;
    run(30);
    kitchen.gas = GAS_LEAK;
    run(5);
    kitchen.wifi = true;
    run(40);
    return {silenced && buzzer(), string(silenced ? "" : "leak 1 NOT silenced, ") + (buzzer() ? "leak 2 rings" : "leak 2 is SILENT")};
}

// Status, gas value and "acknowledged = false" must arrive together or not at all: the cloud function
// reads the gas value as soon as the status has changed
SCENARIO(half_a_report) {
    power_on();
    run(5 * MINUTE);
    double start = now();
    kitchen.cloud[dbRoot + "/acknowledged"] = "true";
    kitchen.fail_writes["acknowledged"] = 1;
    kitchen.gas = GAS_LEAK;
    run(40);
    auto status = received("status", start), gas = received("gas_ppm", start), ack = received("acknowledged", start);
    bool together = !status.empty() && !gas.empty() && !ack.empty() && status[0].time == gas[0].time && status[0].time == ack[0].time;
    return {buzzer() && together, string(buzzer() ? "rings" : "SILENT") + (together ? ", the whole report arrived at once" : ", the report did NOT arrive as a whole")};
}

// Known problem: the jump can fall into the middle of a minute and spread over two averages. Then each half is
// below the limit of 30 g and counts as burned gas
SCENARIO(cylinder_pushed_while_cooking) {
    power_on();
    run(20 * MINUTE);
    burn(15, 3.9);
    kitchen.kg -= 0.040;                                        // the scale suddenly shows 40 g less
    burn(1, 3.9);
    run(1 * HOUR);
    return {sessions().count >= 1 && near(sessions().grams, 62, 12), say(sessions().count) + " session(s), " + say(sessions().grams) + " of 62 g"};
}

SCENARIO(cylinder_exchanged_after_cooking) {
    power_on();
    run(20 * MINUTE);
    burn(20, 3.9);
    kitchen.kg += 12;
    run(30 * MINUTE);
    auto all = sessions();
    return {all.count == 1 && near(all.grams, 78, 10) && near(all.minutes, 20, 4), say(all.count) + " session(s), " + say(all.grams) + " of 78 g in " + say(all.minutes) + " of 20 min"};
}

// A moved hose changes the weight once. Cooking goes on: only a weight that keeps falling counts
SCENARIO(two_hundred_single_steps) {
    power_on();
    run(20 * MINUTE);
    for (int i = 0; i < 200; i++) {
        kitchen.kg -= (6 + i % 23) / 1000.0;                    // 6 to 28 g
        run(25 * MINUTE + 7 * (i % 11));
    }
    return {sessions().count <= 2, say(sessions().count) + " false session(s)"};
}

SCENARIO(cooking_right_after_a_refill) {
    power_on();
    run(20 * MINUTE);
    kitchen.kg = 28;
    run(2 * MINUTE);
    burn(4, 8);
    run(1 * HOUR);
    return {sessions().count == 1 && near(sessions().grams, 32, 8), say(sessions().count) + " session(s), " + say(sessions().grams) + " of 32 g"};
}

// Whatever happens, these rules must hold: the gas is counted, each leak rings, and each leak causes one alert
SCENARIO(random_month) {
    Random random(4711 + 1000003 * kitchen.play);
    power_on();
    run(10 * MINUTE);
    double burned = 0;
    int meals = 0, leaks = 0, silent = 0, wrong_alerts = 0;
    for (int round = 0; round < 60; round++) {
        for (int meal = 0; meal < 3; meal++) {
            run(random.between(0.5, 3) * HOUR);
            if (random.chance(0.5)) {                           // something is put on the cylinder or taken off
                kitchen.kg += random.between(-0.025, 0.025);
                run(30 * MINUTE);
            }
            if (random.chance(0.05)) {                          // the cylinder is lifted
                double cylinder = kitchen.kg;
                kitchen.kg = 0;
                run(random.between(20, 400));
                kitchen.kg = cylinder;
                run(15 * MINUTE);
            }
            if (random.chance(0.1)) kitchen.wifi = false;
            if (random.chance(0.5)) kitchen.wifi = true;
            double minutes = random.between(4, 50), rate = random.between(2, 9);
            burn(minutes, rate);
            burned += minutes * rate;
            meals++;
            run(random.between(0.5, 2) * HOUR);
            if (kitchen.kg < 14) {                              // a new cylinder
                kitchen.kg = 0;
                run(200);
                kitchen.kg = 28;
                run(15 * MINUTE);
            }
        }
        if (round % 4 == 2) {
            leaks++;
            double start = now();
            kitchen.gas = random.between(330, 3000);
            run(random.between(1, 120));
            silent += !buzzer();
            if (random.chance(0.5)) phone_sends("ACK");
            run(5);
            kitchen.gas = CLEAN_AIR;
            kitchen.wifi = true;
            run(5 * MINUTE);
            wrong_alerts += alerts(start) != 1;
            run(1 * HOUR);
        }
    }
    kitchen.wifi = true;
    run(6 * HOUR);
    auto all = sessions();
    bool ok = near(all.grams, burned, 0.05 * burned) && near(all.count, meals, 0.1 * meals) && silent == 0 && wrong_alerts == 0;
    return {ok, say(now() / DAY) + " days, " + say(all.count) + " sessions for " + say(meals) + " meals, " + say(all.grams / 1000, 1) + " of " + say(burned / 1000, 1) + " kg; "
                + say(leaks) + " leaks, " + say(silent) + " silent, " + say(wrong_alerts) + " without exactly one alert"};
}

// ================================================================ found by breaking the firmware on purpose

// The heater of the gas sensor is still cold, and it shows too much. No alarm in the first 60 seconds
SCENARIO(cold_gas_sensor) {
    BuzzerSwitches switches;
    kitchen.gas = GAS_LEAK;
    setup();
    run(48 + kitchen.play % 12, [&] { switches(); });           // up to 59 seconds
    kitchen.gas = CLEAN_AIR;
    run(2 * MINUTE, [&] { switches(); });
    return {switches.count == 0 && alerts(0) == 0, say(switches.count) + " buzzer switch(es), " + say(alerts(0)) + " alert(s)"};
}

// Each reading of the scale and of the gas sensor is nonsense with a chance of 1 in 200. The filters must cut it off
SCENARIO(wild_values) {
    power_on();
    double start = now();
    BuzzerSwitches switches;
    bool calm = true;
    kitchen.wild_values = 0.005;
    run(3 * HOUR, [&] { switches(); calm = calm && machine.getState() == GasState::IDLE; });
    calm = calm && switches.count == 0 && alerts(start) == 0;
    return {calm, calm ? "nothing happens" : "the device REPORTS something"};
}

// Somebody leans on the cylinder for 8 seconds, again and again. The minute average must cut these readings off
SCENARIO(hand_on_the_cylinder) {
    power_on();
    bool calm = true;
    auto look = [&] { calm = calm && machine.getState() == GasState::IDLE; };
    for (int i = 0; i < 20; i++) {
        run(5 * MINUTE + 7 * i, look);
        kitchen.kg += 5;
        run(8, look);
        kitchen.kg -= 5;
    }
    run(10 * MINUTE, look);
    return {calm, calm ? "nothing happens" : "the device REPORTS a refill or cooking"};
}

// The sessions wait in the flash memory, one line each. All of them must arrive, not only the first
SCENARIO(three_meals_without_wifi) {
    power_on();
    run(20 * MINUTE);
    kitchen.wifi = false;
    for (double minutes : {10, 20, 30}) {
        burn(minutes, 3.9);
        run(1 * HOUR);
    }
    kitchen.wifi = true;
    run(30 * MINUTE);
    return {sessions().count == 3 && near(sessions().grams, 234, 15), say(sessions().count) + " of 3 sessions, " + say(sessions().grams) + " of 234 g"};
}

// An encrypted connection takes a large part of the small memory. When everything is sent, it must be closed
SCENARIO(connection_closes_again) {
    power_on();
    kitchen.gas = GAS_LEAK;
    run(10);
    bool opened = fbDO.connection_open;
    kitchen.gas = CLEAN_AIR;
    run(2 * MINUTE);
    bool closed = !fbDO.connection_open;
    return {opened && closed && cloud_status() == "SAFE", string(opened ? "opened" : "NOT opened") + (closed ? ", closed again" : ", STAYS open")};
}

SCENARIO(phone_sees_the_leak) {
    power_on();
    phone_connects();
    kitchen.gas = GAS_LEAK;
    run(3);
    string status = phone_shows(CHAR_UUID_STATUS), gas = phone_shows(CHAR_UUID_GAS);
    kitchen.gas = CLEAN_AIR;
    run(5);
    string later = phone_shows(CHAR_UUID_STATUS);
    bool leak = status == PHONE_LEAK, safe = later == PHONE_SAFE;
    return {leak && std::atoi(gas.c_str()) > 700 && safe, string(leak ? "LEAK" : "NO leak") + " with " + gas + (safe ? ", then safe" : ", then NOT safe")};
}

// After a power cut the zero point is wrong. The way out: lift the cylinder, press Tare in the app, put it back
SCENARIO(tare_after_power_cut) {
    power_on(true);
    phone_connects();
    run(10);
    string before = phone_shows(CHAR_UUID_WEIGHT);
    double cylinder = kitchen.kg;
    kitchen.kg = 0;
    run(10);
    phone_sends("TARE");
    run(5);
    kitchen.kg = cylinder;
    run(10);
    string after = phone_shows(CHAR_UUID_WEIGHT);
    return {before == "0.00" && near(std::atof(after.c_str()), cylinder, 0.02), "the app shows " + before + " kg, after Tare " + after + " kg"};
}

// The borders themselves: on at 300 but not at 299, off at 269 but not at 270
SCENARIO(exact_limits) {
    kitchen.gas_noise = 0;
    power_on();
    string heard;
    for (int value : {299, 300, 270, 269}) {
        kitchen.gas = value;
        run(2);
        heard += (heard.empty() ? "" : ", ") + say(value) + (buzzer() ? " on" : " off");
    }
    return {heard == "299 off, 300 on, 270 on, 269 off", heard};
}

// The user is not at home and presses "I have seen it" in the app. The device asks the cloud every 3 seconds
SCENARIO(ack_from_the_cloud) {
    power_on();
    kitchen.gas = GAS_LEAK;
    run(15);
    bool rings = buzzer();
    kitchen.cloud[dbRoot + "/acknowledged"] = "true";
    run(5);
    return {rings && !buzzer() && light(), string(rings ? "rings" : "SILENT") + (buzzer() ? ", NOT silenced" : ", silenced")};
}

// ================================================================ found by comparing the kitchen with the real device

// A loose cable at the scale. The library then waits for ever, and the gas alarm must not wait with it.
// In every second play the cable is loose from the start
SCENARIO(scale_does_not_answer) {
    kitchen.scale_answers = kitchen.play % 2 == 0;
    power_on();
    kitchen.scale_answers = false;
    run(5 * MINUTE);
    kitchen.gas = GAS_LEAK;
    run(10);
    return {buzzer() && alerts(0) == 1, string(buzzer() ? "rings" : "SILENT") + ", " + say(alerts(0)) + " alert(s)"};
}

// After 49.7 days the clock of the device starts again at 0. It must not believe that it was just switched on
SCENARIO(after_fifty_days) {
    power_on();
    kitchen.ms = (1ull << 32) - 10 * 1000;                      // 10 seconds before this moment
    run(30);
    kitchen.gas = GAS_LEAK;
    run(10);
    return {buzzer(), buzzer() ? "rings" : "SILENT"};
}

// The status used to be sent only when it changed. A phone that came later showed "Safe" during a leak
SCENARIO(phone_connects_during_a_leak) {
    power_on();
    kitchen.gas = GAS_LEAK;
    run(30);
    phone_connects();
    run(3);
    bool leak = phone_shows(CHAR_UUID_STATUS) == PHONE_LEAK;
    return {leak, leak ? "the phone shows the leak" : "the phone does NOT show the leak"};
}

// ================================================================ start

// scenarios <name>             plays one scenario; exit code 0 = right, 1 = wrong
// scenarios <name> 3           the same 15 seconds later and with other noise (in random_month: other days)
// scenarios <name> 3 serial    shows in addition what the device prints
int main(int count, char** arguments) {
    if (count < 2 || !all_scenarios.count(arguments[1])) {
        for (auto& [name, scenario] : all_scenarios) std::printf("%s\n", name.c_str());
        return 2;
    }
    kitchen.play = count > 2 ? std::atoi(arguments[2]) : 0;
    kitchen.show_serial = count > 3;
    Result result = all_scenarios[arguments[1]]();
    std::printf("%s\n", result.text.c_str());
    return result.ok ? 0 : 1;
}
