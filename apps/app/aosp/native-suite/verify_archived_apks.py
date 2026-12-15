"""Check Launcher3 controls and presigned native APKs in a single target-files pass."""
import hashlib
from io import BytesIO
import json
from pathlib import Path, PurePosixPath
import re
import stat
from struct import Struct, error as StructError, unpack_from
import sys
from tempfile import TemporaryFile
from zipfile import ZipFile
from zlib import adler32


LAUNCHER = "SYSTEM_EXT/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk"
PARTNER = "PRODUCT/app/AlphaPartnerCustomization/AlphaPartnerCustomization.apk"
FRAMEWORK = "PRODUCT/overlay/AlphaFrameworkOverlay.apk"
HOME = {
    PARTNER: ("ai.alphacompute.alpha.launcher3.partner", "com.android.launcher3.action.PARTNER_CUSTOMIZATION"),
    "PRODUCT/overlay/AlphaLauncher3Overlay.apk": ("ai.alphacompute.alpha.overlay.launcher3", "com.android.launcher3"),
    FRAMEWORK: ("ai.alphacompute.alpha.overlay.framework", "android"),
}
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


def verify_home(path, apk):
    """Check AAPT resource chunks and their required strings in either Android string encoding."""
    with ZipFile(apk) as module:
        def resource(pattern):
            matches = [entry for entry in module.infolist() if re.fullmatch(pattern, entry.filename)]
            if (len(matches) != 1 or stat.S_ISLNK(matches[0].external_attr >> 16)
                    or not 0 < matches[0].file_size <= 16 << 20):
                raise ValueError(f"Missing or invalid Alpha Home resource {pattern} in {path}")
            return matches[0].filename, module.read(matches[0])

        def compiled(name, *required):
            _, data = resource(re.escape(name))
            kind = (2, 12) if name == "resources.arsc" else (3, 8)
            if len(data) <= kind[1] or unpack_from("<HHI", data) != (*kind, len(data)):
                raise ValueError(f"Invalid compiled Alpha Home resource {name} in {path}")
            for value in required:
                length = len(value)
                utf8 = bytes((length, length)) + value.encode("ascii") + b"\0"
                utf16 = bytes((length, 0)) + (value + "\0").encode("utf-16-le")
                if utf8 not in data and utf16 not in data:
                    raise ValueError(f"Missing Alpha Home resource {value} in {path}/{name}")

        compiled("AndroidManifest.xml", *HOME[path])
        if path == PARTNER:
            layout = "res/xml/partner_default_layout.xml"
            compiled("resources.arsc", layout, "grid_num_columns", "grid_num_rows")
            compiled(layout, "favorites", "ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider",
                     "ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider",
                     "ai.alphacompute.alphaphone.widget.AlphaMailWidgetProvider",
                     "ai.alphacompute.alphaphone.widget.AlphaClockWidgetProvider",
                     "ai.alphacompute.native.clock")
        elif path == FRAMEWORK:
            name, png = resource(r"res/drawable-nodpi(?:-v\d+)?/default_wallpaper\.png")
            compiled("resources.arsc", name)
            with (Path(__file__).resolve().parents[1] / "wallpaper/alpha-next-wallpaper.png").open("rb") as source:
                header_and_size = source.read(24)
            if not png.startswith(header_and_size) or not png.endswith(b"\0\0\0\0IEND\xaeB\x60\x82"):
                raise ValueError(f"Invalid Alpha Home wallpaper in {path}")
        else:
            compiled("resources.arsc", "Alpha Home", "derived_app_name", "hotseat_qsb_space_default",
                     "filtered_components", "com.android.documentsui/com.android.documentsui.LauncherActivity")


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


CORE = "PRODUCT/priv-app/AlphaPhone/AlphaPhone.apk"
CORE_LIBS = "PRODUCT/priv-app/AlphaPhone/lib/arm64/"
MAX_LIBRARY_BYTES = 256 << 20


def digest_stream(stream, copy=None):
    digest = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b""):
        digest.update(chunk)
        if copy is not None:
            copy.write(chunk)
    return digest.hexdigest()


def core_libraries(apk, abi):
    machine = {"arm64-v8a": 183, "x86_64": 62}[abi]
    inventory = json.loads((Path(__file__).resolve().parents[1] / "headless-runtime.json").read_bytes())
    if (not {"resident", "voiceJni", "inference", "sharedRuntime"}.issubset(inventory)
            or len(set(inventory.values())) != len(inventory)
            or not all(re.fullmatch(r"lib[A-Za-z0-9_.+-]+\.so", name) for name in inventory.values())):
        raise ValueError("Invalid Headless Core runtime inventory")
    prefix = f"lib/{abi}/"
    result = {}
    with ZipFile(apk) as core:
        for member in core.infolist():
            if not (member.filename.startswith(prefix) and member.filename.endswith(".so")):
                continue
            name = member.filename[len(prefix):]
            if (not re.fullmatch(r"lib[A-Za-z0-9_.+-]+\.so", name) or name in result
                    or member.file_size > MAX_LIBRARY_BYTES):
                raise ValueError(f"Invalid or duplicate Headless Core library {member.filename}")
            with core.open(member) as stream:
                header = stream.read(64)
                if (len(header) != 64 or header[:7] != b"\x7fELF\x02\x01\x01"
                        or unpack_from("<H", header, 18)[0] != machine):
                    raise ValueError(f"Invalid {abi} ELF in {member.filename}")
                digest = hashlib.sha256(header)
                for chunk in iter(lambda: stream.read(1024 * 1024), b""):
                    digest.update(chunk)
                result[name] = digest.hexdigest()
    for name in inventory.values():
        if name not in result:
            raise ValueError(f"Headless Core requires exactly one {prefix}{name}")
    return result


