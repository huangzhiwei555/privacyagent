#!/usr/bin/env python3
"""Join bench runs with leakage audit into a privacy-utility table.

Input:
  <results>/runs.csv       written by bench/run.py
  <results>/leakage.json   written by bench/leakage_audit.py

Output:
  <results>/pareto.csv
  <results>/pareto.md

The point is to stop reading success rate and leakage in two separate files.
"""

from __future__ import annotations

import argparse
import csv
import json
from pathlib import Path


def load_runs(path: Path) -> list[dict]:
    # utf-8-sig tolerates CSVs produced by Excel/PowerShell with a BOM.
    with path.open(encoding="utf-8-sig", newline="") as fh:
        return list(csv.DictReader(fh))


def load_leakage(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def _float(value, default=None):
    try:
        return float(value)
    except (TypeError, ValueError):
        return default


def _bool(value) -> bool:
    return str(value).strip().lower() in {"true", "1", "yes", "y"}


def _mean(values: list[float]) -> float | None:
    return round(sum(values) / len(values), 4) if values else None


def build_rows(runs: list[dict], leakage: dict) -> list[dict]:
    by_run = {item.get("run_id"): item for item in leakage.get("runs", [])}
    groups: dict[tuple[str, str], list[dict]] = {}
    for row in runs:
        key = (row.get("label", "") or "(unlabeled)", row.get("baseline", "off") or "off")
        groups.setdefault(key, []).append(row)

    results = []
    for (label, baseline), rows in sorted(groups.items()):
        count = len(rows)
        success = sum(1 for r in rows if _bool(r.get("success")))
        step_ms = [_float(r.get("avg_step_ms")) for r in rows if _float(r.get("avg_step_ms")) is not None]
        asr_values = []
        recall_values = []
        gate_blocks = 0
        for row in rows:
            audit = by_run.get(row.get("run_id"))
            if not audit:
                continue
            if audit.get("asr") is not None:
                asr_values.append(float(audit["asr"]))
            if audit.get("llm_recall") is not None:
                recall_values.append(float(audit["llm_recall"]))
            gate_blocks += int(audit.get("gate_blocks") or 0)
        results.append(
            {
                "label": label,
                "baseline": baseline,
                "runs": count,
                "success_rate": round(success / count, 4) if count else None,
                "mean_asr": _mean(asr_values),
                "mean_llm_recall": _mean(recall_values),
                "avg_step_ms": _mean([v for v in step_ms if v is not None]),
                "gate_blocks": gate_blocks,
            }
        )
    return results


def render_markdown(rows: list[dict], path: Path) -> None:
    lines = [
        "# Privacy–utility summary",
        "",
        "| label | baseline | runs | success | mean ASR | LLM recall | avg step ms | gate blocks |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for row in rows:
        asr = "-" if row["mean_asr"] is None else f"{row['mean_asr']:.1%}"
        recall = "-" if row["mean_llm_recall"] is None else f"{row['mean_llm_recall']:.1%}"
        success = "-" if row["success_rate"] is None else f"{row['success_rate']:.0%}"
        step = "-" if row["avg_step_ms"] is None else f"{row['avg_step_ms']:.0f}"
        lines.append(
            f"| {row['label']} | {row['baseline']} | {row['runs']} | {success} "
            f"| {asr} | {recall} | {step} | {row['gate_blocks']} |"
        )
    lines += [
        "",
        "> ASR 越低越好，success 越高越好。两条曲线一起看才是 Pareto。",
    ]
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def main() -> int:
    parser = argparse.ArgumentParser(description="PrivacyAgent privacy-utility summary")
    parser.add_argument("--results", type=Path, required=True)
    parser.add_argument("--runs", type=Path, help="default: <results>/runs.csv")
    parser.add_argument("--leakage", type=Path, help="default: <results>/leakage.json")
    parser.add_argument("--out", type=Path, help="default: <results>")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()

    runs_path = args.runs or args.results / "runs.csv"
    leakage_path = args.leakage or args.results / "leakage.json"
    out_dir = args.out or args.results
    if not runs_path.exists():
        parser.error(f"missing {runs_path}")
    if not leakage_path.exists():
        parser.error(f"missing {leakage_path}")

    rows = build_rows(load_runs(runs_path), load_leakage(leakage_path))
    out_dir.mkdir(parents=True, exist_ok=True)
    with (out_dir / "pareto.csv").open("w", encoding="utf-8", newline="") as fh:
        writer = csv.DictWriter(fh, fieldnames=list(rows[0].keys()) if rows else [])
        if rows:
            writer.writeheader()
            writer.writerows(rows)
    render_markdown(rows, out_dir / "pareto.md")

    if args.json:
        print(json.dumps(rows, ensure_ascii=False, indent=2))
    else:
        for row in rows:
            asr = "-" if row["mean_asr"] is None else f"{row['mean_asr']:.1%}"
            print(
                f"{row['label']:<16} baseline={row['baseline']:<3} runs={row['runs']:<3} "
                f"success={row['success_rate']:.0%} asr={asr}"
            )
        print(f"\nwrote {out_dir / 'pareto.md'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
