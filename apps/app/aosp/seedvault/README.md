# Alpha OS Pinned Seedvault Encrypted Backup Module

Standalone, cryptographically pinned AOSP integration for upstream **Seedvault** (`com.stevesoltys.seedvault`, Apache-2.0) on Alpha OS Android 17 images.

## Zero Binaries in Git

No `.apk`, `.jar`, `.so`, or other binary artifact is committed under `apps/app/aosp/seedvault/`. Because Seedvault requires `platform_apis: true` and `certificate: "platform"` in `/system_ext/priv-app/`, it is compiled from its pinned upstream AOSP Android 17 source tree fetched into `${AOSP_ROOT}/packages/apps/Seedvault/` at image build time:

```sh
python3 apps/app/aosp/seedvault/fetch-seedvault.py --aosp-root "${AOSP_ROOT}"
```

To inspect the pinned plan offline without network access:

```sh
python3 apps/app/aosp/seedvault/fetch-seedvault.py --dry-run
```

## Pinned Upstream Source

- Upstream repository: `https://github.com/seedvault-app/seedvault.git`
- Branch: `android17`
- Commit: `a5e321fe18ded8142c97dcfd23cb9ef5f657e549`
- License: `Apache-2.0`
- Package: `com.stevesoltys.seedvault`
- Backup transport service: `com.stevesoltys.seedvault/.transport.ConfigurableBackupTransportService`
- Default transport setting: `com.stevesoltys.seedvault.transport.ConfigurableBackupTransport`

## System Integration

- `privapp-permissions-seedvault.xml` (`/system_ext/etc/permissions/`) grants least-privilege backup permissions strictly to `com.stevesoltys.seedvault` (zero Google packages).
- `sysconfig-seedvault.xml` (`/system_ext/etc/sysconfig/`) whitelists `ConfigurableBackupTransportService`, hidden API access, and background backup power-save allowlist for `com.stevesoltys.seedvault`.
- `AlphaSeedvaultBackupOverlay` targets `com.android.providers.settings` to enable encrypted backup by default with `def_backup_transport=com.stevesoltys.seedvault.transport.ConfigurableBackupTransport`.
- `seedvault.mk` conditionally activates Seedvault and its configuration modules only when `packages/apps/Seedvault/Android.bp` is staged.
