"""Compare presigned Pixel APKs with their admitted bytes in a single target-files pass."""
import hashlib
import json
from pathlib import PurePosixPath
import sys
from zipfile import ZipFile


def verify(archive, expected):
    """Require one copy in the assigned partition for every approved module."""
    by_name = {PurePosixPath(path).name: path for path in expected}
    if not expected or len(by_name) != len(expected):
        raise ValueError("Empty or ambiguous Pixel suite")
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
                digest = hashlib.sha256()
                for chunk in iter(lambda: apk.read(1024 * 1024), b""):
                    digest.update(chunk)
                if digest.hexdigest() != expected[path]:
                    raise ValueError(f"Suite APK digest mismatch for {path}")
            seen.add(path)
    missing = expected.keys() - seen
    if missing:
        raise ValueError(f"Missing suite APKs {sorted(missing)}")


if __name__ == "__main__":
    verify(sys.argv[1], json.load(sys.stdin))
