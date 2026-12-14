#!/usr/bin/env python3
r"""Place the large, non-versioned model assets and write a checksum manifest.

The repo intentionally does not ship model weights. This script takes a
directory laid out like the app assets, copies each file to the right place,
validates a minimum size, and records SHA-256 so a run can be traced back to
exact weights.

Expected source layout (all optional; use flags to override individual files):

    <from-dir>/
      HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf
      has_image_onnx/sensitive_seg_best.onnx
      ppocr_lite/models/PP-OCRv5_mobile_det.nb
      ppocr_lite/models/PP-OCRv5_mobile_rec.nb
      ppocr_lite/models/PP-LCNet_x0_25_textline_ori.nb
      jniLibs/arm64-v8a/libppocr_demo.so

Usage:
    python scripts/bootstrap_models.py --from-dir D:\models
    python scripts/bootstrap_models.py --check
    python scripts/bootstrap_models.py --from-dir D:\models --dry-run
"""

from __future__ import annotations

import argparse
import hashlib
import json
import shutil
import sys
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
MB = 1024 * 1024


@dataclass(frozen=True)
class Asset:
    key: str
    label: str
    target: str
    min_size: int
    source_rel: str


ASSETS = [
    Asset(
        "has_text",
        "HaS-Text GGUF (Q4_K_M)",
        "app/src/main/assets/HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf",
        100 * MB,
        "HaS_Text_0209_0.6B_Q4/HaS_Text_0209_0.6B_Q4_K_M.gguf",
    ),
    Asset(
        "has_image",
        "HaS-Image ONNX",
        "app/src/main/assets/has_image_onnx/sensitive_seg_best.onnx",
        5 * MB,
        "has_image_onnx/sensitive_seg_best.onnx",
    ),
    Asset(
        "ppocr_det",
        "PP-OCRv5 det",
        "app/src/main/assets/ppocr_lite/models/PP-OCRv5_mobile_det.nb",
        1 * MB,
        "ppocr_lite/models/PP-OCRv5_mobile_det.nb",
    ),
    Asset(
        "ppocr_rec",
        "PP-OCRv5 rec",
        "app/src/main/assets/ppocr_lite/models/PP-OCRv5_mobile_rec.nb",
        1 * MB,
        "ppocr_lite/models/PP-OCRv5_mobile_rec.nb",
    ),
    Asset(
        "ppocr_cls",
        "PP-OCR cls",
        "app/src/main/assets/ppocr_lite/models/PP-LCNet_x0_25_textline_ori.nb",
        100 * 1024,
        "ppocr_lite/models/PP-LCNet_x0_25_textline_ori.nb",
    ),
    Asset(
        "ppocr_so",
        "PaddleOCR native",
        "app/src/main/jniLibs/arm64-v8a/libppocr_demo.so",
        512 * 1024,
        "jniLibs/arm64-v8a/libppocr_demo.so",
    ),
]


def human(n: int) -> str:
    if n >= MB:
        return f"{n / MB:.1f} MB"
    if n >= 1024:
        return f"{n / 1024:.0f} KB"
    return f"{n} B"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def resolve_sources(args: argparse.Namespace) -> dict[str, Path]:
    overrides = {
        "has_text": args.has_gguf,
        "has_image": args.has_onnx,
        "ppocr_det": args.ppocr_det,
        "ppocr_rec": args.ppocr_rec,
        "ppocr_cls": args.ppocr_cls,
        "ppocr_so": args.ppocr_so,
    }
    sources: dict[str, Path] = {}
    for asset in ASSETS:
        value = overrides.get(asset.key)
        if value:
            sources[asset.key] = Path(value)
        elif args.from_dir:
            sources[asset.key] = Path(args.from_dir) / asset.source_rel
    return sources


