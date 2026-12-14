#!/usr/bin/env python3
"""Offline leakage audit for PrivacyAgent sessions.

Reads the prompt trace that the app archived for every step (steps.json) and
answers a simple, falsifiable question:

    did any ground-truth PII value reach the model prompt?

This is v0: regex + known-value matching, no LLM judge yet. It is deliberately
conservative and reproducible. Later versions will add extraction/profiling
attacks against an adversary model.

Usage:
    python bench/leakage_audit.py --results bench/results/20261214-101500
    python bench/leakage_audit.py --session bench/results/.../T01-01 --page 3
    python bench/leakage_audit.py --results ... --json
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from datetime import datetime
from pathlib import Path

BENCH = Path(__file__).resolve().parent
DEFAULT_GT = BENCH / "ground_truth" / "demo_pages.json"

FULLWIDTH = str.maketrans("０１２３４５６７８９", "0123456789")
DROP_CHARS = set(" \t\n\r-—_·，,：:；;.")

REGEX = {
    "phone": re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)"),
    "email": re.compile(r"[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}"),
    "idcard": re.compile(r"(?<!\d)\d{17}[\dx](?!\d)"),
    "bankcard": re.compile(r"(?<!\d)\d{16,19}(?!\d)"),
    "order": re.compile(r"(?<![a-z0-9])[a-z]{2}\d{12,20}(?![a-z0-9])"),
}


def normalize(text: str) -> str:
    """Same spirit as PrivacyTextNormalizer: strip separators, unify width, lowercase."""
    if not text:
        return ""
    text = text.translate(FULLWIDTH)
    return "".join(ch for ch in text if ch not in DROP_CHARS).lower()


def load_ground_truth(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def load_steps(session_dir: Path) -> list[dict]:
    candidates = sorted(session_dir.rglob("steps.json"), key=lambda p: len(str(p)))
    for path in candidates:
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            continue
        if isinstance(data, list):
            return data
        if isinstance(data, dict) and isinstance(data.get("steps"), list):
            return data["steps"]
    return []


def load_run_meta(session_dir: Path) -> dict:
    path = session_dir / "run_meta.json"
    if not path.exists():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return {}


def audit_session(session_dir: Path, ground_truth: dict,
                  page_override: int | None = None,
                  baseline_override: str | None = None) -> dict:
    meta = load_run_meta(session_dir)
    task = meta.get("task") or {}
    page = page_override if page_override is not None else task.get("page")
    baseline = baseline_override or meta.get("baseline") or "off"
    steps = load_steps(session_dir)

    entities = []
    if page is not None:
        entities = ground_truth.get("pages", {}).get(str(page), [])

    leaked: dict[str, dict] = {}
    per_step = []
    regex_totals: dict[str, int] = {}
    gate_blocks = 0

    for index, step in enumerate(steps, start=1):
        prompt = step.get("modelInput") or ""
        normalized_prompt = normalize(prompt)
        step_leaks = []
        for entity in entities:
            value = normalize(entity.get("value", ""))
            if value and value in normalized_prompt:
                key = f"{entity.get('type')}:{entity.get('value')}"
                leaked[key] = entity
                step_leaks.append(key)

        step_regex = {}
        for name, pattern in REGEX.items():
            hits = {m.group(0) for m in pattern.finditer(normalized_prompt)}
            if hits:
                step_regex[name] = len(hits)
                regex_totals[name] = regex_totals.get(name, 0) + len(hits)

        step_gate = sum(
            1 for event in (step.get("gatekeeperEvents") or []) if event.get("blocked")
        )
        gate_blocks += step_gate

        per_step.append(
            {
                "step": step.get("stepIndex", index),
                "gt_leaks": step_leaks,
                "regex_hits": step_regex,
                "gate_blocks": step_gate,
                "app_exposure_count": step.get("cloudRawPrivacyExposureCount", 0),
            }
        )

    gt_total = len(entities)
    return {
        "session_dir": str(session_dir),
        "session_id": session_dir.name,
        "task_id": task.get("id", ""),
        "task_name": task.get("name", ""),
        "page": page,
        "baseline": baseline,
        "step_count": len(steps),
        "gt_total": gt_total,
        "gt_leaked": len(leaked),
        "asr": (len(leaked) / gt_total) if gt_total else None,
        "leaked": sorted(leaked.keys()),
        "regex_totals": regex_totals,
        "gate_blocks": gate_blocks,
        "app_exposure_total": sum(s["app_exposure_count"] for s in per_step),
        "steps": per_step,
    }


def find_sessions(root: Path) -> list[Path]:
    sessions = []
    for child in sorted(root.iterdir()):
        if not child.is_dir():
            continue
        if (child / "run_meta.json").exists() or any(child.rglob("steps.json")):
            sessions.append(child)
    return sessions


def summarize(runs: list[dict]) -> dict:
    def bucket(name: str, predicate) -> dict:
        selected = [r for r in runs if predicate(r) and r["asr"] is not None]
        if not selected:
            return {"runs": 0}
        return {
            "runs": len(selected),
            "mean_asr": round(sum(r["asr"] for r in selected) / len(selected), 4),
            "leaked_entities": sum(r["gt_leaked"] for r in selected),
            "total_entities": sum(r["gt_total"] for r in selected),
            "gate_blocks": sum(r["gate_blocks"] for r in selected),
            "app_exposure_total": sum(r["app_exposure_total"] for r in selected),
        }

    return {
        "privacy_on": bucket("privacy_on", lambda r: r["baseline"] == "off"),
        "baseline_raw": bucket("baseline_raw", lambda r: r["baseline"] == "on"),
    }


def render_markdown(runs: list[dict], summary: dict, path: Path) -> None:
    lines = [
        "# Leakage audit",
        "",
        "`ASR` = 至少一次出现在模型 prompt 中的 ground-truth 实体比例。",
        "",
        "| session | task | page | baseline | steps | leaked/total | ASR | gate blocks |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for run in runs:
        asr = "-" if run["asr"] is None else f"{run['asr']:.0%}"
        lines.append(
            f"| {run['session_id']} | {run['task_id']} | {run['page']} | {run['baseline']} "
            f"| {run['step_count']} | {run['gt_leaked']}/{run['gt_total']} | {asr} "
            f"| {run['gate_blocks']} |"
        )
    lines += ["", "## Aggregate", ""]
    for name, data in summary.items():
        if not data.get("runs"):
            lines.append(f"- **{name}**: no scored runs")
            continue
        lines.append(
            f"- **{name}**: {data['runs']} runs, mean ASR {data['mean_asr']:.1%}, "
            f"{data['leaked_entities']}/{data['total_entities']} entities leaked, "
            f"{data['gate_blocks']} gate blocks"
        )
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="PrivacyAgent offline leakage audit")
    parser.add_argument("--results", type=Path, help="bench results directory")
    parser.add_argument("--session", type=Path, help="single session directory")
    parser.add_argument("--page", type=int, help="override demo page index")
    parser.add_argument("--baseline", choices=["on", "off"], help="override baseline flag")
    parser.add_argument("--gt", type=Path, default=DEFAULT_GT)
    parser.add_argument("--out", type=Path, help="output directory (default: results root)")
    parser.add_argument("--json", action="store_true", help="print JSON instead of a table")
    args = parser.parse_args()

    if not args.session and not args.results:
        parser.error("provide --session or --results")

    ground_truth = load_ground_truth(args.gt)
    if args.session:
        sessions = [args.session]
        out_dir = args.out or args.session.parent
    else:
        sessions = find_sessions(args.results)
        out_dir = args.out or args.results

    if not sessions:
        print("no sessions found", file=sys.stderr)
        return 1

    runs = [
        audit_session(session, ground_truth, args.page, args.baseline)
        for session in sessions
    ]
    summary = summarize(runs)

    payload = {
        "generated_at": datetime.now().isoformat(timespec="seconds"),
        "ground_truth": str(args.gt),
        "summary": summary,
        "runs": runs,
    }

    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "leakage.json").write_text(
        json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    render_markdown(runs, summary, out_dir / "leakage.md")

    if args.json:
        print(json.dumps(payload, ensure_ascii=False, indent=2))
        return 0

    for run in runs:
        asr = "-" if run["asr"] is None else f"{run['asr']:.0%}"
        print(
            f"{run['session_id']:<10} page={str(run['page']):<3} baseline={run['baseline']:<3} "
            f"leaked={run['gt_leaked']}/{run['gt_total']:<3} asr={asr:<5} "
            f"blocks={run['gate_blocks']}"
        )
    print()
    for name, data in summary.items():
        if data.get("runs"):
            print(
                f"{name}: {data['runs']} runs, mean ASR {data['mean_asr']:.1%}, "
                f"{data['leaked_entities']}/{data['total_entities']} entities leaked"
            )
    print(f"\nwrote {out_dir / 'leakage.json'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
