#!/usr/bin/env python3
"""Fetch the non-versioned HaS weights from ModelScope.

Only models that have a stable public ModelScope URL are listed here. PP-OCR
`.nb` files and `libppocr_demo.so` still have to be copied from the PaddleOCR
Lite demo (see docs/RUNBOOK.md §2).

Usage:
    python scripts/fetch_models.py --dry-run
    python scripts/fetch_models.py
    python scripts/fetch_models.py --only has_text
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
import time
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
WORKSPACE = REPO.parents[3]
TOOLS = WORKSPACE / "tools"

MODELS = [
    {
        "key": "has_text",
        "label": "HaS-Text Q4_K_M",
        "url": (
            "https://modelscope.cn/api/v1/models/TencentXuanwu/HaS_Text_0209_0.6B_Q4"
            "/repo?Revision=master&FilePath=HaS_Text_0209_0.6B_Q4_K_M.gguf"
        ),
        "target": "app/src/main/assets/HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf",
        "size": 396704576,
    },
    {
        "key": "has_image_pt",
        "label": "HaS-Image FP32 .pt",
        "url": (
            "https://modelscope.cn/api/v1/models/TencentXuanwu/HaS_Image_0209_FP32"
            "/repo?Revision=master&FilePath=sensitive_seg_best.pt"
        ),
        "target_abs": TOOLS / "models" / "HaS_Image_0209_FP32" / "sensitive_seg_best.pt",
        "size": 124831393,
    },
]


def human(n: int) -> str:
    if n >= 1024 * 1024:
        return f"{n / 1048576:.1f} MB"
    if n >= 1024:
        return f"{n / 1024:.0f} KB"
    return f"{n} B"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def target_for(model: dict, repo: Path) -> Path:
    if model.get("target_abs") is not None:
        return Path(model["target_abs"])
    return repo / model["target"]


def display_path(target: Path, repo: Path) -> str:
    for base in (repo, WORKSPACE):
        try:
            return str(target.relative_to(base))
        except ValueError:
            continue
    return str(target)


def download(model: dict, target: Path, timeout: float) -> bool:
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_suffix(target.suffix + ".part")
    print(f"[fetch] {model['label']} -> {target}")
    existing = tmp.stat().st_size if tmp.exists() else 0
    if existing:
        print(f"  resuming from {human(existing)}")
    headers = {"User-Agent": "Mozilla/5.0"}
    if existing:
        headers["Range"] = f"bytes={existing}-"
    request = urllib.request.Request(model["url"], headers=headers)
    started = time.time()
    with urllib.request.urlopen(request, timeout=timeout) as response:
        resumed = response.status == 206 and existing > 0
        mode = "ab" if resumed else "wb"
        done = existing if resumed else 0
        total = int(response.headers.get("Content-Length") or model.get("size") or 0)
        if resumed and model.get("size"):
            total = model["size"]
        with tmp.open(mode) as fh:
            last_report = 0
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                fh.write(chunk)
                done += len(chunk)
                if done - last_report >= 50 * 1024 * 1024:
                    last_report = done
                    elapsed = max(time.time() - started, 0.1)
                    print(f"  {done / 1048576:.0f}/{total / 1048576:.0f} MB "
                          f"({done / 1048576 / elapsed:.1f} MB/s)", flush=True)
    expected = model.get("size")
    actual = tmp.stat().st_size
    if expected and actual != expected:
        print(f"[error] size mismatch: {actual} != {expected}")
        tmp.unlink(missing_ok=True)
        return False
    tmp.replace(target)
    print(f"[ok] {human(actual)} sha256={sha256(target)[:16]}")
    return True


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo", type=Path, default=REPO)
    parser.add_argument("--only", help="comma separated keys: has_text,has_image_pt")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--force", action="store_true")
    parser.add_argument("--timeout", type=float, default=120.0)
    args = parser.parse_args()

    wanted = [s.strip() for s in (args.only or "").split(",") if s.strip()]
    models = [m for m in MODELS if not wanted or m["key"] in wanted]
    if not models:
        print("no matching models")
        return 2

    manifest = []
    failures = 0
    for model in models:
        target = target_for(model, args.repo)
        if target.exists() and not args.force:
            size = target.stat().st_size
            print(f"[skip] {model['label']} exists ({human(size)})")
            manifest.append({"key": model["key"], "path": display_path(target, args.repo),
                             "size": size, "sha256": sha256(target)})
            continue
        if args.dry_run:
            print(f"[plan] {model['label']} {model['url']} -> {target}")
            continue
        try:
            if not download(model, target, args.timeout):
                failures += 1
                continue
            manifest.append({"key": model["key"], "path": display_path(target, args.repo),
                             "size": target.stat().st_size, "sha256": sha256(target)})
        except Exception as exc:  # noqa: BLE001
            print(f"[error] {model['label']}: {exc}")
            failures += 1

    if manifest and not args.dry_run:
        manifest_path = args.repo / "models_download_manifest.json"
        manifest_path.write_text(
            json.dumps({"models": manifest}, ensure_ascii=False, indent=2),
            encoding="utf-8",
        )
        print(f"manifest: {manifest_path}")
    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
