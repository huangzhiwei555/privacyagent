#!/usr/bin/env python3
"""Run every offline check in one command.

    python scripts/verify_all.py

Checks:
  1. Python syntax for bench/ and scripts/
  2. bench unit tests
  3. task set + ground truth JSON validity
  4. large-asset presence (warning only)
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
PY = sys.executable
ENV = {**os.environ, "PYTHONIOENCODING": "utf-8", "PYTHONUTF8": "1"}


def run(label: str, cmd: list[str]) -> bool:
    proc = subprocess.run(
        cmd,
        cwd=REPO,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        env=ENV,
    )
    ok = proc.returncode == 0
    print(f"[{'OK' if ok else 'FAIL'}] {label}")
    if not ok:
        tail = (proc.stdout + "\n" + proc.stderr)[-3000:]
        print(tail)
    return ok


def main() -> int:
    checks = []

    sources = sorted(str(p.relative_to(REPO)) for p in (REPO / "bench").glob("*.py"))
    sources += sorted(str(p.relative_to(REPO)) for p in (REPO / "scripts").glob("*.py"))
    checks.append(run("py_compile", [PY, "-m", "py_compile", *sources]))

    checks.append(
        run("unittest", [PY, "-m", "unittest", "discover", "-s", "bench/tests"])
    )

    json_ok = True
    for rel in ("bench/tasks/tasks.json", "bench/ground_truth/demo_pages.json"):
        path = REPO / rel
        try:
            json.loads(path.read_text(encoding="utf-8"))
            print(f"[OK] json {rel}")
        except (OSError, json.JSONDecodeError) as exc:
            json_ok = False
            print(f"[FAIL] json {rel}: {exc}")
    checks.append(json_ok)

    proc = subprocess.run(
        [PY, "scripts/check_assets.py", "--warn-only"],
        cwd=REPO,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        env=ENV,
    )
    print(proc.stdout.strip())
    checks.append(proc.returncode == 0)

    failed = sum(1 for ok in checks if not ok)
    print(f"\n{len(checks) - failed}/{len(checks)} checks passed")
    return 1 if failed else 0


if __name__ == "__main__":
    raise SystemExit(main())
