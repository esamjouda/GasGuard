"""Are the tests any good? Breaks the firmware on purpose, one change at a time, and shows which scenarios notice it.

    python firmware/tests/break_it.py              the list of the 50 changes
    python firmware/tests/break_it.py 20 8         only changes 20 and 8 (about 20 seconds)
    python firmware/tests/break_it.py all          everything (about five minutes)

The firmware itself is not touched: every change is made in a temporary copy.
"""
import os
import shutil
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import test_firmware as tests

MAIN, STATES, LIMITS, GAS = "GasGuard_Firmware.ino", "StateMachine.cpp", "StateMachine.h", "GasSensor.cpp"
SCALE, FLASH, CONFIG = "ScaleManager.cpp", "StorageMgr.cpp", "Config.h"

# What is broken, and how: (file, old text, new text)
CHANGES = [
    # The alarm
    ("an ACK counts at any time", [
        (MAIN,
         '(cmd == "ACK" || cmd == "SILENCE") && machine.getState() == GasState::LEAK',
         '(cmd == "ACK" || cmd == "SILENCE")')]),
    ("a new leak keeps the old acknowledgement", [
        (MAIN,
         "            isAlertAcknowledged = false;\n            pendingAckUpdate = false;",
         "            pendingAckUpdate = false;")]),
    ("both of these", [
        (MAIN,
         '(cmd == "ACK" || cmd == "SILENCE") && machine.getState() == GasState::LEAK',
         '(cmd == "ACK" || cmd == "SILENCE")'),
        (MAIN,
         "            isAlertAcknowledged = false;\n            pendingAckUpdate = false;",
         "            pendingAckUpdate = false;")]),
    ("a new leak keeps the waiting ACK", [
        (MAIN, "            pendingAckUpdate = false;\n            needFirebaseForAck = false;\n        }", "        }")]),
    ("an ACK does not switch the buzzer off", [
        (MAIN,
         "        if (isAlertAcknowledged) {\n            digitalWrite(PIN_BUZZER, LOW);",
         "        if (isAlertAcknowledged) {")]),
    ("an ACK switches the light off too", [
        (MAIN,
         "        if (isAlertAcknowledged) {\n            digitalWrite(PIN_BUZZER, LOW);",
         "        if (isAlertAcknowledged) {\n            digitalWrite(PIN_LED_STATUS, LOW);\n            digitalWrite(PIN_BUZZER, LOW);")]),
    ("the device never asks the cloud for an ACK", [(MAIN, "            pollForAcknowledgement();\n", "")]),
    ("only one limit: off below 300", [(LIMITS, "GAS_CLEAR_PPM      = 270", "GAS_CLEAR_PPM      = 300")]),
    ("alarm at 301", [(CONFIG, "GAS_THRESHOLD_ALARM   300", "GAS_THRESHOLD_ALARM   301")]),
    ("alarm at 1000", [(CONFIG, "GAS_THRESHOLD_ALARM   300", "GAS_THRESHOLD_ALARM   1000")]),
    ("off below 271", [(LIMITS, "GAS_CLEAR_PPM      = 270", "GAS_CLEAR_PPM      = 271")]),
    ("the alarm never ends", [(MAIN, "if (machine.checkAlarmClear(gasSensor.getRaw(), now)) {", "if (false) {")]),
    ("the main loop asks the sensor instead of the state machine", [
        (MAIN, "if (machine.isAlarmActive(gasSensor.getRaw())) {\n        bool", "if (gasSensor.isAlarm()) {\n        bool")]),
    ("no warm-up", [(CONFIG, "GAS_WARMUP_TIME_MS    60000", "GAS_WARMUP_TIME_MS    0")]),
    ("the warm-up starts again after 49.7 days", [
        (GAS,
         "    if (millis() - bootTime >= GAS_WARMUP_TIME_MS) warm = true;\n    return !warm;",
         "    return millis() - bootTime < GAS_WARMUP_TIME_MS;")]),
    ("the gas filter takes only the largest values", [
        (GAS, "for(int i = 4; i < SAMPLES - 4; i++)", "for(int i = 16; i < SAMPLES; i++)")]),
    ("the gas filter does not cut the ends", [(GAS, "for(int i = 4; i < SAMPLES - 4; i++)", "for(int i = 0; i < SAMPLES; i++)")]),
    # What the cloud and the phone learn
    ("a short leak is not sent after its end", [
        (MAIN, "    tryUpdateLeakStatus();  // A short leak may be over before the connection is ready\n", "")]),
    ("LEAK is sent with the present gas value, not its own", [
        (MAIN, 'leak.set("gas_ppm", pendingGasValue)', 'leak.set("gas_ppm", gasSensor.getRaw())')]),
    ("SAFE directly after LEAK", [(MAIN, "SAFE_AFTER_LEAK_DELAY = 15000", "SAFE_AFTER_LEAK_DELAY = 0")]),
    ("SAFE may overtake LEAK", [
        (MAIN, "    if (pendingLeakUpdate) return;  // Report the leak first, even if it is already over\n", "")]),
    ("no report after the start", [(MAIN, "static bool startReported = false;", "static bool startReported = true;")]),
    ("three single writes, only the first is checked", [
        (MAIN,
         "Firebase.RTDB.updateNode(&fbDO, dbRoot.c_str(), &leak)",
         'Firebase.RTDB.setString(&fbDO, dbRoot + "/status", "LEAK") && (Firebase.RTDB.setInt(&fbDO, dbRoot + "/gas_ppm", pendingGasValue), Firebase.RTDB.setBool(&fbDO, dbRoot + "/acknowledged", false), true)')]),
    ("the device asks for the ACK before LEAK is sent", [
        (MAIN, "    if (pendingLeakUpdate) return;  // Until then the cloud still holds the answer to the previous leak\n", "")]),
    ("the connection never closes", [(MAIN, "if (now - lastFirebaseActivity > FB_IDLE_TIMEOUT) {", "if (false) {")]),
    ("only the login is forgotten, the connection stays open", [(MAIN, "    fbDO.clear();\n", "")]),
    ("the phone is not told at once", [(MAIN, "            bleService.updateStatus((uint8_t)GasState::LEAK);\n", "")]),
    ("the phone is not told again", [
        (MAIN,
         "            bleService.updateStatus((uint8_t)GasState::LEAK);  // For a phone that connects during the leak\n",
         "")]),
    ("both of these", [
        (MAIN, "            bleService.updateStatus((uint8_t)GasState::LEAK);\n", ""),
        (MAIN,
         "            bleService.updateStatus((uint8_t)GasState::LEAK);  // For a phone that connects during the leak\n",
         "")]),
    # Sessions
    ("stored sessions do not ask for a connection", [
        (MAIN, "            if (storage.hasPendingUploads()) needFirebaseForRetry = true;\n", "")]),
    ("a stored session gets the present time as its name", [
        (MAIN,
         "String key = startTime.success ? uint64ToString((uint64_t)startTime.to<double>()) : String(millis());",
         "String key = String(millis());")]),
    ("a failed upload is forgotten", [
        (MAIN, "        // Re-save to queue for next retry\n        storage.saveFailedUpload(failedData);\n", "")]),
    ("the queue loses everything behind the first line", [(FLASH, "    if (fSrc.available()) {", "    if (false) {")]),
    ("start time in seconds, not milliseconds", [
        (MAIN, "uint64_t startMs = (uint64_t)sessionStartEpoch * 1000ULL;", "uint64_t startMs = (uint64_t)sessionStartEpoch;")]),
    ("the end of cooking is not corrected by five minutes", [
        (MAIN, "        endEpoch -= StateConfig::CONSUMPTION_WINDOW_MINUTES * 60;", "")]),
    ("the start weight is taken when cooking is noticed", [
        (STATES, "cookingStartWeight = currentSmoothedWeight + windowLoss;", "cookingStartWeight = currentSmoothedWeight;")]),
    ("unconfirmed starts are uploaded", [
        (MAIN,
         "            sessionStartEpoch = 0;  // Never confirmed\n        } else if (wasCooking",
         "        }\n        if (wasCooking")]),
    # Weight
    ("cooking means 20 g in 5 minutes", [(LIMITS, "START_CONSUMPTION = 0.005f", "START_CONSUMPTION = 0.020f")]),
    ("cooking means 1 g in 5 minutes", [(LIMITS, "START_CONSUMPTION = 0.005f", "START_CONSUMPTION = 0.001f")]),
    ("look back only 1 minute", [(LIMITS, "CONSUMPTION_WINDOW_MINUTES = 5", "CONSUMPTION_WINDOW_MINUTES = 1")]),
    ("no check whether the weight keeps falling", [(LIMITS, "CONFIRM_CONSUMPTION = 0.002f", "CONFIRM_CONSUMPTION = -1.0f")]),
    ("this check compares one minute too early", [
        (STATES,
         "                if (lastConsumptionTime == stateEntryTime) {\n                    confirmBaseWeight = currentSmoothedWeight;\n                } else if",
         "                if"),
        (STATES,
         "cookingStartWeight = currentSmoothedWeight + windowLoss;",
         "cookingStartWeight = currentSmoothedWeight + windowLoss; confirmBaseWeight = currentSmoothedWeight;")]),
    ("impossible drops are not refused", [(LIMITS, "MAX_REALISTIC_RATE_1MIN = 0.030f", "MAX_REALISTIC_RATE_1MIN = 1000.0f")]),
    ("the refill limit is 50 kg", [(LIMITS, "REFILL_THRESHOLD = 0.5f", "REFILL_THRESHOLD = 50.0f")]),
    ("the history is not restarted after a refill", [
        (STATES,
         "unseen for five minutes.\n        for(int i = 0; i < BUFFER_SIZE; i++) {",
         "unseen for five minutes.\n        for(int i = 0; i < 0; i++) {")]),
    ("the scale filter takes the largest value, not the median", [
        (SCALE, "samples[FILTER_SAMPLES / 2]", "samples[FILTER_SAMPLES - 1]")]),
    ("the minute average does not cut the ends", [
        (STATES, "    int start = 2; \n    int end = size - 2; ", "    int start = 0; \n    int end = size; ")]),
    ("the main loop waits for ever for the scale", [(SCALE, "        if (!scale.wait_ready_timeout(500)) return NAN;\n", "")]),
    ("setup() waits for ever for the scale", [(SCALE, "    if (scale.wait_ready_timeout(1000)) {", "    if (true) {")]),
    ("Tare does nothing", [(MAIN, "        scale.tare();\n", "")]),
]
ONLY_LONG_SCENARIOS_NOTICE = {37, 41, 42}
AT_ONCE = 4                         # so many changes are built and played at the same time


