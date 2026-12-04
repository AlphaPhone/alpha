# Alpha shared Files default (OPSTR_MANAGE_EXTERNAL_STORAGE)

This reviewed `frameworks/base` patch grants `OPSTR_MANAGE_EXTERNAL_STORAGE`
(`AppOpsManager.MODE_ALLOWED`) once on first boot for the preinstalled system
`ai.alphacompute.alphaphone` launcher on primary user 0, matching the Android
17 revision pinned in `apps/app/aosp/pixel10a-release.json`.

## Why a framework patch instead of default-permissions.xml

`android.permission.MANAGE_EXTERNAL_STORAGE` is a special app-access AppOp
(`OP_MANAGE_EXTERNAL_STORAGE`), not a standard dangerous runtime permission.
Android's `DefaultPermissionGrantPolicy.grantDefaultPermissionExceptions` only
grants runtime permissions from `default-permissions/*.xml`, so listing
`MANAGE_EXTERNAL_STORAGE` there has no effect.

## Policy invariants

- Runs synchronously inside `DefaultPermissionGrantPolicy.grantDefaultPermissions`
  during initial user provisioning (at the same time as `firstBootGrants`, before
  Alpha launches) and via a one-time `ACTION_BOOT_COMPLETED` receiver for in-place
  OS updates.
- Applies only to primary user 0, unmanaged devices (no device owner or
  organization-owned managed profile), and enabled, installed, non-suspended
  system or updated-system `ai.alphacompute.alphaphone` that requests
  `android.permission.MANAGE_EXTERNAL_STORAGE`.
- Preserves any explicit owner allow/deny decision (`mode != MODE_DEFAULT`) and
  records `Settings.Secure.alpha_shared_storage_default_granted = 1` once so a
  later revocation or `appops reset` is never overwritten.
- Adds zero privileged permissions to `ai.alphacompute.alphaphone` and leaves
  app-private storage untouched.

## Wiring

Wired automatically into `pixelImagePatches()` in
`apps/app/scripts/pixel-source.ts` (consumed by Pixel build and signing guests,
`infra/pixel-release/image/provision.sh`, `pnpm aosp stage --target pixel10a`,
and `pnpm aosp source-request`).

For manual read-only verification against a reviewed `frameworks/base` checkout:

```sh
python3 ../system-entry/apply.py /path/to/frameworks/base --manifest manifest.json
```
