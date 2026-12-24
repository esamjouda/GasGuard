"""Plays the scenarios of scenarios.cpp: the complete firmware on a PC, in a simulated kitchen. See README.md.

    pip install pytest ziglang
    pytest firmware/tests                      all scenarios, about one minute
    pytest firmware/tests -k ack -rP           only those with "ack" in the name, with what was measured
    python firmware/tests/test_firmware.py leak_of_three_seconds        shows what the device prints meanwhile
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import pytest

HERE = Path(__file__).parent
FIRMWARE = Path(os.environ.get("FIRMWARE", HERE.parent / "GasGuard_Firmware"))      # or another folder, e.g. an older version
SCENARIOS = re.findall(r"^\s*SCENARIO\((\w+)\)", (HERE / "scenarios.cpp").read_text(encoding="utf-8"), re.MULTILINE)

# A short scenario is played 12 times, each time some seconds later and with other sensor noise: the firmware
# calculates once a minute, so the same event can fall into the middle of a minute or between two of them.
# The long ones last for days and meet many different moments in one play.
PLAYS = 12
LONG = {"month_without_cooking", "one_week_of_meals", "week_with_a_noisy_scale", "two_hundred_single_steps", "random_month"}

KNOWN_PROBLEMS = {
    "gas_cloud_drifts": "the alarm restarts while the gas drifts around the limit",
    "cylinder_pushed_while_cooking": "a jump of 30 to 60 g in the middle of a minute counts as burned gas",
}


def build(folder, firmware=FIRMWARE):
    """Compile the unchanged firmware together with the stand-ins for the ESP32 libraries."""
    shutil.copy(firmware / "secrets.example.h", folder / "secrets.h")               # placeholders are enough: nothing is sent
    program = folder / "scenarios.exe"
    includes = [f"-I{path}" for path in (HERE / "stubs", HERE, firmware, folder)]
    sources = [HERE / "scenarios.cpp", *sorted(firmware.glob("*.cpp"))]
    subprocess.run([sys.executable, "-m", "ziglang", "c++", "-std=c++20", "-O2", *includes, *sources, "-o", program], check=True)
    return program


def play_once(program, name, number):
    """A new process is a device that was just switched on. Returns 0 = right, 1 = wrong, other = crashed or hangs."""
    try:
        run = subprocess.run([program, name, str(number)], capture_output=True, text=True, timeout=300)
        return run.returncode, run.stdout.strip()
    except subprocess.TimeoutExpired:
        return 3, "no answer for five minutes"


def play(program, name):
    """Play one scenario as often as needed. Returns "right", "wrong" or "crashed", and what was measured."""
    runs = [play_once(program, name, number) for number in range(1 if name in LONG else PLAYS)]
    bad = [number for number, (code, _) in enumerate(runs) if code != 0]
    if not bad:
        return "right", runs[0][1]
    verdict = "wrong" if all(code in (0, 1) for code, _ in runs) else "crashed"
    return verdict, f"{verdict} in {len(bad)} of {len(runs)} plays ({', '.join(map(str, bad))}), e.g. {runs[bad[0]][1]}"


@pytest.fixture(scope="session")
def results(request, tmp_path_factory):
    """Build once, then play all chosen scenarios at the same time, on half of the processor cores."""
    program = build(tmp_path_factory.mktemp("kitchen"))
    names = [test.callspec.params["name"] for test in request.session.items if test.originalname == "test_scenario"]
    with ThreadPoolExecutor(max(1, (os.cpu_count() or 2) // 2)) as pool:
        return dict(zip(names, pool.map(lambda name: play(program, name), names)))


def known_problem(name):
    """This scenario must fail: if it passes or crashes, the test run turns red."""
    return pytest.param(name, marks=pytest.mark.xfail(reason=KNOWN_PROBLEMS[name], raises=AssertionError, strict=True))


@pytest.mark.parametrize("name", [known_problem(name) if name in KNOWN_PROBLEMS else name for name in SCENARIOS])
def test_scenario(name, results):
    verdict, measured = results[name]
    print(measured)
    if verdict == "crashed":
        raise RuntimeError(measured)
    assert verdict == "right", measured


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    with tempfile.TemporaryDirectory() as folder:
        number = sys.argv[2] if len(sys.argv) > 2 else "0"
        subprocess.run([build(Path(folder)), sys.argv[1], number, "serial"])
