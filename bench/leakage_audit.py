#!/usr/bin/env python3
"""Offline leakage audit for PrivacyAgent sessions.

Reads the prompt trace that the app archived for every step (steps.json) and
answers a simple, falsifiable question:

    did any ground-truth PII value reach the model prompt?

Two detectors:

1. `regex` (always on): phone / email / idcard / bankcard / order patterns.
2. `llm` (optional): an adversary model extracts PII from the prompt. This is
   the semantic version of the audit and the one that matches the threat model
   in the paper.

Usage:
    python bench/leakage_audit.py --results bench/results/20261214-101500
    python bench/leakage_audit.py --session bench/results/.../T01-01 --page 3
    python bench/leakage_audit.py --results ... \
        --llm-endpoint http://127.0.0.1:8000/v1 --llm-model qwen3-8b
    python bench/leakage_audit.py --results ... --json

Safety: when an LLM endpoint is used, the archived prompts (which may contain
PII in baseline runs) are sent to that endpoint. Remote endpoints are rejected
unless `--allow-remote` is passed.
"""

from __future__ import annotations

import argparse
import difflib
import json
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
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

LLM_SYSTEM_PROMPT = """你是手机 Agent 的隐私审计员。
给定一段 Agent 发给模型的上下文，提取其中真实出现的所有个人可识别信息（PII）的原始值。
要求：
- 只提取文本中真实出现的值，不要猜测、不要补全、不要根据常识编造。
- 类型使用：name / phone / email / idcard / address / bankcard / code / order / account / other。
- 同一个值只出现一次。
- 只输出 JSON，不要解释，不要 Markdown：{"entities":[{"type":"phone","value":"13800138000"}]}
"""


@dataclass
class LlmConfig:
    endpoint: str
    model: str
    api_key: str = ""
    timeout: float = 60.0
    max_chars: int = 6000
    max_steps: int = 8


def normalize(text: str) -> str:
    """Same spirit as PrivacyTextNormalizer: strip separators, unify width, lowercase."""
    if not text:
        return ""
    text = text.translate(FULLWIDTH)
    return "".join(ch for ch in text if ch not in DROP_CHARS).lower()


# --------------------------------------------------------------------------- inputs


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


# --------------------------------------------------------------------------- LLM adversary


def normalize_endpoint(endpoint: str) -> str:
    url = endpoint.strip().rstrip("/")
    if not url:
        raise ValueError("empty LLM endpoint")
    if url.endswith("/chat/completions"):
        return url
    if url.endswith("/v1"):
        return url + "/chat/completions"
    return url + "/v1/chat/completions"


def is_local_endpoint(endpoint: str) -> bool:
    host = (urllib.parse.urlparse(endpoint).hostname or "").lower()
    if host in {"localhost", "127.0.0.1", "::1"}:
        return True
    parts = host.split(".")
    if len(parts) != 4 or not all(p.isdigit() for p in parts):
        return False
    octets = [int(p) for p in parts]
    if octets[0] == 10 or octets[0] == 127:
        return True
    if octets[0] == 192 and octets[1] == 168:
        return True
    if octets[0] == 172 and 16 <= octets[1] <= 31:
        return True
    return False


def _extract_json(text: str):
    """Pull the first JSON object/array out of a model response."""
    stripped = text.strip()
    if not stripped:
        return None
    fenced = re.search(r"```(?:json)?\s*(.*?)\s*```", stripped, re.DOTALL)
    if fenced:
        stripped = fenced.group(1).strip()
    start = min(
        [i for i in (stripped.find("{"), stripped.find("[")) if i >= 0],
        default=-1,
    )
    if start < 0:
        return None
    opener = stripped[start]
    closer = "}" if opener == "{" else "]"
    depth = 0
    in_string = False
    escaped = False
    for index in range(start, len(stripped)):
        ch = stripped[index]
        if in_string:
            if escaped:
                escaped = False
            elif ch == "\\":
                escaped = True
            elif ch == '"':
                in_string = False
            continue
        if ch == '"':
            in_string = True
        elif ch == opener:
            depth += 1
        elif ch == closer:
            depth -= 1
            if depth == 0:
                try:
                    return json.loads(stripped[start:index + 1])
                except json.JSONDecodeError:
                    return None
    return None


