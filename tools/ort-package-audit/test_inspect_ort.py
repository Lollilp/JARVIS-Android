import io
import unittest
import warnings
import zipfile

from inspect_ort import APK_ENTRY, ELF_HEADER, PROGRAM_HEADER, SECTION_HEADER, apk_elf, compare, inspect


def fixture(table_at=352, code_byte=0x42, code_flags=5):
    elf = bytearray(table_at + 3 * SECTION_HEADER.size)
    ELF_HEADER.pack_into(
        elf, 0, b"\x7fELF\x02\x01\x01", 3, 183, 1, 0, 64, table_at, 0, 64, 56, 2, 64, 3, 1,
    )
    PROGRAM_HEADER.pack_into(elf, 64, 1, 4, 0, 0, 0, 176, 176, 16)
    PROGRAM_HEADER.pack_into(elf, 120, 1, code_flags, 256, 256, 256, 16, 16, 16)
    elf[256] = code_byte
    names = b"\0.shstrtab\0.debug_info\0"
    elf[288:288 + len(names)] = names
    SECTION_HEADER.pack_into(
        elf, table_at + 64, 1, 3, 0, 0, 288, len(names), 0, 0, 1, 0,
    )
    SECTION_HEADER.pack_into(
        elf, table_at + 128, 11, 1, 0, 0, 320, 4, 0, 0, 1, 0,
    )
    return bytes(elf)


class ElfAuditTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = inspect(fixture())

    def test_moving_section_table_changes_raw_hash(self):
        candidate = inspect(fixture(table_at=368))
        result = compare(self.source, candidate)
        self.assertEqual(self.source["debug_sections"], [".debug_info"])
        self.assertFalse(result["whole_file_sha256_equal"])
        self.assertTrue(result["program_header_layout_equal"])
        self.assertEqual(result["raw_pt_load_differences_at"], [0])
        self.assertEqual(result["masked_pt_load_differences_at"], [])
        self.assertEqual(result["changed_metadata"], ["section_table"])

    def test_detects_changed_code_byte(self):
        result = compare(self.source, inspect(fixture(code_byte=0x43)))
        self.assertEqual(result["raw_pt_load_differences_at"], [256])
        self.assertEqual(result["masked_pt_load_differences_at"], [256])

    def test_detects_changed_segment_flags(self):
        result = compare(self.source, inspect(fixture(code_flags=6)))
        self.assertFalse(result["program_header_layout_equal"])
        self.assertIsNone(result["raw_pt_load_differences_at"])

    def test_reports_exact_equality(self):
        result = compare(self.source, inspect(fixture()))
        self.assertTrue(result["whole_file_sha256_equal"])
        self.assertEqual(result["raw_pt_load_differences_at"], [])

    def test_rejects_truncated_elf(self):
        with self.assertRaisesRegex(ValueError, "range extends past end"):
            inspect(fixture()[:-1])

    def test_extracts_only_expected_apk_entry(self):
        payload = fixture()
        apk = io.BytesIO()
        with zipfile.ZipFile(apk, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            archive.writestr(APK_ENTRY, payload)
            archive.writestr("assets/libonnxruntime.so", b"unrelated data")
        self.assertEqual(apk_elf(apk), payload)

    def test_rejects_absent_or_duplicate_apk_entry(self):
        for count in (0, 2):
            with self.subTest(count=count):
                apk = io.BytesIO()
                with zipfile.ZipFile(apk, "w") as archive, warnings.catch_warnings():
                    warnings.filterwarnings("ignore", message="Duplicate name:", category=UserWarning)
                    for _ in range(count):
                        archive.writestr(APK_ENTRY, fixture())
                with self.assertRaisesRegex(ValueError, "Expected one APK entry"):
                    apk_elf(apk)
