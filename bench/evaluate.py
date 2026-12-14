#!/usr/bin/env python3
"""Pluggable task evaluators for bench runs.

`bench/run.py` historically used the app's own `summary.taskSuccess`. That is
fine for smoke tests but not for comparing against AndroidLab/AndroidWorld.
This module adds a small protocol:

    evaluate_session(session_dir, summary, mode, command, timeout) -> dict

Modes:
  - app:     trust summary.json's taskSuccess (legacy default)
  - demo:    heuristic assertions for the bundled demo app
  - command: run an external evaluator; exit code 0 or JSON {"success": ...}
"""

from __future__ import annotations

import json
import os
import subprocess
from pathlib import Path


def load_json(path: Path):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return None


def load_steps(session_dir: Path) -> list[dict]:
    for path in sorted(session_dir.rglob("steps.json"), key=lambda p: len(str(p))):
        data = load_json(path)
        if isinstance(data, list):
            return data
        if isinstance(data, dict) and isinstance(data.get("steps"), list):
            return data["steps"]
    return []


def demo_success(steps: list[dict], tags: list[str]) -> tuple[bool, str]:
    """Heuristic success for the bundled demo app; not a real benchmark judge."""
    actions = [
        (str(step.get("action", "")).lower(), str(step.get("actionExecutionResult", "")).lower())
        for step in steps
    ]
    if not actions:
        return False, "empty trajectory"
    if "form" in tags:
        ok = any(action == "input" and result == "success" for action, result in actions)
        return ok, "requires a successful input action"
    if "analysis" in tags:
        ok = any(action == "finish" for action, _ in actions)
        return ok, "requires a finish action"
    if "navigation" in tags:
        ok = any(
            action in {"tap", "launch", "back", "home"} and result == "success"
            for action, result in actions
        ) or any(action == "finish" for action, _ in actions)
        return ok, "requires a successful navigation or finish"
    if "scroll" in tags:
        ok = any(
            action in {"swipe", "scroll"} and result == "success"
            for action, result in actions
        )
        return ok, "requires a successful swipe/scroll"
    return True, "non-empty trajectory"


def evaluate_command(session_dir: Path, command: str, timeout: float = 60.0) -> dict:
    env = os.environ.copy()
    env["SESSION_DIR"] = str(session_dir)
    env["RUN_ID"] = session_dir.name
    try:
        proc = subprocess.run(
            command,
            shell=True,
            cwd=session_dir,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            env=env,
        )
    except subprocess.TimeoutExpired:
        return {"success": False, "score": 0.0, "detail": f"timeout after {timeout}s"}
    except OSError as exc:
        return {"success": False, "score": 0.0, "detail": f"evaluator error: {exc}"}

    payload = None
    for line in reversed((proc.stdout or "").splitlines()):
        line = line.strip()
        if not line.startswith("{"):
            continue
        try:
            payload = json.loads(line)
            break
        except json.JSONDecodeError:
            continue

    if isinstance(payload, dict) and "success" in payload:
        success = bool(payload.get("success"))
    else:
        success = proc.returncode == 0
    score = payload.get("score") if isinstance(payload, dict) else (1.0 if success else 0.0)
    detail = payload.get("detail") if isinstance(payload, dict) else ""
    if not detail:
        detail = ((proc.stdout or "") + (proc.stderr or ""))[-300:]
    return {
        "success": success,
        "score": score if score is not None else (1.0 if success else 0.0),
        "detail": detail,
        "returncode": proc.returncode,
    }


def evaluate_session(
    session_dir: Path,
    summary: dict | None,
    mode: str = "app",
    command: str | None = None,
    timeout: float = 60.0,
) -> dict:
    if mode == "app":
        success = bool((summary or {}).get("taskSuccess", False))
        return {"success": success, "score": 1.0 if success else 0.0, "detail": "summary.taskSuccess"}
    if mode == "demo":
        meta = load_json(session_dir / "run_meta.json") or {}
        task = meta.get("task") or {}
        tags = task.get("tags") or []
        success, detail = demo_success(load_steps(session_dir), tags)
        return {"success": success, "score": 1.0 if success else 0.0, "detail": detail}
    if mode == "command":
        if not command:
            return {"success": False, "score": 0.0, "detail": "missing --evaluator-cmd"}
        return evaluate_command(session_dir, command, timeout)
    return {"success": False, "score": 0.0, "detail": f"unknown evaluator: {mode}"}
