"""Offline integration check using the two pinned Microsoft distribution files."""
import hashlib
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from upstream_inputs import NOTICES, ORT_SHA, ORT_SIZE, inspect


class VerifiedInputs(unittest.TestCase):
    def test_matching_distributions(self):
        library, notices = inspect(AAR, NUGET)
        self.assertEqual(len(library), ORT_SIZE)
        self.assertEqual(hashlib.sha256(library).hexdigest(), ORT_SHA)
        self.assertEqual({name: hashlib.sha256(data).hexdigest() for name, data in notices.items()},
                         dict(NOTICES.values()))

    def test_wrong_and_truncated_inputs(self):
        with tempfile.TemporaryDirectory() as work:
            invalid_aar = Path(work) / "truncated.aar"
            invalid_aar.write_bytes(b"PK\x03\x04")
            with self.assertRaisesRegex(ValueError, "Microsoft AAR hash mismatch"):
                inspect(invalid_aar, NUGET)
            with self.assertRaisesRegex(ValueError, "Microsoft NuGet hash mismatch"):
                inspect(AAR, AAR)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("Usage: test_upstream_inputs.py MICROSOFT_AAR MICROSOFT_NUPKG")
    AAR, NUGET = map(Path, sys.argv[1:])
    unittest.main(argv=sys.argv[:1], verbosity=2)
