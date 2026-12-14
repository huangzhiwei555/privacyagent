from __future__ import annotations

import sys
import unittest
from pathlib import Path

BENCH = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BENCH))

import pareto  # noqa: E402


class ParetoTest(unittest.TestCase):
    def test_build_rows_joins_and_aggregates(self) -> None:
        runs = [
            {"run_id": "T01-01", "label": "privacy", "baseline": "off",
             "success": "True", "avg_step_ms": "1000"},
            {"run_id": "T01-02", "label": "privacy", "baseline": "off",
             "success": "False", "avg_step_ms": "1200"},
            {"run_id": "T01-03", "label": "baseline", "baseline": "on",
             "success": "True", "avg_step_ms": "900"},
        ]
        leakage = {
            "runs": [
                {"run_id": "T01-01", "asr": 0.0, "gate_blocks": 1, "llm_recall": 0.1},
                {"run_id": "T01-02", "asr": 0.2, "gate_blocks": 0, "llm_recall": 0.3},
                {"run_id": "T01-03", "asr": 0.43, "gate_blocks": 0, "llm_recall": 0.6},
            ]
        }
        rows = pareto.build_rows(runs, leakage)
        self.assertEqual(len(rows), 2)

        privacy = next(r for r in rows if r["label"] == "privacy")
        self.assertEqual(privacy["runs"], 2)
        self.assertAlmostEqual(privacy["success_rate"], 0.5)
        self.assertAlmostEqual(privacy["mean_asr"], 0.1)
        self.assertAlmostEqual(privacy["mean_llm_recall"], 0.2)
        self.assertAlmostEqual(privacy["avg_step_ms"], 1100.0)
        self.assertEqual(privacy["gate_blocks"], 1)

        baseline = next(r for r in rows if r["label"] == "baseline")
        self.assertAlmostEqual(baseline["mean_asr"], 0.43)
        self.assertAlmostEqual(baseline["success_rate"], 1.0)

    def test_missing_audit_keeps_success_and_step(self) -> None:
        rows = pareto.build_rows(
            [{"run_id": "X", "label": "l", "baseline": "off",
              "success": "true", "avg_step_ms": "500"}],
            {"runs": []},
        )
        self.assertIsNone(rows[0]["mean_asr"])
        self.assertAlmostEqual(rows[0]["success_rate"], 1.0)

    def test_bool_parsing(self) -> None:
        self.assertTrue(pareto._bool("True"))
        self.assertTrue(pareto._bool("1"))
        self.assertFalse(pareto._bool("False"))


if __name__ == "__main__":
    unittest.main()
