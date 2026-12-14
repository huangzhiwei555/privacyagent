#!/usr/bin/env python3
"""Session analyzer: stage timing and failure taxonomy.

The app archives a per-step `readableLog` that contains a JSON block:

    【步骤运行摘要-输出】
    ```json
    {"pipeline":[{"stage":"OCR识别界面文本","elapsed_ms":612}, ...]}
    ```

This script parses that block, so stage numbers stay identical to what the
device measured. No re-instrumentation required.

Usage:
    python bench/analyze.py --results bench/results/20261214-101500
    python bench/analyze.py --session bench/results/.../T01-01
"""

from __future__ import annotations

import argparse
import json
import math
from pathlib import Path

STAGE_TITLES = {
    "截取当前屏幕": "screenshot",
    "OCR识别界面文本": "ocr",
    "端侧隐私脱敏和图像隐私检测": "privacy",
    "生成掩码图和定位诊断图": "mask",
    "构造 AgentProg 上下文并请求模型": "model",
    "执行动作": "action",
}


def load_steps(session_dir: Path) -> list[dict]:
    for path in sorted(session_dir.rglob("steps.json"), key=lambda p: len(str(p))):
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            continue
        if isinstance(data, list):
            return data
        if isinstance(data, dict) and isinstance(data.get("steps"), list):
            return data["steps"]
    return []


def parse_pipeline(readable_log: str | None) -> list[dict]:
    if not readable_log:
        return []
    marker = "【步骤运行摘要-输出】"
    start = readable_log.find(marker)
    if start < 0:
        return []
    fence = readable_log.find("```json", start)
    if fence < 0:
        return []
    body_start = readable_log.find("\n", fence)
    body_end = readable_log.find("```", body_start + 1)
    if body_start < 0 or body_end < 0:
        return []
    try:
        payload = json.loads(readable_log[body_start:body_end].strip())
    except json.JSONDecodeError:
        return []
    pipeline = payload.get("pipeline")
    return pipeline if isinstance(pipeline, list) else []


def percentile(values: list[float], p: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    index = max(0, math.ceil(p / 100 * len(ordered)) - 1)
    return ordered[index]


def classify(step: dict) -> str:
    action = str(step.get("action", "")).lower()
    result = str(step.get("actionExecutionResult", "")).lower()
    reason = str(step.get("blockedReason") or "").lower()
    if action == "cloud_error":
        return "cloud_error"
    if action == "privacy_outbound_blocked" or "outbound" in reason:
        return "outbound_blocked"
    if result == "privacy_gate_blocked":
        return "inbound_blocked"
    if result == "failed":
        return "action_failed"
    if action == "wait":
        return "wait"
    if action in {"", "none"}:
        return "unknown"
    return "ok"


def analyze_session(session_dir: Path) -> dict:
    steps = load_steps(session_dir)
    stage_values: dict[str, list[float]] = {}
    failures: dict[str, int] = {}
    parsed_steps = 0

    for step in steps:
        pipeline = parse_pipeline(step.get("readableLog"))
        if pipeline:
            parsed_steps += 1
        for item in pipeline:
            stage = str(item.get("stage", ""))
            if not stage:
                continue
            try:
                value = float(item.get("elapsed_ms") or 0)
            except (TypeError, ValueError):
                continue
            stage_values.setdefault(stage, []).append(value)
        failures[classify(step)] = failures.get(classify(step), 0) + 1

    stats = []
    for stage, values in stage_values.items():
        stats.append(
            {
                "stage": stage,
                "label": STAGE_TITLES.get(stage, stage),
                "count": len(values),
                "mean_ms": round(sum(values) / len(values), 1),
                "p50_ms": percentile(values, 50),
                "p95_ms": percentile(values, 95),
            }
        )
    stats.sort(key=lambda item: item["mean_ms"], reverse=True)
    total_mean = sum(item["mean_ms"] for item in stats)
    for item in stats:
        item["share"] = round(item["mean_ms"] / total_mean, 4) if total_mean else None

    return {
        "run_id": session_dir.name,
        "steps": len(steps),
        "parsed_steps": parsed_steps,
        "stages": stats,
        "total_mean_ms": round(total_mean, 1),
        "failures": failures,
    }


def find_sessions(root: Path) -> list[Path]:
    sessions = []
    for child in sorted(root.iterdir()):
        if child.is_dir() and any(child.rglob("steps.json")):
            sessions.append(child)
    return sessions


def render_markdown(sessions: list[dict], path: Path) -> None:
    lines = ["# Session timing & failures", ""]
    for session in sessions:
        lines += [
            f"## {session['run_id']}",
            "",
            f"steps={session['steps']} parsed={session['parsed_steps']} "
            f"mean_total_ms={session['total_mean_ms']}",
            "",
            "| stage | mean ms | p50 | p95 | share |",
            "|---|---|---|---|---|",
        ]
        for stage in session["stages"]:
            share = "-" if stage["share"] is None else f"{stage['share']:.0%}"
            lines.append(
                f"| {stage['stage']} | {stage['mean_ms']} | {stage['p50_ms']} "
                f"| {stage['p95_ms']} | {share} |"
            )
        lines += ["", "Failures: " + ", ".join(
            f"{k}={v}" for k, v in sorted(session["failures"].items())
        ), ""]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="PrivacyAgent session analyzer")
    parser.add_argument("--results", type=Path)
    parser.add_argument("--session", type=Path)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()

    if not args.results and not args.session:
        parser.error("provide --results or --session")

    if args.session:
        sessions = [args.session]
        out_dir = args.out or args.session.parent
    else:
        sessions = find_sessions(args.results)
        out_dir = args.out or args.results
    if not sessions:
        print("no sessions found")
        return 1

    results = [analyze_session(session) for session in sessions]
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "analysis.json").write_text(
        json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    render_markdown(results, out_dir / "analysis.md")

    if args.json:
        print(json.dumps(results, ensure_ascii=False, indent=2))
        return 0

    for session in results:
        print(f"{session['run_id']}: steps={session['steps']} "
              f"parsed={session['parsed_steps']} total={session['total_mean_ms']}ms")
        for stage in session["stages"]:
            share = "-" if stage["share"] is None else f"{stage['share']:.0%}"
            print(f"  {stage['label']:<10} mean={stage['mean_ms']:>7}ms "
                  f"p95={stage['p95_ms']:>7} share={share}")
        print(f"  failures={session['failures']}")
    print(f"\nwrote {out_dir / 'analysis.md'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
