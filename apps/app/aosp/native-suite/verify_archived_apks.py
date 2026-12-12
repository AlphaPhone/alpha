"""Check Launcher3 controls and presigned native APKs in a single target-files pass."""
import hashlib
from io import BytesIO
import json
from pathlib import PurePosixPath
import re
from struct import Struct, error as StructError, unpack_from
import sys
from zipfile import ZipFile
from zlib import adler32


LAUNCHER = "SYSTEM_EXT/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk"
QUICKSTEP = b"Lcom/android/launcher3/uioverrides/QuickstepLauncher;"
CANCEL = b"Landroid/os/CancellationSignal;"
CALLBACK = b"Ljava/util/function/Consumer;"
DIRECT_ACTIONS = {
    b"onGetDirectActions": (CANCEL, CALLBACK),
    b"onPerformDirectAction": (b"Ljava/lang/String;", b"Landroid/os/Bundle;", CANCEL, CALLBACK),
}
OFFER_STRINGS = {b"ai.alphacompute.screen.v1", b"launcher", b"launcher-home-menu",
                 b"launcher-apps", b"Apps list", b"Search apps"}
MAX_LAUNCHER_BYTES = 128 << 20


def _dex_tables(data, offset, literals):
    """Read the public entry points on Quickstep itself. R8 may rename or inline its helpers."""
    magic = data[offset:offset + 8]
    if not re.fullmatch(rb"dex\n0(?:35|3[7-9]|4[01])\0", magic):
        raise ValueError("Invalid Launcher3 DEX magic")
    size, header, order = unpack_from("<III", data, offset + 32)
    end = offset + size
    container = magic == b"dex\n041\0"
    if (header != (120 if container else 112) or size < header or end > len(data)
            or order != 0x12345678 or (not container and (offset or end != len(data)))
            or (container and unpack_from("<II", data, offset + 112) != (len(data), offset))):
        raise ValueError("Invalid Launcher3 DEX header")
    if adler32(memoryview(data)[offset + 12:end]) != unpack_from("<I", data, offset + 8)[0]:
        raise ValueError("Invalid Launcher3 DEX checksum")

    def table(pos, pattern, limit=65536):
        count, start = unpack_from("<II", data, offset + pos)
        row = Struct(pattern)
        stop = start + count * row.size
        if count > limit or stop > end or (count and (start < offset + header or start % 4)):
            raise ValueError("Invalid Launcher3 DEX table")
        return list(row.iter_unpack(memoryview(data)[start:stop]))

    def short_string(pos):
        length = data[pos]
        if length >= 128 or data[pos + 1 + length] != 0:
            return None
        return data[pos + 1:pos + 1 + length]

    strings = [short_string(pos) for pos, in table(56, "<I", 500_000)]
    literals.update(OFFER_STRINGS.intersection(strings))
    types = [strings[index] for index, in table(64, "<I")]
    definitions = [(owner, body) for owner, body in table(96, "<I20xI4x") if types[owner] == QUICKSTEP]
    if not definitions:
        return end, 0
    if len(definitions) != 1 or not definitions[0][1]:
        raise ValueError("Missing or duplicate QuickstepLauncher class data")
    owner, cursor = definitions[0]
    methods = table(88, "<HHI")
    prototypes = table(72, "<III")

    def uleb():
        nonlocal cursor
        value = 0
        for shift in range(0, 35, 7):
            byte = data[cursor]
            cursor += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value
        raise ValueError("Invalid Launcher3 DEX integer")

    static, fields, direct, virtual = uleb(), uleb(), uleb(), uleb()
    if static + fields > 65536 or direct + virtual > len(methods):
        raise ValueError("Invalid QuickstepLauncher class layout")
    for _ in range((static + fields) * 2 + direct * 3):
        uleb()
    found = set()
    index = 0
    for _ in range(virtual):
        index += uleb()
        flags, code = uleb(), uleb()
        declaring, proto, name_id = methods[index]
        name = strings[name_id]
        if name not in DIRECT_ACTIONS:
            continue
        _, result, args = prototypes[proto]
        count, = unpack_from("<I", data, args)
        if types[result] != b"V" or count != len(DIRECT_ACTIONS[name]):
            continue
        parameters = tuple(types[item] for item in unpack_from(f"<{count}H", data, args + 4))
        if parameters != DIRECT_ACTIONS[name]:
            continue
        units, = unpack_from("<I", data, code + 12)
        if (declaring != owner or name in found or not flags & 1 or flags & 0x50E
                or code < offset + header or code % 4 or units < 2 or code + 16 + 2 * units > len(data)):
            raise ValueError("Invalid Launcher3 direct-action implementation")
        found.add(name)
    if found != DIRECT_ACTIONS.keys():
        raise ValueError("Launcher3 lacks public direct-action callbacks")
    return end, 1


def verify_launcher(apk):
    """Accept only installed DEX files, including multidex and DEX 041 containers."""
    literals = set()
    definitions = 0
    with ZipFile(apk) as launcher:
        files = [entry for entry in launcher.infolist() if re.fullmatch(r"classes[0-9]*\.dex", entry.filename)]
        names = {"classes.dex", *(f"classes{i}.dex" for i in range(2, len(files) + 1))}
        if (len(files) != len(names) or names != {entry.filename for entry in files}
                or sum(entry.file_size for entry in files) > MAX_LAUNCHER_BYTES):
            raise ValueError("Missing, oversized or ambiguous Launcher3 DEX")
        for entry in files:
            data = launcher.read(entry)
            offset = 0
            if not data:
                raise ValueError("Empty Launcher3 DEX")
            while offset < len(data):
                try:
                    offset, count = _dex_tables(data, offset, literals)
                except (IndexError, StructError) as error:
                    raise ValueError(f"Malformed Launcher3 {entry.filename}") from error
                definitions += count
    if definitions != 1 or literals != OFFER_STRINGS:
        raise ValueError("Missing or ambiguous Launcher3 foreground controls")


def verify(archive, expected):
    """Require one copy in the assigned partition for every approved module."""
    by_name = {PurePosixPath(path).name: path for path in expected}
    if not expected or len(by_name) != len(expected) or PurePosixPath(LAUNCHER).name in by_name:
        raise ValueError("Empty or ambiguous Pixel suite")
    by_name[PurePosixPath(LAUNCHER).name] = LAUNCHER
    seen = set()
    with ZipFile(archive) as target:
        for member in target.infolist():
            path = member.filename
            wanted = by_name.get(PurePosixPath(path).name)
            if wanted is None:
                continue
            if path != wanted or path in seen:
                raise ValueError(f"Duplicate or misplaced suite APK {path}")
            with target.open(member) as apk:
                if path == LAUNCHER:
                    if member.file_size > MAX_LAUNCHER_BYTES:
                        raise ValueError("Oversized Launcher3 APK")
                    verify_launcher(BytesIO(apk.read()))
                else:
                    digest = hashlib.sha256()
                    for chunk in iter(lambda: apk.read(1024 * 1024), b""):
                        digest.update(chunk)
                    if digest.hexdigest() != expected[path]:
                        raise ValueError(f"Suite APK digest mismatch for {path}")
            seen.add(path)
    missing = set(by_name.values()) - seen
    if missing:
        raise ValueError(f"Missing suite APKs {sorted(missing)}")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--launcher-only":
        verify_launcher(sys.argv[2])
    else:
        verify(sys.argv[1], json.load(sys.stdin))