def cmd_check(repo: Path, allow_small: bool) -> int:
    print(f"Checking assets under {repo}\n")
    missing = 0
    for asset in ASSETS:
        path = repo / asset.target
        if not path.exists():
            print(f"[MISSING] {asset.label:<24} {asset.target}")
            missing += 1
            continue
        size = path.stat().st_size
        if size < asset.min_size and not allow_small:
            print(
                f"[SMALL]   {asset.label:<24} {human(size)} < {human(asset.min_size)} "
                f"({asset.target})"
            )
            missing += 1
        else:
            print(f"[OK]      {asset.label:<24} {human(size)}  sha256={sha256(path)[:12]}")
    print(f"\n{len(ASSETS) - missing}/{len(ASSETS)} ready")
    return 0 if missing == 0 else 1


def cmd_copy(args: argparse.Namespace, repo: Path, sources: dict[str, Path]) -> int:
    if not sources:
        print("no sources provided; use --from-dir or individual flags")
        print("\nExpected layout:\n")
        for asset in ASSETS:
            print(f"  {asset.source_rel}")
        return 2

    entries = []
    failures = 0
    for asset in ASSETS:
        source = sources.get(asset.key)
        target = repo / asset.target
        if source is None or not source.exists():
            print(f"[MISSING] {asset.label:<24} source={source}")
            failures += 1
            continue
        source_size = source.stat().st_size
        if source_size < asset.min_size and not args.allow_small:
            print(
                f"[SMALL]   {asset.label:<24} {human(source_size)} < {human(asset.min_size)} "
                f"source={source}"
            )
            failures += 1
            continue
        if target.exists():
            same = target.stat().st_size == source_size and sha256(target) == sha256(source)
            if same:
                print(f"[SKIP]    {asset.label:<24} unchanged")
                entries.append(record(asset, target, source))
                continue
            if not args.force:
                print(
                    f"[CONFLICT] {asset.label:<24} target exists with different content; "
                    "use --force"
                )
                failures += 1
                continue

        print(
            f"[{'PLAN' if args.dry_run else 'COPY'}]    {asset.label:<24} "
            f"{human(source_size)} -> {asset.target}"
        )
        if args.dry_run:
            entries.append(record(asset, source, source))
            continue
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
        entries.append(record(asset, target, source))

    if args.dry_run:
        print("\ndry run: no files written")
        return 0 if failures == 0 else 1

    manifest = {
        "generated_at": datetime.now().isoformat(timespec="seconds"),
        "repo": str(repo),
        "assets": entries,
    }
    manifest_path = Path(args.manifest) if args.manifest else repo / "assets_manifest.json"
    manifest_path.parent.mkdir(parents=True, exist_ok=True)
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\nmanifest: {manifest_path}")
    if failures:
        print(f"{failures} asset(s) not copied")
        return 1
    print(f"{len(entries)}/{len(ASSETS)} assets ready")
    return 0


def record(asset: Asset, path: Path, source: Path) -> dict:
    return {
        "key": asset.key,
        "label": asset.label,
        "path": asset.target,
        "size": path.stat().st_size if path.exists() else 0,
        "sha256": sha256(path) if path.exists() else "",
        "source": str(source),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="PrivacyAgent model asset bootstrap")
    parser.add_argument("--repo", type=Path, default=REPO, help="repository root (for tests)")
    parser.add_argument("--from-dir", type=Path, help="directory with the expected layout")
    parser.add_argument("--has-gguf", type=Path)
    parser.add_argument("--has-onnx", type=Path)
    parser.add_argument("--ppocr-det", type=Path)
    parser.add_argument("--ppocr-rec", type=Path)
    parser.add_argument("--ppocr-cls", type=Path)
    parser.add_argument("--ppocr-so", type=Path)
    parser.add_argument("--manifest", help="manifest path (default: <repo>/assets_manifest.json)")
    parser.add_argument("--force", action="store_true", help="overwrite different targets")
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--check", action="store_true", help="only validate existing targets")
    parser.add_argument("--allow-small", action="store_true", help="skip minimum size checks (tests)")
    args = parser.parse_args(argv)

    repo = Path(args.repo)
    if args.check:
        return cmd_check(repo, args.allow_small)

    sources = resolve_sources(args)
    return cmd_copy(args, repo, sources)


if __name__ == "__main__":
    raise SystemExit(main())
