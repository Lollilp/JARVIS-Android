import concurrent.futures
from pathlib import Path
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import unittest

from gateway import Ledger, RESERVE_MICROS
from render_start import prepare_ledger


class RenderLedgerTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.disk = self.root / "disk"
        self.disk.mkdir()
        self.mounted = f"420 67 8:1 / {self.disk} rw - ext4 /dev/example rw"

    def prepare(self, mode="initial-mock", upstream="mock", paid="disabled", mountinfo=None):
        return prepare_ledger(self.disk, mode, upstream, paid,
                              self.mounted if mountinfo is None else mountinfo)

    def reserve_after_code_swap(self, revision, db, cap):
        # A new executable process and a separate code directory model a redeploy.
        # This exercises SQLite only and cannot send any request to a provider.
        source = self.root / revision
        source.mkdir(exist_ok=True)
        shutil.copyfile(Path(__file__).with_name("gateway.py"), source / "gateway.py")
        program = """
import sys
from gateway import Failure, Ledger
try:
    print(Ledger(sys.argv[1], cap=int(sys.argv[2])).reserve(True, now=1234))
except Failure as exc:
    print(f"HTTP {exc.status}")
"""
        return subprocess.check_output(
            [sys.executable, "-B", "-c", program, str(db), str(cap)],
            cwd=source, text=True, timeout=8,
        ).strip()

    def test_same_used_budget_after_process_restart_and_second_release(self):
        path = self.prepare()
        cap = RESERVE_MICROS * 2
        self.assertEqual(self.reserve_after_code_swap("revision-a", path, cap), str(RESERVE_MICROS))
        self.assertEqual(self.reserve_after_code_swap("revision-a", self.prepare("no"), cap), str(cap))
        self.assertEqual(self.reserve_after_code_swap("revision-b", self.prepare("no"), cap), "HTTP 402")

    def test_independent_processes_cannot_spend_same_remaining_amount(self):
        path = self.prepare()
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(lambda version: self.reserve_after_code_swap(version, path, RESERVE_MICROS),
                                    ("revision-a", "revision-b")))
        self.assertCountEqual(results, [str(RESERVE_MICROS), "HTTP 402"])

    def test_provision_is_mock_only_and_mount_is_required(self):
        for mode, upstream, paid, mounts in (
            ("initial-mock", "openai", "approved", self.mounted),
            ("initial-mock", "mock", "approved", self.mounted),
            ("initial-mock", "mock", "disabled", ""),
            ("no", "mock", "disabled", self.mounted),
        ):
            with self.assertRaises(SystemExit):
                self.prepare(mode, upstream, paid, mounts)
        self.assertFalse(list(self.disk.iterdir()))

    def test_lost_or_replaced_database_cannot_be_bootstrapped_again(self):
        path = self.prepare()
        path.unlink()
        for mode in ("initial-mock", "no"):
            with self.assertRaises(SystemExit):
                self.prepare(mode)
        self.assertFalse(path.exists())
        alternate = self.root / "replacement.sqlite3"
        Ledger.initialize(alternate)
        path.symlink_to(alternate)
        with self.assertRaises(SystemExit):
            self.prepare()

    def test_start_never_adopts_an_unmarked_volume(self):
        orphan = self.disk / "jarvis-lab.sqlite3"
        Ledger.initialize(orphan)
        with sqlite3.connect(orphan) as db:
            db.execute("UPDATE budget SET micros=10000")
        with self.assertRaises(SystemExit):
            self.prepare()
        self.assertFalse((self.disk / ".jarvis-ledger-provisioned").exists())


if __name__ == "__main__":
    unittest.main()