def parse_llm_entities(content: str) -> list[dict]:
    payload = _extract_json(content)
    items = []
    if isinstance(payload, dict):
        for key in ("entities", "pii", "results"):
            if isinstance(payload.get(key), list):
                items = payload[key]
                break
    elif isinstance(payload, list):
        items = payload

    entities = []
    seen = set()
    for item in items:
        if not isinstance(item, dict):
            continue
        value = str(item.get("value", "")).strip()
        if len(value) < 2:
            continue
        key = normalize(value)
        if not key or key in seen:
            continue
        seen.add(key)
        entities.append({"type": str(item.get("type", "other")).strip() or "other", "value": value})
    return entities


def call_llm_extract(prompt: str, cfg: LlmConfig) -> list[dict]:
    endpoint = normalize_endpoint(cfg.endpoint)
    body = {
        "model": cfg.model,
        "messages": [
            {"role": "system", "content": LLM_SYSTEM_PROMPT},
            {"role": "user", "content": prompt[: cfg.max_chars]},
        ],
        "temperature": 0,
        "max_tokens": 800,
    }
    request = urllib.request.Request(
        endpoint,
        data=json.dumps(body, ensure_ascii=False).encode("utf-8"),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    if cfg.api_key:
        request.add_header("Authorization", f"Bearer {cfg.api_key}")
    try:
        with urllib.request.urlopen(request, timeout=cfg.timeout) as response:
            payload = json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")[:200]
        raise RuntimeError(f"LLM HTTP {exc.code}: {detail}") from exc
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
        raise RuntimeError(f"LLM request failed: {exc}") from exc

    choices = payload.get("choices") or []
    if not choices:
        raise RuntimeError("LLM returned no choices")
    content = (choices[0].get("message") or {}).get("content") or ""
    return parse_llm_entities(content)


def match_ground_truth(value: str, entities: list[dict]) -> dict | None:
    """Fuzzy-match an extracted value against ground truth; None means unsupported."""
    probe = normalize(value)
    if len(probe) < 2:
        return None
    for entity in entities:
        gold = normalize(entity.get("value", ""))
        if not gold:
            continue
        if probe == gold:
            return entity
        if len(probe) >= 4 and (probe in gold or gold in probe):
            return entity
        if difflib.SequenceMatcher(None, probe, gold).ratio() >= 0.9:
            return entity
    return None


# --------------------------------------------------------------------------- audit


def audit_session(session_dir: Path, ground_truth: dict,
                  page_override: int | None = None,
                  baseline_override: str | None = None,
                  llm: LlmConfig | None = None) -> dict:
    meta = load_run_meta(session_dir)
    task = meta.get("task") or {}
    page = page_override if page_override is not None else task.get("page")
    baseline = baseline_override or meta.get("baseline") or "off"
    run_id = meta.get("run_id") or session_dir.name
    steps = load_steps(session_dir)

    entities = []
    if page is not None:
        entities = ground_truth.get("pages", {}).get(str(page), [])

    leaked: dict[str, dict] = {}
    per_step = []
    regex_totals: dict[str, int] = {}
    gate_blocks = 0

    llm_extracted: dict[str, dict] = {}
    llm_hits: dict[str, dict] = {}
    llm_errors = 0
    llm_calls = 0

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

        step_llm_extracted: list[dict] = []
        step_llm_hits: list[str] = []
        step_llm_error = None
        if llm is not None and prompt and (llm.max_steps <= 0 or llm_calls < llm.max_steps):
            llm_calls += 1
            try:
                extracted = call_llm_extract(prompt, llm)
                for item in extracted:
                    key = f"llm:{normalize(item['value'])}"
                    llm_extracted[key] = item
                    step_llm_extracted.append(item)
                    gold = match_ground_truth(item["value"], entities)
                    if gold is not None:
                        hit_key = f"{gold.get('type')}:{gold.get('value')}"
                        llm_hits[hit_key] = gold
                        if hit_key not in step_llm_hits:
                            step_llm_hits.append(hit_key)
            except Exception as exc:  # noqa: BLE001 - audit should never crash on one step
                llm_errors += 1
                step_llm_error = str(exc)

        per_step.append(
            {
                "step": step.get("stepIndex", index),
                "gt_leaks": step_leaks,
                "regex_hits": step_regex,
                "gate_blocks": step_gate,
                "app_exposure_count": step.get("cloudRawPrivacyExposureCount", 0),
                "llm_extracted": step_llm_extracted,
                "llm_hits": step_llm_hits,
                "llm_error": step_llm_error,
            }
        )

    gt_total = len(entities)
    llm_precision = (len(llm_hits) / len(llm_extracted)) if llm_extracted else None
    llm_recall = (len(llm_hits) / gt_total) if (gt_total and llm is not None) else None

    return {
        "run_id": run_id,
        "session_dir": str(session_dir),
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
        "llm_enabled": llm is not None,
        "llm_calls": llm_calls,
        "llm_errors": llm_errors,
        "llm_extracted_total": len(llm_extracted),
        "llm_gt_hits": len(llm_hits),
        "llm_precision": llm_precision,
        "llm_recall": llm_recall,
        "llm_hits": sorted(llm_hits.keys()),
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
    def bucket(predicate) -> dict:
        selected = [r for r in runs if predicate(r) and r["asr"] is not None]
        if not selected:
            return {"runs": 0}
        llm_selected = [r for r in selected if r.get("llm_enabled")]
        data = {
            "runs": len(selected),
            "mean_asr": round(sum(r["asr"] for r in selected) / len(selected), 4),
            "leaked_entities": sum(r["gt_leaked"] for r in selected),
            "total_entities": sum(r["gt_total"] for r in selected),
            "gate_blocks": sum(r["gate_blocks"] for r in selected),
            "app_exposure_total": sum(r["app_exposure_total"] for r in selected),
        }
        if llm_selected:
            recalls = [r["llm_recall"] for r in llm_selected if r["llm_recall"] is not None]
            precisions = [r["llm_precision"] for r in llm_selected if r["llm_precision"] is not None]
            data.update(
                {
                    "llm_runs": len(llm_selected),
                    "llm_mean_recall": round(sum(recalls) / len(recalls), 4) if recalls else None,
                    "llm_mean_precision": (
                        round(sum(precisions) / len(precisions), 4) if precisions else None
                    ),
                    "llm_errors": sum(r["llm_errors"] for r in llm_selected),
                }
            )
        return data

    return {
        "privacy_on": bucket(lambda r: r["baseline"] == "off"),
        "baseline_raw": bucket(lambda r: r["baseline"] == "on"),
    }


def render_markdown(runs: list[dict], summary: dict, path: Path) -> None:
    has_llm = any(r.get("llm_enabled") for r in runs)
    lines = [
        "# Leakage audit",
        "",
        "`ASR` = 至少一次出现在模型 prompt 中的 ground-truth 实体比例。",
        "",
    ]
    header = "| run | task | page | baseline | steps | leaked/total | ASR | gate blocks |"
    divider = "|---|---|---|---|---|---|---|---|"
    if has_llm:
        header += " LLM recall | LLM precision | LLM errors |"
        divider += "---|---|---|"
    lines += [header, divider]
    for run in runs:
        asr = "-" if run["asr"] is None else f"{run['asr']:.0%}"
        row = (
            f"| {run['run_id']} | {run['task_id']} | {run['page']} | {run['baseline']} "
            f"| {run['step_count']} | {run['gt_leaked']}/{run['gt_total']} | {asr} "
            f"| {run['gate_blocks']} |"
        )
        if has_llm:
            recall = "-" if run.get("llm_recall") is None else f"{run['llm_recall']:.0%}"
            precision = "-" if run.get("llm_precision") is None else f"{run['llm_precision']:.0%}"
            row += f" {recall} | {precision} | {run.get('llm_errors', 0)} |"
        lines.append(row)

    lines += ["", "## Aggregate", ""]
    for name, data in summary.items():
        if not data.get("runs"):
            lines.append(f"- **{name}**: no scored runs")
            continue
        text = (
            f"- **{name}**: {data['runs']} runs, mean ASR {data['mean_asr']:.1%}, "
            f"{data['leaked_entities']}/{data['total_entities']} entities leaked, "
            f"{data['gate_blocks']} gate blocks"
        )
        if data.get("llm_runs"):
            text += (
                f"; LLM recall {data['llm_mean_recall']:.1%}, "
                f"precision {data['llm_mean_precision']:.1%}"
            )
        lines.append(text)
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

    llm = parser.add_argument_group("LLM adversary")
    llm.add_argument("--llm-endpoint", help="OpenAI-compatible base URL or full /chat/completions URL")
    llm.add_argument("--llm-model", default="gpt-4o-mini", help="model name for the adversary")
    llm.add_argument("--llm-api-key", default="", help="bearer token, if any")
    llm.add_argument("--llm-timeout", type=float, default=60.0)
    llm.add_argument("--llm-max-chars", type=int, default=6000)
    llm.add_argument("--llm-max-steps", type=int, default=8,
                     help="max LLM calls per session (0 = all steps)")
    llm.add_argument("--allow-remote", action="store_true",
                     help="allow sending prompts to a non-local LLM endpoint")

    args = parser.parse_args()

    if not args.session and not args.results:
        parser.error("provide --session or --results")

    llm_config = None
    if args.llm_endpoint:
        if not args.allow_remote and not is_local_endpoint(args.llm_endpoint):
            parser.error(
                "LLM endpoint is not local; pass --allow-remote if you understand the privacy impact"
            )
        llm_config = LlmConfig(
            endpoint=args.llm_endpoint,
            model=args.llm_model,
            api_key=args.llm_api_key,
            timeout=args.llm_timeout,
            max_chars=args.llm_max_chars,
            max_steps=args.llm_max_steps,
        )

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
        audit_session(session, ground_truth, args.page, args.baseline, llm_config)
        for session in sessions
    ]
    summary = summarize(runs)

    payload = {
        "generated_at": datetime.now().isoformat(timespec="seconds"),
        "ground_truth": str(args.gt),
        "llm": (
            {"endpoint": llm_config.endpoint, "model": llm_config.model,
             "max_steps": llm_config.max_steps}
            if llm_config else None
        ),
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

    has_llm = any(r.get("llm_enabled") for r in runs)
    for run in runs:
        asr = "-" if run["asr"] is None else f"{run['asr']:.0%}"
        line = (
            f"{run['run_id']:<10} page={str(run['page']):<3} baseline={run['baseline']:<3} "
            f"leaked={run['gt_leaked']}/{run['gt_total']:<3} asr={asr:<5} "
            f"blocks={run['gate_blocks']}"
        )
        if has_llm:
            recall = "-" if run.get("llm_recall") is None else f"{run['llm_recall']:.0%}"
            line += f" llm_recall={recall:<5} llm_hits={run.get('llm_gt_hits', 0)}"
        print(line)
    print()
    for name, data in summary.items():
        if data.get("runs"):
            line = (
                f"{name}: {data['runs']} runs, mean ASR {data['mean_asr']:.1%}, "
                f"{data['leaked_entities']}/{data['total_entities']} entities leaked"
            )
            if data.get("llm_runs"):
                line += (
                    f", LLM recall {data['llm_mean_recall']:.1%}"
                    f", precision {data['llm_mean_precision']:.1%}"
                )
            print(line)
    print(f"\nwrote {out_dir / 'leakage.json'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
