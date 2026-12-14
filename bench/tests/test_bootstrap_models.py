from __future__ import annotations

import json
import shutil
import sys
import unittest
import uuid
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts"))

import bootstrap_models as bm  # noqa: E402

TESTS_DIR = Path(__file__).resolve().parent
WORK_ROOT = TESTS_DIR / "_work"


class BootstrapModelsTest(unittest.TestCase):
    def setUp(self) -> None:
        WORK_ROOT.mkdir(parents=True, exist_ok=True)
        # Do not use tempfile.mkdtemp here: under the Windows sandbox the directory
        # it creates is not writable by the same process.
        self.root = WORK_ROOT / f"bootstrap-{uuid.uuid4().hex[:8]}"
        self.root.mkdir(parents=True, exist_ok=True)
        self.repo = self.root / "repo"
        self.source = self.root / "models"
        for asset in bm.ASSETS:
            path = self.source / asset.source_rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b"x" * 16)

    def tearDown(self) -> None:
        shutil.rmtree(self.root, ignore_errors=True)

    def _copy(self, *extra: str) -> int:
        return bm.main(
            [
                "--repo", str(self.repo),
                "--from-dir", str(self.source),
                "--allow-small",
                "--manifest", str(self.repo / "assets_manifest.json"),
                *extra,
            ]
        )

    def test_copy_and_manifest(self) -> None:
        self.assertEqual(self._copy(), 0)
        for asset in bm.ASSETS:
            target = self.repo / asset.target
            self.assertTrue(target.exists(), asset.target)
            self.assertEqual(target.read_bytes(), b"x" * 16)

        manifest = json.loads((self.repo / "assets_manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(len(manifest["assets"]), len(bm.ASSETS))
        for entry in manifest["assets"]:
            self.assertEqual(len(entry["sha256"]), 64)
            self.assertEqual(entry["size"], 16)

    def test_check_mode_detects_missing(self) -> None:
        self.assertEqual(self._copy(), 0)
        self.assertEqual(bm.main(["--repo", str(self.repo), "--check", "--allow-small"]), 0)

        (self.repo / bm.ASSETS[0].target).unlink()
        self.assertEqual(bm.main(["--repo", str(self.repo), "--check", "--allow-small"]), 1)

    def test_conflict_requires_force(self) -> None:
        self.assertEqual(self._copy(), 0)
        target = self.repo / bm.ASSETS[0].target
        target.write_bytes(b"y" * 16)

        self.assertEqual(self._copy(), 1)
        self.assertEqual(target.read_bytes(), b"y" * 16)

        self.assertEqual(self._copy("--force"), 0)
        self.assertEqual(target.read_bytes(), b"x" * 16)

    def test_missing_sources_fail(self) -> None:
        empty = self.root / "empty"
        empty.mkdir()
        code = bm.main(
            [
                "--repo", str(self.repo),
                "--from-dir", str(empty),
                "--allow-small",
            ]
        )
        self.assertEqual(code, 1)

    def test_dry_run_writes_nothing(self) -> None:
        code = bm.main(
            [
                "--repo", str(self.repo),
                "--from-dir", str(self.source),
                "--allow-small",
                "--dry-run",
            ]
        )
        self.assertEqual(code, 0)
        self.assertFalse((self.repo / bm.ASSETS[0].target).exists())


if __name__ == "__main__":
    unittest.main()