def who_notices(number, folder):
    """Build a copy of the firmware with this change. Returns the scenarios that fail, without the known problems."""
    copy = folder / f"firmware{number}"
    shutil.copytree(tests.FIRMWARE, copy)
    for file, old, new in CHANGES[number - 1][1]:
        text = (copy / file).read_text(encoding="utf-8")
        if text.count(old) != 1:
            raise ValueError(f"Change {number} no longer fits the firmware: old text found {text.count(old)} times in {file}")
        (copy / file).write_text(text.replace(old, new), encoding="utf-8")
    program = tests.build(copy, copy)
    names = [name for name in tests.SCENARIOS
             if name not in tests.KNOWN_PROBLEMS and (name not in tests.LONG or number in ONLY_LONG_SCENARIOS_NOTICE)]
    with ThreadPoolExecutor(max(1, (os.cpu_count() or 2) // 2 // AT_ONCE)) as pool:
        results = list(pool.map(lambda name: tests.play(program, name), names))
    return [name for name, (verdict, _) in zip(names, results) if verdict != "right"]


if __name__ == "__main__":
    if len(sys.argv) == 1:
        for number, (what, _) in enumerate(CHANGES, 1):
            print(f"{number:2d}. {what}")
        sys.exit()
    chosen = range(1, len(CHANGES) + 1) if sys.argv[1] == "all" else [int(word) for word in sys.argv[1:]]
    noticed = 0
    with tempfile.TemporaryDirectory() as folder, ThreadPoolExecutor(AT_ONCE) as pool:
        for number, names in zip(chosen, pool.map(lambda number: who_notices(number, Path(folder)), chosen)):
            noticed += bool(names)
            print(f"{number:2d}. {CHANGES[number - 1][0]}\n      -> {', '.join(names) or 'NOBODY NOTICES IT'}", flush=True)
    print(f"\n{noticed} of {len(chosen)} noticed")
