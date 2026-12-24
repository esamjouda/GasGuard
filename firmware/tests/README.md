# Firmware tests

41 scenarios play the complete firmware on a PC, in a simulated kitchen: short leaks, restarts after a power cut, a router that fails, acknowledgements at the wrong moment, meals on four burners, a cylinder that is lifted while cooking, a loose cable, and a random month with 180 meals and 15 leaks. No ESP32, no gas and no Firebase project are needed.

```bash
pip install pytest ziglang      # ziglang contains a C++ compiler
pytest firmware/tests           # about one minute
```

Result: 39 passed, 2 xfailed (the two [known problems](#known-problems)). The firmware before the repair of December 2026 got 13 of 41 right.

## How it works

```text
scenarios.cpp        "gas for three seconds, then clean air": changes the kitchen, then looks at the buzzer and the cloud
      │
GasGuard_Firmware    the real code without any change: setup(), loop() and all classes
      │
stubs/               stand-ins with the same names as the libraries: Arduino, HX711, LittleFS, BLE, WiFi, Firebase
      │
kitchen.h            plain variables: clock, gas, weight, Wi-Fi, pins, database
```

- **Time:** the clock moves only when the firmware waits in `delay()`. A month passes in about 20 seconds.
- **Noise:** the sensors tremble, but the random numbers start from fixed seeds, so every run gives the same result.
- **12 plays:** the firmware calculates once a minute, and the same event can fall into the middle of a minute or between two of them. Therefore each short scenario is played 12 times, some seconds later each time and with other noise. All 12 must be right.
- **One process per play:** the firmware keeps its state in global variables. A new process is a device that was just switched on.

To see what the device prints during a scenario, name it: `python firmware/tests/test_firmware.py leak_of_three_seconds`. A number behind the name chooses the play. To test another version of the firmware, set the environment variable `FIRMWARE` to its folder.

## Are the tests any good?

A test that cannot fail is worthless. `break_it.py` breaks the firmware on purpose, one change at a time, and shows which scenarios notice it:

```bash
python firmware/tests/break_it.py 20 14
```

```text
20. SAFE directly after LEAK
      -> leak_of_three_seconds
14. no warm-up
      -> cold_gas_sensor
```

47 of the 50 changes make at least one scenario fail. The other three each remove one half of a double protection, and removing both halves is noticed. The changes were chosen by hand, so this is a check of the tests and not a percentage of all possible faults. The two known problems do not count, and the scenarios that last for days are played only for the three changes that need them.

## What the tests do not show

- Nothing about the real sensors: drift, calibration, warm-up behaviour.
- Nothing about memory, radio problems or the parallel Bluetooth task of the ESP32.
- The stand-ins imitate the libraries. A wrong assumption about a library makes the tests wrong too.
- The Wi-Fi setup over Bluetooth, the Android app and the cloud functions are not covered. An "alert" here means that the status in the database changes to `LEAK`.
- A power cut is only its result: the device starts while the database still holds the old status. Interrupted writes to the flash memory are not played.
- On Linux and macOS `unsigned long` has 64 bits, on the ESP32 and on Windows 32. Around the 49.7 days after which `millis()` starts again at 0, timers can behave slightly differently there.

## Known problems

| Scenario | What happens |
| --- | --- |
| `gas_cloud_drifts` | The alarm ends as soon as the gas falls below 270. While a cloud drifts around the limit, it starts again and again, and every start is a new alert. |
| `cylinder_pushed_while_cooking` | A jump of 30 to 60 g that falls into the middle of a minute spreads over two averages and counts as burned gas. A jump upwards, which no scenario covers yet, is subtracted from the meal. |

They are marked with `xfail(strict=True)`: the test run stays green, but it turns red as soon as one of them is repaired and the mark is no longer true.

## Add a scenario

Write it into `scenarios.cpp`. The name is found automatically.

```cpp
SCENARIO(leak_after_a_day) {
    power_on();
    run(1 * DAY);
    kitchen.gas = GAS_LEAK;
    run(10);
    return {buzzer(), buzzer() ? "rings" : "SILENT"};
}
```
