#!/usr/bin/env python3
"""PrivacyAgent bench runner.

Drives the debug build over adb, runs a task set, pulls session archives and
writes a tidy CSV/Markdown summary.

Design notes
------------
- Uses only the Python standard library.
- The app exposes a debug-only entry point:
    am start -n com.privacy.agent/.ui.MainActivity \
      --es task "..." --ez auto_start true [--ez baseline true] ...
- Completion is detected through files/eval_sessions/latest_session.json,
  which SessionStore writes at the end of every finished run.
- `--dry-run` prints the exact adb commands without touching a device.

Examples
--------
    python bench/run.py --list
    python bench/run.py --task T01 --repeat 3 --dry-run
    python bench/run.py --all --repeat 5 --baseline off --label autoglm
    python bench/run.py --task T02 --baseline on --label baseline
"""

from __future__ import annotations

import argparse
import csv
import io
import json
import shlex
import shutil
import subprocess
import sys
import tarfile
import time
from datetime import datetime
from pathlib import Path

from evaluate import evaluate_session

REPO = Path(__file__).resolve().parent.parent
BENCH = REPO / "bench"
DEFAULT_TASKS = BENCH / "tasks" / "tasks.json"
DEFAULT_RESULTS = BENCH / "results"

AGENT_PKG = "com.privacy.agent"
SESSION_MARKER = "files/eval_sessions/latest_session.json"


# --------------------------------------------------------------------------- adb


def _base(device: str | None) -> list[str]:
    cmd = ["adb"]
    if device:
        cmd += ["-s", device]
    return cmd


def adb(args: list[str], device: str | None = None, binary: bool = False,
        check: bool = False) -> subprocess.CompletedProcess:
    cmd = _base(device) + args
    return subprocess.run(
        cmd,
        capture_output=True,
        text=not binary,
        check=check,
    )


def shell(parts: list[str], device: str | None = None,
          check: bool = False) -> subprocess.CompletedProcess:
    """Run a device shell command with each argument safely quoted."""
    command = " ".join(shlex.quote(str(p)) for p in parts)
    return adb(["shell", command], device=device, check=check)


def run_as(parts: list[str], device: str | None = None) -> subprocess.CompletedProcess:
    return shell(["run-as", AGENT_PKG] + parts, device=device)


def require_adb() -> None:
    if shutil.which("adb") is None:
        sys.exit("adb not found in PATH. Install Android platform-tools first.")


# --------------------------------------------------------------------------- device flow


def clear_marker(device: str | None) -> None:
    run_as(["rm", "-f", SESSION_MARKER], device=device)


def read_marker(device: str | None) -> dict | None:
    proc = run_as(["cat", SESSION_MARKER], device=device)
    if proc.returncode != 0 or not proc.stdout.strip():
        return None
    try:
        return json.loads(proc.stdout)
    except json.JSONDecodeError:
        return None


def start_demo(task: dict, cfg: dict, device: str | None) -> None:
    shell(["am", "force-stop", cfg["demo_package"]], device=device)
    page = task.get("page")
    if page is None:
        shell(["am", "start", "-n", cfg["demo_activity"]], device=device)
    else:
        shell(
            ["am", "start", "-n", cfg["demo_activity"], "--ei", "page", str(page)],
            device=device,
        )
    time.sleep(1.0)


def start_agent(task: dict, cfg: dict, device: str | None, args: argparse.Namespace) -> None:
    shell(["am", "force-stop", cfg["agent_package"]], device=device)
    cmd = [
        "am", "start", "-n", cfg["agent_activity"],
        "--es", "task", task["task"],
        "--ez", "auto_start", "true",
        "--ez", "baseline", "true" if args.baseline == "on" else "false",
        "--ez", "split_task", "true" if args.split_task == "on" else "false",
        "--ez", "save_assets", "true",
    ]
    if args.model_profile:
        cmd += ["--es", "model_profile", args.model_profile]
    if args.coordinate_space:
        cmd += ["--es", "coordinate_space", args.coordinate_space]
    shell(cmd, device=device)


def wait_for_completion(device: str | None, timeout_s: int,
                        previous_session: str | None) -> dict | None:
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        marker = read_marker(device)
        if marker and marker.get("sessionId") and marker["sessionId"] != previous_session:
            return marker
        time.sleep(2)
    return None


