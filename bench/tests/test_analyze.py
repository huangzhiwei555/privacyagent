from __future__ import annotations

import sys
import unittest
from pathlib import Path

BENCH = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BENCH))

import analyze  # noqa: E402

FIXTURE = Path(__file__).resolve().parent / "fixtures" / "timing"


class AnalyzeTest(unittest.TestCase):
    def test_parse_pipeline(self) -> None:
        steps = analyze.load_steps(FIXTURE)
        pipeline = analyze.parse_pipeline(steps[0]["readableLog"])
        self.assertEqual(len(pipeline), 6)
        self.assertEqual(pipeline[1]["stage"], "OCR识别界面文本")
        self.assertEqual(pipeline[1]["elapsed_ms"], 600)

    def test_percentile(self) -> None:
        self.assertEqual(analyze.percentile([10, 20, 30], 50), 20)
        self.assertEqual(analyze.percentile([10, 20, 30], 95), 30)
        self.assertIsNone(analyze.percentile([], 95))

    def test_analyze_session_timing_and_failures(self) -> None:
        result = analyze.analyze_session(FIXTURE)
        self.assertEqual(result["steps"], 2)
        self.assertEqual(result["parsed_steps"], 2)
        self.assertEqual(result["failures"], {"ok": 1, "cloud_error": 1})

        stages = {item["label"]: item for item in result["stages"]}
        self.assertEqual(stages["model"]["mean_ms"], 1900.0)
        self.assertEqual(stages["ocr"]["mean_ms"], 650.0)
        self.assertEqual(stages["model"]["p50_ms"], 1800)
        self.assertGreater(stages["model"]["share"], 0.6)
        self.assertAlmostEqual(result["total_mean_ms"], 3015.0)

    def test_classify(self) -> None:
        self.assertEqual(analyze.classify({"action": "tap",
                                           "actionExecutionResult": "success"}), "ok")
        self.assertEqual(analyze.classify({"action": "cloud_error"}), "cloud_error")
        self.assertEqual(
            analyze.classify({"action": "input", "actionExecutionResult": "privacy_gate_blocked"}),
            "inbound_blocked",
        )
        self.assertEqual(
            analyze.classify({"action": "privacy_outbound_blocked"}), "outbound_blocked"
        )


if __name__ == "__main__":
    unittest.main()
