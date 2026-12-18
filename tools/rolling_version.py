import re
import sys
from pathlib import Path


VERSION = r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)"


def allocate(base_name, base_code, previous):
    major, minor, base_patch = map(int, re.fullmatch(VERSION, base_name).groups())
    if previous is None:
        patch = base_patch + 1
        code = base_code + 1
    else:
        previous_major, previous_minor, previous_patch, previous_code = map(int, previous.groups())
        series = (major, minor)
        previous_series = (previous_major, previous_minor)
        if series < previous_series:
            raise ValueError("The base version series is older than the published release")
        patch = max(base_patch, previous_patch + 1) if series == previous_series else base_patch
        code = max(base_code + patch - base_patch, previous_code + 1)
    if not 1 <= base_code <= code <= 2_100_000_000:
        raise ValueError("APK versionCode is outside the supported range")
    return f"{major}.{minor}.{patch}", code


def main():
    versions = dict(line.split("=", 1) for line in Path(sys.argv[1]).read_text().splitlines() if line.strip())
    notes = sys.stdin.read().splitlines()
    for app, label, prefix in (("tv", "TV", ""), ("phone", "Phone", "PHONE_")):
        entries = [line for line in notes if line.startswith(f"{label}: ")]
        previous = None
        if entries:
            previous = re.fullmatch(rf"{label}: v{VERSION} \(versionCode ([1-9][0-9]*)\)", entries[0])
            if len(entries) != 1 or previous is None:
                raise ValueError(f"Invalid rolling release version for {label}")
        name, code = allocate(versions[f"{app}.versionName"], int(versions[f"{app}.versionCode"]), previous)
        print(f"{prefix}VERSION_NAME={name}\n{prefix}VERSION_CODE={code}")


if __name__ == "__main__":
    main()
