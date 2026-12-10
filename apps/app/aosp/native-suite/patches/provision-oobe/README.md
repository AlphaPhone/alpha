# Alpha First-Boot Provision Trampoline Patch

This digest-pinned patch packet turns stock AOSP `packages/apps/Provision`
(`com.android.provision/.DefaultActivity`) into a thin privileged trampoline
that runs `ai.alphacompute.os.settings/.AlphaWelcomeActivity` as a true
pre-Home AOSP Setup Wizard on factory-fresh primary-user boots.

## Why this architecture

- Preserves `com.android.provision/com.android.provision.DefaultActivity` as the
  sole `ProvisionHome` (`CATEGORY_HOME` + `CATEGORY_SETUP_WIZARD`, priority `1`)
  required by `apps/app/scripts/aosp.ts` (`builtHomeProblems`) and
  `spec/app/image/index.md` without modifying `spec/`.
- Keeps stock `Provision` enterprise / Device Owner / Managed Profile /
  secondary-user / demo / test-harness bypasses intact.
- Locks SystemUI chrome (`StatusBarManager.disable(...)`) while OOBE is active
  and always unlocks it on completion or destroy.
- Verifies that `ai.alphacompute.os.settings` is an enabled preinstalled system
  app before launching `AlphaWelcomeActivity` with `EXTRA_PROVISION_MODE=true`.
- Fails safe after at most 2 attempts (or missing/unresolvable target) so a
  device can never soft-brick on boot.
- Atomically writes first-boot theme, navigation overlay, assistant context
  (`assist_structure_enabled=1`, `assist_screenshot_enabled=1`), and default
  LatinIME checks alongside `DEVICE_PROVISIONED=1` and `USER_SETUP_COMPLETE=1`,
  then disables `com.android.provision/.DefaultActivity` and drops straight to
  Launcher3 Home with zero Home flash.

## Companion privapp allowlist patch

`apps/app/aosp/native-suite/patches/provision-privapp/` updates
`frameworks/base/data/etc/com.android.provision.xml` with the three privileged
permissions requested by `Provision`:

- `android.permission.STATUS_BAR`
- `android.permission.CHANGE_OVERLAY_PACKAGES`
- `android.permission.MODIFY_DAY_NIGHT_MODE`

## Verification

```sh
python3 -m unittest apps/app/aosp/native-suite/patches/provision-oobe/test_provision_oobe.py -v
```