def pull_session(marker: dict, dest: Path, device: str | None) -> Path:
    session_id = marker["sessionId"]
    dest.mkdir(parents=True, exist_ok=True)
    remote = f"files/eval_sessions/{session_id}"

    proc = adb(
        ["exec-out", "run-as", AGENT_PKG, "tar", "-cf", "-", remote],
        device=device,
        binary=True,
    )
    if proc.returncode == 0 and proc.stdout:
        try:
            with tarfile.open(fileobj=io.BytesIO(proc.stdout), mode="r:") as tar:
                try:
                    tar.extractall(dest, filter="data")  # Python 3.12+
                except TypeError:
                    tar.extractall(dest)
            return dest
        except tarfile.TarError:
            pass

    # Fallback: pull the text artifacts one by one.
    session_dir = dest / "session"
    session_dir.mkdir(parents=True, exist_ok=True)
    for name in (
        "summary.json", "steps.csv", "report.md", "steps.json",
        "manifest.json", "logs.txt", "privacy_values.json",
        "placeholder_replacements.json",
    ):
        proc = run_as(["cat", f"{remote}/{name}"], device=device)
        if proc.returncode == 0 and proc.stdout:
            (session_dir / name).write_text(proc.stdout, encoding="utf-8")
    return dest


def find_summary(root: Path, session_id: str) -> dict | None:
    candidates = list(root.rglob("summary.json"))
    candidates.sort(key=lambda p: (session_id not in str(p), len(str(p))))
    for path in candidates:
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            continue
    return None


# --------------------------------------------------------------------------- reporting


FIELDS = [
    "run_id", "task_id", "task_name", "label", "baseline", "success",
    "step_count", "avg_step_ms", "avg_ocr_ms", "avg_redact_ms",
    "avg_model_ms", "avg_action_ms", "pii_exposure", "session_id",
    "note", "started_at", "device_model", "android_version", "git_commit",
    "evaluator", "score",
]


def _getprop(name: str, device: str | None) -> str:
    proc = shell(["getprop", name], device=device)
    return proc.stdout.strip() if proc.returncode == 0 else ""


def collect_manifest(device: str | None) -> dict:
    commit = ""
    try:
        proc = subprocess.run(
            ["git", "-C", str(REPO), "rev-parse", "--short", "HEAD"],
            capture_output=True,
            text=True,
            timeout=5,
        )
        if proc.returncode == 0:
            commit = proc.stdout.strip()
    except (OSError, subprocess.SubprocessError):
        pass
    return {
        "device_model": _getprop("ro.product.model", device),
        "android_version": _getprop("ro.build.version.release", device),
        "git_commit": commit,
    }


def row_from_summary(run_id: str, task: dict, args: argparse.Namespace,
                     summary: dict | None, session_id: str,
                     started_at: str, manifest: dict | None = None,
                     evaluation: dict | None = None,
                     note: str = "") -> dict:
    summary = summary or {}
    manifest = manifest or {}
    evaluation = evaluation or {}
    success = bool(evaluation.get("success", summary.get("taskSuccess", False)))
    return {
        "run_id": run_id,
        "task_id": task["id"],
        "task_name": task["name"],
        "label": args.label,
        "baseline": args.baseline,
        "success": success,
        "step_count": summary.get("stepCount", 0),
        "avg_step_ms": round(float(summary.get("averageStepMs", 0.0)), 1),
        "avg_ocr_ms": round(float(summary.get("averageOcrMs", 0.0)), 1),
        "avg_redact_ms": round(float(summary.get("averageRedactMs", 0.0)), 1),
        "avg_model_ms": round(float(summary.get("averageModelMs", 0.0)), 1),
        "avg_action_ms": round(float(summary.get("averageActionMs", 0.0)), 1),
        "pii_exposure": summary.get("cloudRawPrivacyExposureCount", 0),
        "session_id": session_id,
        "note": note,
        "started_at": started_at,
        "device_model": manifest.get("device_model", ""),
        "android_version": manifest.get("android_version", ""),
        "git_commit": manifest.get("git_commit", ""),
        "evaluator": args.evaluator,
        "score": evaluation.get("score", 1.0 if success else 0.0),
    }


