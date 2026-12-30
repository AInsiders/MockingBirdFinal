"""Drive the opt-in zone tests on a disposable Android emulator in airplane mode.

Install the matching app and instrumentation APK first. Select Mockingbird in
Developer options, grant precise location, notifications and overlay access.
The fixture only controls the named emulator. It does not change permissions.
"""

import argparse
from pathlib import Path
import re
import subprocess
import tempfile
import time


PACKAGE = "com.mockingbird.location"
CASES = {
    "visit": ("OfflineWorkflowTest#backgroundVisitsRespectOverrideAndRestoreOnExit",
              "zoneGpsScenario"),
    "world": ("WorldControlsTest#worldwideZoneYieldsToEveryToolAndCanBeExplicitlyRearmed",
              "worldGpsScenario"),
}


def verify(adb, name):
    def command(*args):
        return subprocess.check_output([*adb, *args], timeout=15, text=True,
                                       encoding="utf-8", errors="replace")

    def location(stage):
        longitude = "-122.4270" if stage == "outside" else "-122.4194"
        reply = command("emu", "geo", "fix", longitude, "37.7749", "0", "9")
        if "OK" not in reply:
            raise RuntimeError(reply)

    if command("shell", "settings", "get", "global", "airplane_mode_on").strip() != "1":
        raise RuntimeError("Use a dedicated emulator in airplane mode.")
    method, flag = CASES[name]
    location("outside")
    # Read only stage messages created during this run. Preserve the emulator logs.
    start = command("shell", "date", "+%s.%3N").strip()
    args = [*adb, "shell", "am", "instrument", "-w", "-r",
            "-e", "class", f"{PACKAGE}.{method}", "-e", flag, "true",
            f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner"]
    with tempfile.TemporaryFile() as report:
        process = subprocess.Popen(args, stdout=report, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + 230
        stage = "outside"
        try:
            while process.poll() is None:
                if time.monotonic() > deadline:
                    raise TimeoutError(f"{method} timed out")
                logs = command("logcat", "-d", "-T", start, "-s", "MockingbirdZoneQa:I")
                stages = re.findall(r"MockingbirdZoneQa:\s+(outside|inside)\s*$", logs, re.MULTILINE)
                if stages and stages[-1] != stage:
                    stage = stages[-1]
                    print(f"Emulator GPS is {stage}", flush=True)
                location(stage)
                time.sleep(1.1)
        finally:
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=10)
                command("shell", "am", "force-stop", PACKAGE)
        report.seek(0)
        result = report.read().decode("utf-8", errors="replace")
    print(result)
    if process.returncode or "OK (1 test)" not in result or "INSTRUMENTATION_STATUS_CODE: 0" not in result:
        raise RuntimeError(f"{method} failed or was skipped")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", type=Path, default=Path("adb"))
    parser.add_argument("--serial", required=True)
    parser.add_argument("--case", choices=[*CASES, "all"], default="all")
    options = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", options.serial):
        parser.error("Provide an Android emulator serial such as emulator-5554.")
    for test in CASES if options.case == "all" else [options.case]:
        verify([str(options.adb), "-s", options.serial], test)
