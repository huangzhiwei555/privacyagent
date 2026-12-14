#!/usr/bin/env python3
"""Locate a JDK/Android SDK and run Gradle compile checks.

This is the bridge between "offline verified" and "actually compiles". It does
not install anything; `docs/RUNBOOK.md` explains how to obtain the toolchain.

Usage:
    python scripts/android_env.py --check
    python scripts/android_env.py --compile     # :app + :privacy-demo-target Kotlin
    python scripts/android_env.py --assemble    # full debug APK (needs NDK)
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
WORKSPACE = REPO.parents[3]
TOOLS = WORKSPACE / "tools"


def _first_dir(*candidates: Path | str | None) -> Path | None:
    for candidate in candidates:
        if not candidate:
            continue
        path = Path(candidate)
        if path.is_dir():
            return path
    return None


def find_java_home() -> Path | None:
    env = os.environ.get("JAVA_HOME")
    candidates = [
        env,
        TOOLS / "jdk",
        Path(r"C:\Program Files\Amazon Corretto\jdk17"),
        Path(r"C:\Program Files\Eclipse Adoptium\jdk-17"),
        Path(r"C:\Program Files\Microsoft\jdk-17"),
    ]
    candidates += sorted(TOOLS.glob("jdk*"), reverse=True) if TOOLS.exists() else []
    for candidate in candidates:
        if not candidate:
            continue
        path = Path(candidate)
        if (path / "bin" / ("java.exe" if os.name == "nt" else "java")).exists():
            return path
    return None


def find_sdk() -> Path | None:
    env = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    local = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk"
    return _first_dir(env, TOOLS / "android-sdk", local)


def sdk_ready(sdk: Path) -> tuple[bool, list[str]]:
    missing = []
    if not (sdk / "platforms" / "android-34").is_dir():
        missing.append("platforms;android-34")
    if not (sdk / "build-tools" / "34.0.0").is_dir():
        missing.append("build-tools;34.0.0")
    return not missing, missing


def report() -> bool:
    java_home = find_java_home()
    sdk = find_sdk()
    print(f"repo : {REPO}")
    print(f"tools: {TOOLS} ({'exists' if TOOLS.exists() else 'missing'})")
    print(f"JDK  : {java_home or 'NOT FOUND'}")
    print(f"SDK  : {sdk or 'NOT FOUND'}")
    if java_home:
        proc = subprocess.run(
            [str(java_home / "bin" / ("java.exe" if os.name == "nt" else "java")), "-version"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        print((proc.stderr or proc.stdout).splitlines()[0] if (proc.stderr or proc.stdout) else "")
    if sdk:
        ready, missing = sdk_ready(sdk)
        print(f"SDK packages: {'ready' if ready else 'missing ' + ', '.join(missing)}")
    return bool(java_home and sdk and sdk_ready(sdk)[0])


def gradle(tasks: list[str]) -> int:
    java_home = find_java_home()
    sdk = find_sdk()
    if not java_home or not sdk:
        print("JDK/SDK not found; run --check and see docs/RUNBOOK.md §1")
        return 2
    env = os.environ.copy()
    env["JAVA_HOME"] = str(java_home)
    env["ANDROID_HOME"] = str(sdk)
    env["ANDROID_SDK_ROOT"] = str(sdk)
    # Keep the wrapper distribution and dependency cache inside the workspace;
    # the default %USERPROFILE%\.gradle may not be writable in a sandbox.
    gradle_home = Path(os.environ.get("GRADLE_USER_HOME") or (TOOLS / "gradle-home"))
    gradle_home.mkdir(parents=True, exist_ok=True)
    env["GRADLE_USER_HOME"] = str(gradle_home)

    # AGP writes analytics/sdk state under ~/.android, which may be read-only.
    # Only ANDROID_USER_HOME may be set: AGP rejects conflicting legacy vars.
    android_user_home = TOOLS / "android-user-home"
    android_user_home.mkdir(parents=True, exist_ok=True)
    env["ANDROID_USER_HOME"] = str(android_user_home)
    env.pop("ANDROID_PREFS_ROOT", None)
    env.pop("ANDROID_SDK_HOME", None)
    wrapper = REPO / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if not wrapper.exists():
        print(f"missing Gradle wrapper: {wrapper}")
        return 2
    cmd = (
        ["cmd", "/c", str(wrapper), *tasks, "--no-daemon", "--stacktrace"]
        if os.name == "nt"
        else [str(wrapper), *tasks, "--no-daemon", "--stacktrace"]
    )
    print("running:", " ".join(cmd))
    return subprocess.run(cmd, cwd=REPO, env=env).returncode


def main() -> int:
    parser = argparse.ArgumentParser()
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--check", action="store_true")
    group.add_argument("--compile", action="store_true")
    group.add_argument("--assemble", action="store_true")
    args = parser.parse_args()

    if args.check:
        ok = report()
        return 0 if ok else 2
    if args.compile:
        return gradle(
            [
                "-PskipNative",
                ":app:compileDebugKotlin",
                ":privacy-demo-target:compileDebugKotlin",
            ]
        )
    return gradle([":app:assembleDebug"])


if __name__ == "__main__":
    raise SystemExit(main())
