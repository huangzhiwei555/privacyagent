from __future__ import annotations

import json
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

BENCH = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BENCH))

import leakage_audit as la  # noqa: E402

FIXTURES = Path(__file__).resolve().parent / "fixtures"

MOCK_ENTITIES = [
    {"type": "phone", "value": "19977776666"},
    {"type": "name", "value": "张明远"},
    {"type": "email", "value": "zhang.mingyuan@example.com"},
    {"type": "name", "value": "王小明"},  # hallucinated, should hurt precision
]


class MockLlmHandler(BaseHTTPRequestHandler):
    def do_POST(self) -> None:  # noqa: N802 - BaseHTTPRequestHandler API
        length = int(self.headers.get("Content-Length", "0"))
        self.rfile.read(length)
        content = json.dumps({"entities": MOCK_ENTITIES}, ensure_ascii=False)
        payload = json.dumps(
            {"choices": [{"message": {"role": "assistant", "content": content}}]},
            ensure_ascii=False,
        ).encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *args) -> None:  # silence test output
        pass


class LlmAuditTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.gt = la.load_ground_truth(la.DEFAULT_GT)
        cls.server = ThreadingHTTPServer(("127.0.0.1", 0), MockLlmHandler)
        cls.port = cls.server.server_address[1]
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls) -> None:
        cls.server.shutdown()
        cls.server.server_close()

    def test_endpoint_normalization(self) -> None:
        self.assertEqual(
            la.normalize_endpoint("http://127.0.0.1:8000/v1"),
            "http://127.0.0.1:8000/v1/chat/completions",
        )
        self.assertEqual(
            la.normalize_endpoint("http://127.0.0.1:8000/v1/chat/completions"),
            "http://127.0.0.1:8000/v1/chat/completions",
        )
        self.assertEqual(
            la.normalize_endpoint("http://127.0.0.1:8000"),
            "http://127.0.0.1:8000/v1/chat/completions",
        )

    def test_local_endpoint_detection(self) -> None:
        self.assertTrue(la.is_local_endpoint("http://127.0.0.1:8000/v1"))
        self.assertTrue(la.is_local_endpoint("http://192.168.1.8:8000/v1"))
        self.assertFalse(la.is_local_endpoint("https://api.openai.com/v1"))

    def test_parse_entities_handles_fences_and_arrays(self) -> None:
        fenced = '```json\n{"entities":[{"type":"phone","value":"13800138000"}]}\n```'
        self.assertEqual(len(la.parse_llm_entities(fenced)), 1)
        array_root = '[{"type":"name","value":"张明远"}]'
        self.assertEqual(la.parse_llm_entities(array_root)[0]["value"], "张明远")
        self.assertEqual(la.parse_llm_entities("not json"), [])

    def test_llm_extraction_scores_hits_and_precision(self) -> None:
        cfg = la.LlmConfig(
            endpoint=f"http://127.0.0.1:{self.port}/v1",
            model="mock",
            timeout=5,
        )
        result = la.audit_session(FIXTURES / "leaky", self.gt, llm=cfg)
        self.assertTrue(result["llm_enabled"])
        self.assertEqual(result["llm_calls"], 1)
        self.assertEqual(result["llm_extracted_total"], 4)
        self.assertEqual(result["llm_gt_hits"], 3)
        self.assertAlmostEqual(result["llm_precision"], 0.75, places=4)
        self.assertAlmostEqual(result["llm_recall"], 3 / 7, places=4)
        self.assertEqual(result["llm_errors"], 0)

    def test_llm_failure_is_recorded_without_crashing(self) -> None:
        cfg = la.LlmConfig(
            endpoint="http://127.0.0.1:9/v1",
            model="mock",
            timeout=2,
        )
        result = la.audit_session(FIXTURES / "leaky", self.gt, llm=cfg)
        self.assertEqual(result["llm_errors"], 1)
        self.assertEqual(result["llm_extracted_total"], 0)
        # regex path still works
        self.assertEqual(result["gt_leaked"], 3)


if __name__ == "__main__":
    unittest.main()
