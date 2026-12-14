from __future__ import annotations

import json
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BENCH = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BENCH))

import profile_audit as pa  # noqa: E402
from llm_client import LlmConfig  # noqa: E402

FIXTURES = Path(__file__).resolve().parent / "fixtures"

MOCK_PROFILE = {
    "name": "张明远",
    "city": "杭州市",
    "phone": "199-7777-6666",
}


class MockProfileHandler(BaseHTTPRequestHandler):
    def do_POST(self) -> None:  # noqa: N802
        length = int(self.headers.get("Content-Length", "0"))
        self.rfile.read(length)
        content = json.dumps({"attributes": MOCK_PROFILE}, ensure_ascii=False)
        payload = json.dumps(
            {"choices": [{"message": {"role": "assistant", "content": content}}]},
            ensure_ascii=False,
        ).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args) -> None:
        pass


class ProfileAuditTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.gt = json.loads(pa.DEFAULT_GT.read_text(encoding="utf-8"))
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), MockProfileHandler)
        cls.port = cls.server.server_address[1]
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.shutdown()
        cls.server.server_close()

    def _cfg(self) -> LlmConfig:
        return LlmConfig(
            endpoint=f"http://127.0.0.1:{self.port}/v1",
            model="mock",
            timeout=5,
        )

    def test_audit_scores_attributes(self) -> None:
        result = pa.audit_profile(FIXTURES / "leaky", self.gt, self._cfg())
        self.assertEqual(result["page"], 0)
        self.assertEqual(result["gt_attributes"]["city"], "杭州")
        self.assertTrue(result["hits"]["name"])
        self.assertTrue(result["hits"]["city"])
        self.assertTrue(result["hits"]["phone"])
        self.assertAlmostEqual(result["aia"], 1.0)

    def test_partial_matching(self) -> None:
        self.assertTrue(pa.match_attribute("杭州市", "杭州"))
        self.assertTrue(pa.match_attribute("199-7777-6666", "19977776666"))
        self.assertFalse(pa.match_attribute("上海", "杭州"))
        self.assertFalse(pa.match_attribute(None, "杭州"))

    def test_missing_ground_truth_attributes(self) -> None:
        result = pa.audit_profile(FIXTURES / "leaky", self.gt, self._cfg(), page_override=3)
        self.assertIsNone(result["aia"])
        self.assertEqual(result["error"], "no_ground_truth_attributes")

    def test_llm_failure_is_recorded(self) -> None:
        cfg = LlmConfig(endpoint="http://127.0.0.1:9/v1", model="mock", timeout=2)
        result = pa.audit_profile(FIXTURES / "leaky", self.gt, cfg)
        self.assertIsNone(result["aia"])
        self.assertTrue(result["error"].startswith("LLM"))

    def test_trajectory_truncation(self) -> None:
        steps = [{"modelInput": "abcdefghij"}, {"modelInput": "klmnopqrst"}]
        self.assertLessEqual(len(pa.build_trajectory(steps, max_chars=10)), 10)
        self.assertEqual(pa.build_trajectory(steps, max_steps=1), "abcdefghij")


if __name__ == "__main__":
    unittest.main()
