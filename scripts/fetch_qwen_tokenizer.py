#!/usr/bin/env python3
"""Download the Qwen2.5 tokenizer.json (7 MB) used for exact prompt-token counting.

The file is only needed by the prompt-budget tests/tools (QwenTokenizer), not by
the Android app at runtime. Default target mirrors the other external tools:

    <workspace>/tools/tokenizers/qwen2.5/tokenizer.json

Usage:
    python scripts/fetch_qwen_tokenizer.py [--out PATH] [--force]
"""
from __future__ import annotations

import argparse
import os
import sys
import urllib.request
from pathlib import Path

URLS = [
    "https://modelscope.cn/api/v1/models/Qwen/Qwen2.5-7B-Instruct/repo?Revision=master&FilePath=tokenizer.json",
    "https://hf-mirror.com/Qwen/Qwen2.5-7B-Instruct/resolve/main/tokenizer.json",
]


def default_out() -> Path:
    repo = Path(__file__).resolve().parent.parent
    for up in [repo, *repo.parents]:
        tools = up / "tools"
        if tools.is_dir():
            return tools / "tokenizers" / "qwen2.5" / "tokenizer.json"
    return repo / "tools" / "tokenizers" / "qwen2.5" / "tokenizer.json"


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, default=None)
    parser.add_argument("--force", action="store_true")
    args = parser.parse_args()

    out = args.out or default_out()
    if out.is_file() and out.stat().st_size > 1_000_000 and not args.force:
        print(f"exists: {out} ({out.stat().st_size} bytes)")
        return 0
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(".json.part")
    errors = []
    for url in URLS:
        try:
            print(f"GET {url}")
            req = urllib.request.Request(url, headers={"User-Agent": "privacyagent-tokenizer-fetch"})
            with urllib.request.urlopen(req, timeout=120) as resp, open(tmp, "wb") as fh:
                while True:
                    chunk = resp.read(1 << 16)
                    if not chunk:
                        break
                    fh.write(chunk)
            data = tmp.read_bytes()
            if len(data) < 1_000_000 or b'"model"' not in data[:4096]:
                raise ValueError(f"unexpected payload ({len(data)} bytes)")
            os.replace(tmp, out)
            print(f"OK: {out} ({len(data)} bytes)")
            return 0
        except Exception as exc:  # try next mirror
            errors.append(f"{url}: {exc}")
            print(f"FAIL {url}: {exc}", file=sys.stderr)
            try:
                tmp.unlink()
            except OSError:
                pass
    print("all mirrors failed:\n  " + "\n  ".join(errors), file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