def append_row(csv_path: Path, row: dict) -> None:
    new_file = not csv_path.exists()
    with csv_path.open("a", newline="", encoding="utf-8") as fh:
        writer = csv.DictWriter(fh, fieldnames=FIELDS)
        if new_file:
            writer.writeheader()
        writer.writerow(row)


def render_markdown(rows: list[dict], path: Path) -> None:
    grouped: dict[str, list[dict]] = {}
    for row in rows:
        grouped.setdefault(row["task_id"], []).append(row)

    lines = ["# Bench summary", "", "| task | runs | success | avg steps | avg step ms |", "|---|---|---|---|---|"]
    for task_id in sorted(grouped):
        group = grouped[task_id]
        runs = len(group)
        success = sum(1 for r in group if r["success"])
        avg_steps = sum(float(r["step_count"]) for r in group) / runs
        avg_ms = sum(float(r["avg_step_ms"]) for r in group) / runs
        lines.append(
            f"| {task_id} | {runs} | {success}/{runs} "
            f"| {avg_steps:.1f} | {avg_ms:.0f} |"
        )
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


# --------------------------------------------------------------------------- main


def load_config(path: Path) -> dict:
    data = json.loads(path.read_text(encoding="utf-8"))
    for key in ("agent_package", "agent_activity", "demo_package", "demo_activity"):
        if key not in data:
            sys.exit(f"tasks file missing required key: {key}")
    return data


def select_tasks(cfg: dict, args: argparse.Namespace) -> list[dict]:
    tasks = cfg["tasks"]
    if args.all:
        return tasks
    wanted = [t.strip() for t in (args.task or "").split(",") if t.strip()]
    if not wanted:
        return tasks
    by_id = {t["id"]: t for t in tasks}
    missing = [t for t in wanted if t not in by_id]
    if missing:
        sys.exit(f"unknown task id(s): {', '.join(missing)}")
    return [by_id[t] for t in wanted]


def dry_run(tasks: list[dict], cfg: dict, args: argparse.Namespace) -> None:
    for task in tasks:
        page = task.get("page")
        demo_cmd = f"am start -n {cfg['demo_activity']}" + (
            f" --ei page {page}" if page is not None else ""
        )
        agent_cmd = (
            f"am start -n {cfg['agent_activity']} "
            f"--es task {shlex.quote(task['task'])} --ez auto_start true "
            f"--ez baseline {'true' if args.baseline == 'on' else 'false'} "
            f"--ez split_task {'true' if args.split_task == 'on' else 'false'} "
            f"--ez save_assets true"
        )
        if args.model_profile:
            agent_cmd += f" --es model_profile {args.model_profile}"
        if args.coordinate_space:
            agent_cmd += f" --es coordinate_space {args.coordinate_space}"
        print(f"[{task['id']}] {task['name']}")
        print(f"  adb shell {demo_cmd}")
        print(f"  adb shell {agent_cmd}")
        print(f"  # evaluator={args.evaluator}, poll {SESSION_MARKER}, timeout={task.get('timeout_s', args.timeout)}s")


