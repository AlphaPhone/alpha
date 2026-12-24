# Alpha native suite special AppOps defaults

This digest-pinned `frameworks/base` patch layers on top of
`apps/app/aosp/branding/shared-storage/alpha-shared-storage.patch` and is
applied idempotently by `stagePixelNativeSuite()` during native-UI Pixel 10a
image builds.

## Why a framework patch instead of default-permissions XML

Special app-access permissions (`MANAGE_EXTERNAL_STORAGE`,
`SCHEDULE_EXACT_ALARM`, `USE_FULL_SCREEN_INTENT`, and `WRITE_SETTINGS`) are
AppOps, not dangerous runtime permissions. Android's
`DefaultPermissionGrantPolicy.grantDefaultPermissionExceptions()` explicitly
ignores non-dangerous entries in `default-permissions/*.xml`.

## Pre-granted revocable defaults

Applied once on primary user 0 for unmanaged devices to preinstalled system or
updated-system Alpha native packages whose manifests declare the corresponding
permission:

- `ai.alphacompute.native.files`: `OPSTR_MANAGE_EXTERNAL_STORAGE`
- `ai.alphacompute.native.clock`: `OPSTR_SCHEDULE_EXACT_ALARM`, `OPSTR_USE_FULL_SCREEN_INTENT`
- `ai.alphacompute.native.reminders`: `OPSTR_SCHEDULE_EXACT_ALARM`, `OPSTR_USE_FULL_SCREEN_INTENT`

`ai.alphacompute.os.settings` gets no `OPSTR_WRITE_SETTINGS` grant. As a
preinstalled app it already holds `WRITE_SETTINGS` while the op is
`MODE_DEFAULT`, and Android's "Modify system settings" switch writes only the
package mode, which a UID mode of `MODE_ALLOWED` would override.

## Policy invariants

- Runs synchronously inside `DefaultPermissionGrantPolicy.grantDefaultPermissions`
  on fresh provisioning and inside the `ACTION_BOOT_COMPLETED` receiver for
  in-place OS upgrades.
- Applies only to primary user 0, unmanaged devices (no device owner or
  organization-owned managed profile), and enabled, installed, non-suspended
  preinstalled system packages.
- Preserves any explicit owner allow/deny decision (`mode != MODE_DEFAULT`) and
  records an independent per-grant `Settings.Secure` marker once so user
  revocation or `appops reset` is never overwritten.
- Never grants `REQUEST_INSTALL_PACKAGES` (`ownersChoices`) and adds zero
  privileged permissions.

## Verification

```sh
python3 -m unittest apps/app/aosp/native-suite/patches/native-appops/test_native_appops.py -v
```
