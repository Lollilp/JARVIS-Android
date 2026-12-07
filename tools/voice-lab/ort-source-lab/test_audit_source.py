"""Offline tests for the bounded source preflight."""
from pathlib import Path
import sys
import tempfile
import unittest

import audit_source


class SourceAudit(unittest.TestCase):
    def test_exact_archive_inventory(self):
        result = audit_source.audit(ARTIFACTS)
        self.assertEqual(result["header_api"], 27)
        self.assertEqual(result["source_sha256"], audit_source.SOURCE_SHA)
        self.assertEqual(set(result["mpl_source_headers"]), audit_source.MPL_HEADERS)
        self.assertEqual(result["declarations"]["eigen"]["declared_sha1"], "05b19b49e6fbb91246be711d801160528c135e34")
        self.assertGreater(result["archive_contents"]["regular_bytes"], 300_000_000)

    def test_altered_source_rejected_before_unpacking(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            (directory / audit_source.DSC_NAME).symlink_to(ARTIFACTS / audit_source.DSC_NAME)
            (directory / audit_source.SOURCE_NAME).write_bytes(b"invalid source")
            with self.assertRaisesRegex(ValueError, "orig.tar.xz"):
                audit_source.audit(directory)


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: test_audit_source.py DIRECTORY_WITH_DEBIAN_ARTIFACTS")
    ARTIFACTS = Path(sys.argv[1]).resolve()
    unittest.main(argv=sys.argv[:1], verbosity=2)
