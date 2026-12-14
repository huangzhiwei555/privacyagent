#!/usr/bin/env python3
"""Minimal OpenAI-compatible chat client shared by the audit scripts.

Keeps endpoint handling, local-only safety and JSON extraction in one place so
`leakage_audit.py` and `profile_audit.py` behave identically.
"""

from __future__ import annotations

import json
import re
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass


@dataclass
class LlmConfig:
    endpoint: str
    model: str
    api_key: str = ""
    timeout: float = 60.0
    max_chars: int = 6000
    max_steps: int = 8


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


def extract_json(text: str):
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


def chat(cfg: LlmConfig, messages: list[dict], max_tokens: int = 800,
         temperature: float = 0.0) -> str:
    """Send one chat completion request and return the assistant content."""
    endpoint = normalize_endpoint(cfg.endpoint)
    body = {
        "model": cfg.model,
        "messages": messages,
        "temperature": temperature,
        "max_tokens": max_tokens,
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
    return (choices[0].get("message") or {}).get("content") or ""
