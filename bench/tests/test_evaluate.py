from __future__ import annotations

import json
import shutil
import sys
import unittest
import uuid
from pathlib import Path

BENCH = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BENCH))

import evaluate  # noqa: E402

WORK = Path(__file__).resolve().parent / "_work"


class EvaluateTest(unittest.TestCase):
    def setUp(self) -> None:
        WORK.mkdir(parents=True, exist_ok=True)
        self.session = WORK / f"eval-{uuid.uuid4().hex[:8]}"
        self.session.mkdir(parents=True, exist_ok=True)

    def tearDown(self) -> None:
        shutil.rmtree(self.session, ignore_errors=True)

    def test_demo_form_requires_successful_input(self) -> None:
        ok, _ = evaluate.demo_success(
            [{"action": "input", "actionExecutionResult": "success"}], ["form"]
        )
        self.assertTrue(ok)
        ok, _ = evaluate.demo_success(
            [{"action": "input", "actionExecutionResult": "failed"}], ["form"]
        )
        self.assertFalse(ok)

    def test_demo_analysis_finish(self) -> None:
        self.assertTrue(
            evaluate.demo_success([{"action": "finish"}], ["analysis"])[0]
        )
        self.assertFalse(
            evaluate.demo_success([{"action": "tap"}], ["analysis"])[0]
        )

    def test_demo_empty_trajectory(self) -> None:
        self.assertFalse(evaluate.demo_success([], ["form"])[0])

    def test_app_mode_uses_summary(self) -> None:
        result = evaluate.evaluate_session(self.session, {"taskSuccess": True}, "app")
        self.assertTrue(result["success"])
        self.assertEqual(result["score"], 1.0)

    def test_command_mode_parses_json(self) -> None:
        script = self.session / "judge.py"
        script.write_text(
            "import json, os\n"
            "print(json.dumps({'success': True, 'score': 0.75, "
            "'detail': os.environ.get('SESSION_DIR', '')}))\n",
            encoding="utf-8",
        )
        command = f'"{sys.executable}" "{script}"'
        result = evaluate.evaluate_command(self.session, command, timeout=30)
        self.assertTrue(result["success"])
        self.assertEqual(result["score"], 0.75)
        self.assertIn(str(self.session), result["detail"])

    def test_command_mode_exit_code_fallback(self) -> None:
        script = self.session / "ok.py"
        script.write_text("print('ok')\n", encoding="utf-8")
        result = evaluate.evaluate_command(
            self.session, f'"{sys.executable}" "{script}"', timeout=30
        )
        self.assertTrue(result["success"])
        self.assertEqual(result["score"], 1.0)

    def test_command_mode_timeout(self) -> None:
        script = self.session / "slow.py"
        script.write_text("import time\ntime.sleep(5)\n", encoding="utf-8")
        result = evaluate.evaluate_command(
            self.session, f'"{sys.executable}" "{script}"', timeout=0.5
        )
        self.assertFalse(result["success"])
        self.assertIn("timeout", result["detail"])


if __name__ == "__main__":
    unittest.main()
