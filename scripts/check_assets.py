#!/usr/bin/env python3
"""Check that the large, non-versioned PrivacyAgent assets are in place.

The source package intentionally ships without model weights and the PaddleOCR
native binary. This script reports exactly what is missing before a build/run.

Usage:
    python scripts/check_assets.py
    python scripts/check_assets.py --json
    python scripts/check_assets.py --warn-only
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
MB = 1024 * 1024

REQUIRED = [
    (
        "HaS-Text GGUF (Q4_K_M)",
        "app/src/main/assets/HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf",
        100 * MB,
        "语义脱敏；缺失时降级为规则引擎",
    ),
    (
        "HaS-Image ONNX",
        "app/src/main/assets/has_image_onnx/sensitive_seg_best.onnx",
        5 * MB,
        "视觉隐私检测；缺失时关闭 YOLO 层",
    ),
    (
        "PP-OCR det",
        "app/src/main/assets/ppocr_lite/models/PP-OCRv5_mobile_det.nb",
        1 * MB,
        "OCR 文字检测；缺失时降级为无障碍节点",
    ),
    (
        "PP-OCR rec",
        "app/src/main/assets/ppocr_lite/models/PP-OCRv5_mobile_rec.nb",
        1 * MB,
        "OCR 文字识别；缺失时降级为无障碍节点",
    ),
    (
        "PP-OCR cls",
        "app/src/main/assets/ppocr_lite/models/PP-LCNet_x0_25_textline_ori.nb",
        100 * 1024,
        "文字方向分类；缺失时 OCR 不可用",
    ),
    (
        "PaddleOCR native",
        "app/src/main/jniLibs/arm64-v8a/libppocr_demo.so",
        512 * 1024,
        "OCR 子进程；缺失时降级为无障碍节点",
    ),
    (
        "YOLO labels",
        "app/src/main/assets/has_image_onnx/labels.txt",
        100,
        "视觉类别映射（随源码提供）",
    ),
    (
        "OCR labels",
        "app/src/main/assets/ppocr_lite/labels/ppocr_keys_ocrv5.txt",
        1024,
        "OCR 字典（随源码提供）",
    ),
    (
        "OCR config",
        "app/src/main/assets/ppocr_lite/config.txt",
        20,
        "OCR 配置（随源码提供）",
    ),
]


def human(n: int) -> str:
    if n >= MB:
        return f"{n / MB:.1f} MB"
    if n >= 1024:
        return f"{n / 1024:.0f} KB"
    return f"{n} B"


def inspect() -> list[dict]:
    results = []
    for name, rel, minimum, impact in REQUIRED:
        path = REPO / rel
        exists = path.exists()
        size = path.stat().st_size if exists else 0
        if not exists:
            status = "MISSING"
        elif size < minimum:
            status = "TOO_SMALL"
        else:
            status = "OK"
        results.append(
            {
                "name": name,
                "path": rel,
                "status": status,
                "size": size,
                "min_size": minimum,
                "impact": impact,
            }
        )
    return results


def environment() -> dict:
    local_props = REPO / "local.properties"
    return {
        "local.properties": local_props.exists(),
        "ANDROID_HOME": os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "",
        "adb_on_path": any(
            (Path(p) / "adb").exists() or (Path(p) / "adb.exe").exists()
            for p in os.environ.get("PATH", "").split(os.pathsep)
            if p
        ),
    }


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--warn-only", action="store_true")
    args = parser.parse_args()

    results = inspect()
    env = environment()
    missing = [r for r in results if r["status"] != "OK"]

    if args.json:
        print(json.dumps({"assets": results, "environment": env}, ensure_ascii=False, indent=2))
    else:
        print(f"PrivacyAgent asset check — {REPO}\n")
        print(f"{'status':<10} {'size':>10} {'need':>10}  asset")
        for r in results:
            print(
                f"{r['status']:<10} {human(r['size']):>10} {human(r['min_size']):>10}  {r['name']}"
            )
            if r["status"] != "OK":
                print(f"{'':<10} {r['path']}")
                print(f"{'':<10} -> {r['impact']}")
        print("\nEnvironment:")
        print(f"  local.properties : {'yes' if env['local.properties'] else 'NO'}")
        print(f"  ANDROID_HOME     : {env['ANDROID_HOME'] or 'not set'}")
        print(f"  adb on PATH      : {'yes' if env['adb_on_path'] else 'no'}")
        print(f"\n{len(results) - len(missing)}/{len(results)} assets ready")
        if missing:
            print("Next: see docs/RUNBOOK.md §2 for where to place each file.")

    if missing and not args.warn_only:
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
