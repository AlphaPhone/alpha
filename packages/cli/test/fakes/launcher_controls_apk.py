"""Small synthetic DEX tables for the Launcher3 target-files reader."""
from hashlib import sha1
from io import BytesIO
from struct import pack, pack_into
import sys
from zipfile import ZipFile
from zlib import adler32


def dex(owner, offers, mode):
    launcher = "Lcom/android/launcher3/uioverrides/QuickstepLauncher;"
    cancel = "Landroid/os/CancellationSignal;"
    consumer = "Ljava/util/function/Consumer;"
    methods = [
        ("onGetDirectActions", [cancel, consumer]),
        ("onPerformDirectAction", ["Ljava/lang/String;", "Landroid/os/Bundle;", cancel, consumer]),
    ]
    if mode == "wrong-signature":
        methods[1][1].reverse()
    helpers = ["ai.alphacompute.screen.v1", "launcher", "launcher-home-menu", "launcher-apps", "Apps list", "Search apps"]
    if mode == "missing-label":
        helpers.pop()
    types = sorted({launcher, "La/b;", "V", "Ljava/lang/Object;", *(arg for _, args in methods for arg in args)})
    strings = sorted({*types, *(name for name, _ in methods), "VLL", "VLLLL", *(helpers if offers else [])})
    data = bytearray(112)

    def add(content, align=4):
        data.extend(bytes(-len(data) % align))
        offset = len(data)
        data.extend(content)
        return offset

    def table(pos, count, width):
        offset = add(bytes(count * width))
        pack_into("<II", data, pos, count, offset)
        return offset

    string_ids = table(56, len(strings), 4)
    type_ids = table(64, len(types), 4)
    protos = table(72, 2, 12)
    method_ids = table(88, 2, 8)
    class_defs = table(96, 1, 32)
    start = len(data)
    for i, value in enumerate(strings):
        offset = add(bytes([len(value)]) + value.encode() + b"\0", 1)
        pack_into("<I", data, string_ids + 4 * i, offset)
    for i, descriptor in enumerate(types):
        pack_into("<I", data, type_ids + 4 * i, strings.index(descriptor))
    body = bytearray([0, 0, 0, 2])
    for i, (name, args) in enumerate(methods):
        params = add(pack("<I", len(args)) + b"".join(pack("<H", types.index(arg)) for arg in args))
        pack_into("<III", data, protos + 12 * i, strings.index("V" + "L" * len(args)), types.index("V"), params)
        pack_into("<HHI", data, method_ids + 8 * i, types.index(launcher), i, strings.index(name))
        code = add(pack("<HHHHIIHH", 6, len(args) + 1, 0, 0, 0, 2, 0x12, 0x0e))
        body.extend([i, 2 if mode == "non-public" else 1, (code & 127) | 128, code >> 7])
    class_data = add(body, 1) if owner else 0
    pack_into("<8I", data, class_defs, types.index(launcher if owner else "La/b;"), 1,
              types.index("Ljava/lang/Object;"), 0, 0xffffffff, 0, class_data, 0)
    data[:8] = b"dex\n039\0"
    pack_into("<III", data, 32, len(data), 112, 0x12345678)
    pack_into("<II", data, 104, len(data) - start, start)
    data[12:32] = sha1(data[32:]).digest()
    pack_into("<I", data, 8, adler32(data[12:]))
    if mode == "corrupt":
        data[-1] ^= 1
    return data


def apk(mode):
    out = BytesIO()
    with ZipFile(out, "w") as archive:
        archive.writestr("classes.dex", dex(mode == "duplicate", True, mode))
        archive.writestr("classes2.dex", dex(mode != "references-only", False, mode))
    return out.getvalue()


if __name__ == "__main__":
    sys.stdout.buffer.write(apk(sys.argv[1]))
