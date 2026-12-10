# Alpha Provision Privapp Permissions Patch

Digest-pinned companion patch to `../provision-oobe/` for
`frameworks/base/data/etc/com.android.provision.xml`.

Adds only the three privileged permissions required by the patched
`com.android.provision/.DefaultActivity` first-boot OOBE trampoline:

- `android.permission.STATUS_BAR` (lock/unlock SystemUI chrome during setup)
- `android.permission.CHANGE_OVERLAY_PACKAGES` (apply selected navigation mode)
- `android.permission.MODIFY_DAY_NIGHT_MODE` (apply selected day/night mode)
