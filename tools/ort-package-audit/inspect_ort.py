#!/usr/bin/env python3
"""Report ARM64 ELF metadata for the repository, Gradle outputs and APK."""

import argparse
import hashlib
import json
import os
import re
import struct
import subprocess
import zipfile
from pathlib import Path


APK_ENTRY = "lib/arm64-v8a/libonnxruntime.so"
ELF_HEADER = struct.Struct("<16sHHIQQQIHHHHHH")
PROGRAM_HEADER = struct.Struct("<IIQQQQQQ")
SECTION_HEADER = struct.Struct("<IIQQQQIIQQ")
SECTION_TABLE_FIELDS = {"e_shoff": (40, 48), "e_shnum": (60, 62), "e_shstrndx": (62, 64)}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def region(data, offset, length):
    if offset > len(data) or length > len(data) - offset:
        raise ValueError("ELF range extends past end of file")
    return memoryview(data)[offset:offset + length]


def headers(data, offset, count, entry_size, layout):
    if count and entry_size != layout.size:
        raise ValueError("Unexpected ELF table entry size")
    return list(layout.iter_unpack(region(data, offset, count * entry_size)))


def elf_layout(data):
    (identity, elf_type, machine, _, _, phoff, shoff, flags, ehsize, phsize,
     phnum, shsize, shnum, shstrndx) = ELF_HEADER.unpack_from(data)
    if identity[:7] != b"\x7fELF\x02\x01\x01" or elf_type != 3 or machine != 183:
        raise ValueError("Expected an ELF64 little-endian AArch64 shared object")
    if ehsize != ELF_HEADER.size or not phnum or (shoff and not shnum):
        raise ValueError("Unsupported ELF header layout")
    program = []
    for kind, perms, offset, vaddr, paddr, filesz, memsz, align in headers(
        data, phoff, phnum, phsize, PROGRAM_HEADER
    ):
        payload = region(data, offset, filesz)
        record = dict(type=kind, flags=perms, offset=offset, vaddr=vaddr, paddr=paddr,
                      filesz=filesz, memsz=memsz, align=align)
        if kind == 1:  # PT_LOAD
            if filesz > memsz:
                raise ValueError("PT_LOAD file size exceeds memory size")
            record["sha256"] = digest(payload)
            # Also report a diagnostic hash masking only ELF section table pointers.
            # This hash never substitutes for the whole-file SHA-256.
            adjusted = hashlib.sha256()
            previous = offset
            for start, end in SECTION_TABLE_FIELDS.values():
                start, end = max(start, offset), min(end, offset + filesz)
                if start < end:
                    adjusted.update(region(data, previous, start - previous))
                    adjusted.update(bytes(end - start))
                    previous = end
            adjusted.update(region(data, previous, offset + filesz - previous))
            record["sha256_masking_section_table_fields"] = adjusted.hexdigest()
        program.append(record)

    sections = {}
    section_headers = headers(data, shoff, shnum, shsize, SECTION_HEADER)
    if section_headers:
        strings_at, strings_len = section_headers[shstrndx][4:6]
        names = bytes(region(data, strings_at, strings_len))
        for name_at, kind, section_flags, addr, offset, size, *_ in section_headers:
            end = names.find(b"\0", name_at)
            if end == -1:
                raise ValueError("Invalid ELF section name")
            name = names[name_at:end].decode("ascii")
            checksum = None if kind == 8 else digest(region(data, offset, size))  # SHT_NOBITS
            sections.setdefault(name, []).append(dict(
                type=kind, flags=section_flags, vaddr=addr, offset=offset, size=size,
                sha256=checksum,
            ))
    return {
        "elf": "ELF64/LE/AArch64/ET_DYN",
        "elf_flags": flags,
        "program_headers": program,
        "sections": sections,
        "section_table": {
            name: int.from_bytes(data[start:end], "little")
            for name, (start, end) in SECTION_TABLE_FIELDS.items()
        },
        "debug_sections": sorted(name for name in sections if name.startswith((
            ".debug", ".zdebug", ".gnu.debug", ".stab"
        ))),
    }