def main() -> int:
    parser = argparse.ArgumentParser(description="PrivacyAgent bench runner")
    parser.add_argument("--tasks-file", type=Path, default=DEFAULT_TASKS)
    parser.add_argument("--task", help="comma separated task ids, e.g. T01,T02")
    parser.add_argument("--all", action="store_true", help="run every task (default)")
    parser.add_argument("--list", action="store_true", help="list tasks and exit")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--timeout", type=int, default=300, help="default per-run timeout seconds")
    parser.add_argument("--device", help="adb serial")
    parser.add_argument("--baseline", choices=["on", "off"], default="off",
                        help="on = privacy disabled (baseline comparison)")
    parser.add_argument("--split-task", choices=["on", "off"], default="on")
    parser.add_argument("--model-profile", help="model profile id to activate")
    parser.add_argument("--coordinate-space", choices=["auto", "pixel", "normalized_1000"],
                        help="override coordinate interpretation for this run")
    parser.add_argument("--label", default="", help="free-form label written to the CSV")
    parser.add_argument("--evaluator", choices=["app", "demo", "command"], default="app",
                        help="app=summary.taskSuccess, demo=heuristic, command=external script")
    parser.add_argument("--evaluator-cmd", help="shell command for --evaluator command")
    parser.add_argument("--evaluator-timeout", type=float, default=60.0)
    parser.add_argument("--results", type=Path, default=DEFAULT_RESULTS)
    parser.add_argument("--apk", type=Path, help="install agent apk before running")
    parser.add_argument("--demo-apk", type=Path, help="install demo apk before running")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--keep-going", action="store_true", help="continue after a failed run")
    args = parser.parse_args()

    cfg = load_config(args.tasks_file)
    tasks = select_tasks(cfg, args)

    if args.list:
        for task in tasks:
            print(f"{task['id']:>4}  {task['name']:<28} page={task.get('page')}  {task['task']}")
        return 0

    if args.dry_run:
        dry_run(tasks, cfg, args)
        return 0

    require_adb()
    manifest = collect_manifest(args.device)
    print(
        f"device={manifest['device_model'] or '?'} "
        f"android={manifest['android_version'] or '?'} "
        f"commit={manifest['git_commit'] or '?'}"
    )
    if args.apk:
        adb(["install", "-r", str(args.apk)], device=args.device, check=True)
    if args.demo_apk:
        adb(["install", "-r", str(args.demo_apk)], device=args.device, check=True)

    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    run_root = args.results / stamp
    run_root.mkdir(parents=True, exist_ok=True)
    csv_path = run_root / "runs.csv"
    rows: list[dict] = []

    total = len(tasks) * args.repeat
    index = 0
    for task in tasks:
        for attempt in range(1, args.repeat + 1):
            index += 1
            run_id = f"{task['id']}-{attempt:02d}"
            print(f"[{index}/{total}] {run_id} {task['name']}", flush=True)
            started_at = datetime.now().isoformat(timespec="seconds")
            run_dir = run_root / run_id
            run_dir.mkdir(parents=True, exist_ok=True)
            (run_dir / "run_meta.json").write_text(
                json.dumps(
                    {
                        "run_id": run_id,
                        "task": task,
                        "baseline": args.baseline,
                        "split_task": args.split_task,
                        "model_profile": args.model_profile,
                        "coordinate_space": args.coordinate_space,
                        "label": args.label,
                        "evaluator": args.evaluator,
                        "started_at": started_at,
                        "manifest": manifest,
                    },
                    ensure_ascii=False,
                    indent=2,
                ),
                encoding="utf-8",
            )

            previous = read_marker(args.device)
            previous_id = previous.get("sessionId") if previous else None
            clear_marker(args.device)
            start_demo(task, cfg, args.device)
            start_agent(task, cfg, args.device, args)

            timeout_s = int(task.get("timeout_s", args.timeout))
            marker = wait_for_completion(args.device, timeout_s, previous_id)
            session_id = marker.get("sessionId", "") if marker else ""
            note = ""
            summary = None
            if marker is None:
                note = f"timeout after {timeout_s}s"
                print(f"  ! {note}")
            else:
                dest = run_dir
                pull_session(marker, dest, args.device)
                summary = find_summary(dest, session_id)
                if summary is None:
                    note = "summary.json not found"
            evaluation = evaluate_session(
                run_dir,
                summary,
                args.evaluator,
                args.evaluator_cmd,
                args.evaluator_timeout,
            )
            if not evaluation.get("success") and evaluation.get("detail") and not note:
                note = str(evaluation["detail"])[:200]
            row = row_from_summary(
                run_id, task, args, summary, session_id, started_at, manifest, evaluation, note
            )
            append_row(csv_path, row)
            rows.append(row)
            print(f"  success={row['success']} steps={row['step_count']} "
                  f"avg_step_ms={row['avg_step_ms']} {note}".rstrip())

            if note and not args.keep_going:
                print("stopping on first failed run (use --keep-going to continue)")
                break

    render_markdown(rows, run_root / "summary.md")
    print(f"\nresults: {run_root}")
    print(f"csv:     {csv_path}")
    print(f"markdown:{run_root / 'summary.md'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
