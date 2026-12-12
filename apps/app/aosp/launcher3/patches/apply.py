#!/usr/bin/env python3
"""Fail-closed preimage verifier and applier for the pinned Launcher3 Ask Alpha foreground actions."""
from pathlib import Path
import argparse
import hashlib
import json
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent.parent / 'branding' / 'system-entry'))
from portable_tools import reject_symlinks, require, safe_relative_path


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def is_sha256_hex(value: object) -> bool:
    return isinstance(value, str) and len(value) == 64 and all(c in '0123456789abcdef' for c in value)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source_root', type=Path)
    parser.add_argument('--apply', action='store_true')
    args = parser.parse_args()

    require(not args.source_root.is_symlink(), 'Symlink in Launcher3 source root')
    source = args.source_root.resolve(strict=True)
    manifest = json.loads((ROOT / 'manifest.json').read_text(encoding='utf-8'))
    require(manifest['schema'] == 1 and manifest['project'] == 'packages/apps/Launcher3',
            'Invalid Launcher3 patch project')
    top = subprocess.check_output(['git', '-C', str(source), 'rev-parse', '--show-toplevel'], text=True)
    require(Path(top.strip()).resolve() == source, 'Expected a Launcher3 project checkout')
    head = subprocess.check_output(['git', '-C', str(source), 'rev-parse', '--verify', 'HEAD^{commit}'], text=True).strip()
    require(head == manifest['revision'], f"Unexpected {manifest['project']} revision: {head}")

    patch_path = ROOT / safe_relative_path(manifest['patch'], 'patch file')
    reject_symlinks(patch_path, ROOT, 'patch file')
    require(sha256_bytes(patch_path.read_bytes()) == manifest['patchSha256'], 'Patch digest drift')

    expected_paths = {row['path'] for row in manifest['files']}
    require(expected_paths and len(expected_paths) == len(manifest['files']), 'Missing or duplicate patch target path')
    numstat = subprocess.check_output(
        ['git', 'apply', '--numstat', '-z', str(patch_path)], cwd=source, text=True
    )
    paths = [entry.split('\t', 2)[-1] for entry in numstat.rstrip('\0').split('\0')]
    require(len(paths) == len(expected_paths) and set(paths) == expected_paths, 'Unexpected patch target path')

    states = []
    postimages = {}
    for row in manifest['files']:
        relative = safe_relative_path(row['path'], 'patch target path')
        target = source / relative
        reject_symlinks(target, source, 'patch target')
        before = row['beforeSha256']
        after = row['afterSha256']
        require(before is None or is_sha256_hex(before), f"Unpinned beforeSha256 for {row['path']}")
        require(is_sha256_hex(after), f"Unpinned afterSha256 for {row['path']}")
        actual = sha256_bytes(target.read_bytes()) if target.exists() else None
        if 'withHomePriority' in row:
            require(row['path'] == 'quickstep/AndroidManifest-launcher.xml', 'Invalid home priority patch target')
            priority = row['withHomePriority']
            require(is_sha256_hex(priority['beforeSha256']) and is_sha256_hex(priority['afterSha256']),
                    'Unpinned home priority hashes')
            if actual in (priority['beforeSha256'], priority['afterSha256']):
                before, after = priority['beforeSha256'], priority['afterSha256']
        require(actual in [before, after], f"Unreviewed source drift in {row['path']}")
        states.append(actual == after)
        postimages[target] = after

    require(len(set(states)) == 1, 'Partial application requires recovery')
    if all(states):
        print(json.dumps({'state': 'ALREADY_APPLIED_EXACTLY', 'mutated': False}))
        return

    subprocess.run(['git', 'apply', '--check', str(patch_path)], cwd=source, check=True)
    if args.apply:
        subprocess.run(['git', 'apply', str(patch_path)], cwd=source, check=True)
        for target, expected in postimages.items():
            actual = sha256_bytes(target.read_bytes())
            require(actual == expected, f"Post-apply drift in {target.relative_to(source)}")

    print(json.dumps({
        'state': 'APPLIED_SOURCE_ONLY' if args.apply else 'ADMITTED_NOT_APPLIED',
        'mutated': args.apply,
        'compilation': 'pending',
    }))


if __name__ == '__main__':
    main()