def apk_elf(path):
    with zipfile.ZipFile(path) as archive:
        entries = [info for info in archive.infolist() if info.filename == APK_ENTRY]
        if len(entries) != 1:
            raise ValueError(f"Expected one APK entry at {APK_ENTRY}")
        return archive.read(entries[0])


def readelf(data, *options):
    # Linux memfd lets readelf inspect even the APK entry without writing an ELF to disk.
    with os.fdopen(os.memfd_create("ort-elf"), "wb") as stream:
        stream.write(data)
        stream.flush()
        return subprocess.run(
            ["readelf", "-W", *options, f"/proc/self/fd/{stream.fileno()}"],
            pass_fds=(stream.fileno(),),
            capture_output=True,
            check=True,
            text=True,
            env=dict(os.environ, LC_ALL="C"),
        ).stdout


def inspect(data):
    report = elf_layout(data)
    dynamic = readelf(data, "-d")
    symbols = readelf(data, "--dyn-syms")
    report.update(
        bytes=len(data),
        sha256=digest(data),
        needed=re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", dynamic),
        soname=re.findall(r"\(SONAME\).*?\[([^\]]+)\]", dynamic),
        build_ids=re.findall(r"Build ID: ([\da-f]+)", readelf(data, "-n")),
        dynamic_symbols=len(re.findall(r"^\s*\d+:", symbols, re.M)),
        dynamic_report_sha256=digest(dynamic.encode("ascii")),
        dynamic_symbols_report_sha256=digest(symbols.encode("ascii")),
        relocations_report_sha256=digest(readelf(data, "-r").encode("ascii")),
    )
    return report


def compare(source, candidate):
    layouts = ("type", "flags", "offset", "vaddr", "paddr", "filesz", "memsz", "align")
    before = source["program_headers"]
    after = candidate["program_headers"]
    same_layout = [[header[field] for field in layouts] for header in before] == [
        [header[field] for field in layouts] for header in after
    ]
    segments = [(a, b) for a, b in zip(before, after) if a["type"] == 1] if same_layout else []
    raw_differences = [a["offset"] for a, b in segments if a["sha256"] != b["sha256"]]
    masked_differences = [
        a["offset"] for a, b in segments
        if a["sha256_masking_section_table_fields"] != b["sha256_masking_section_table_fields"]
    ]
    before_sections, after_sections = source["sections"], candidate["sections"]
    fields = (
        "dynamic_report_sha256", "dynamic_symbols_report_sha256",
        "relocations_report_sha256", "needed", "soname", "build_ids", "section_table",
    )
    return {
        "whole_file_sha256_equal": source["sha256"] == candidate["sha256"],
        "program_header_layout_equal": same_layout,
        "raw_pt_load_differences_at": raw_differences if same_layout else None,
        "masked_pt_load_differences_at": masked_differences if same_layout else None,
        "removed_sections": sorted(before_sections.keys() - after_sections.keys()),
        "added_sections": sorted(after_sections.keys() - before_sections.keys()),
        "modified_sections": sorted(
            name for name in before_sections.keys() & after_sections.keys()
            if before_sections[name] != after_sections[name]
        ),
        "changed_metadata": [field for field in fields if source[field] != candidate[field]],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--merged", type=Path)
    parser.add_argument("--stripped", type=Path)
    parser.add_argument("--apk", type=Path)
    args = parser.parse_args()
    try:
        source = inspect(args.source.read_bytes())
        report = {"source": source}
        for role, path in (("merged", args.merged), ("stripped", args.stripped), ("apk", args.apk)):
            if path is None:
                continue
            candidate = inspect(apk_elf(path) if role == "apk" else path.read_bytes())
            report[role] = {"elf": candidate, "compared_to_source": compare(source, candidate)}
    except (ValueError, IndexError, struct.error, OSError, zipfile.BadZipFile,
            subprocess.CalledProcessError) as error:
        parser.exit(2, f"Could not inspect ORT: {error}\n")
    print(json.dumps(report, indent=2, sort_keys=True))


if __name__ == "__main__":
    main()