def verify_boot_animation(archive, expected):
    """Each product animation must be the staged ZIP and no higher-priority source may supersede it."""
    names = {"bootanimation.zip", "bootanimation-dark.zip"}
    wanted = {"PRODUCT/media/" + name for name in names}
    seen = set()
    with ZipFile(archive) as target:
        for entry in target.infolist():
            name = entry.filename
            if name in wanted:
                if name in seen or stat.S_ISLNK(entry.external_attr >> 16) or not 0 < entry.file_size <= 32 << 20:
                    raise ValueError(f"Duplicate or invalid boot animation: {name}")
                with target.open(entry) as stream:
                    if digest_stream(stream) != expected:
                        raise ValueError(f"Boot animation digest mismatch: {name}")
                seen.add(name)
            if re.search(r"(?:^|/)apex/com\.android\.bootanimation(?:@[^/]*)?(?:\.capex|\.apex|/etc/bootanimation\.zip)$", name):
                raise ValueError(f"Unverified boot animation APEX: {name}")
            if name.endswith(("/build.prop", "/default.prop", "/prop.default")):
                if entry.file_size > 4 << 20:
                    raise ValueError(f"Oversized Android property file: {name}")
                for line in target.read(entry).splitlines():
                    match = re.fullmatch(rb"\s*ro\.product\.bootanim\.file\s*\??=\s*(.*?)\s*", line)
                    if match and match.group(1).decode("ascii") not in names:
                        raise ValueError(f"Unexpected boot animation override in {name}")
    if seen != wanted:
        raise ValueError(f"Missing boot animation: {sorted(wanted - seen)}")


def verify(archive, expected, overrides):
    """Require one copy in the assigned partition for every approved module."""
    by_name = {PurePosixPath(path).name: path for path in expected}
    platform = {PurePosixPath(path).name: path for path in (LAUNCHER, *HOME)}
    if not expected or len(by_name) != len(expected) or by_name.keys() & platform.keys():
        raise ValueError("Empty or ambiguous Pixel suite")
    by_name.update(platform)
    replaced = {f"{module}.apk" for module in overrides}
    seen = set()
    embedded = {}
    installed = {}
    with ZipFile(archive) as target:
        for member in target.infolist():
            path = member.filename
            if path.startswith(CORE_LIBS) and not member.is_dir():
                name = path[len(CORE_LIBS):]
                if name in installed or member.file_size > MAX_LIBRARY_BYTES:
                    raise ValueError(f"Duplicate or invalid installed Headless Core library {path}")
                with target.open(member) as stream:
                    installed[name] = digest_stream(stream)
                continue
            apk_name = PurePosixPath(path).name
            if apk_name in replaced and ("/app/" in path or "/priv-app/" in path):
                raise ValueError(f"Replaced stock APK still installed: {path}")
            wanted = by_name.get(apk_name)
            if wanted is None:
                continue
            if path != wanted or path in seen or stat.S_ISLNK(member.external_attr >> 16):
                raise ValueError(f"Duplicate or misplaced suite APK {path}")
            with target.open(member) as apk:
                if path in HOME:
                    if member.file_size > 32 << 20:
                        raise ValueError(f"Oversized Alpha Home APK {path}")
                    verify_home(path, BytesIO(apk.read()))
                elif path == LAUNCHER:
                    if member.file_size > MAX_LAUNCHER_BYTES:
                        raise ValueError("Oversized Launcher3 APK")
                    verify_launcher(BytesIO(apk.read()))
                elif path == CORE:
                    with TemporaryFile() as copy:
                        if digest_stream(apk, copy) != expected[path]:
                            raise ValueError(f"Suite APK digest mismatch for {path}")
                        embedded = core_libraries(copy, "arm64-v8a")
                elif digest_stream(apk) != expected[path]:
                    raise ValueError(f"Suite APK digest mismatch for {path}")
            seen.add(path)
    missing = set(by_name.values()) - seen
    if missing:
        raise ValueError(f"Missing suite APKs {sorted(missing)}")
    if not embedded or installed != embedded:
        raise ValueError("Installed arm64 Headless Core libraries differ from the admitted APK")


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "--boot-animation":
        verify_boot_animation(sys.argv[2], sys.argv[3])
    elif len(sys.argv) == 3 and sys.argv[1] == "--launcher-only":
        verify_launcher(sys.argv[2])
    elif len(sys.argv) == 4 and sys.argv[1] == "--core-only":
        core_libraries(sys.argv[2], sys.argv[3])
    else:
        verify(sys.argv[1], json.load(sys.stdin), sys.argv[2:])
