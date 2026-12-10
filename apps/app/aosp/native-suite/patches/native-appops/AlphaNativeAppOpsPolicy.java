// SPDX-License-Identifier: Apache-2.0
package com.android.server.pm.permission;

/** Factory special-AppOps defaults for Alpha's preinstalled native suite; owner choices are retained. */
final class AlphaNativeAppOpsPolicy {
    static final class Grant {
        final String packageName;
        final String permission;
        final String op;
        final String grantedSetting;

        Grant(String packageName, String permission, String op, String grantedSetting) {
            this.packageName = packageName;
            this.permission = permission;
            this.op = op;
            this.grantedSetting = grantedSetting;
        }
    }

    static final Grant[] GRANTS = new Grant[] {
        new Grant(
                "ai.alphacompute.native.files",
                "android.permission.MANAGE_EXTERNAL_STORAGE",
                "android:manage_external_storage",
                "alpha_native_files_storage_default_granted"),
        new Grant(
                "ai.alphacompute.native.clock",
                "android.permission.SCHEDULE_EXACT_ALARM",
                "android:schedule_exact_alarm",
                "alpha_native_clock_exact_alarm_default_granted"),
        new Grant(
                "ai.alphacompute.native.clock",
                "android.permission.USE_FULL_SCREEN_INTENT",
                "android:use_full_screen_intent",
                "alpha_native_clock_fsi_default_granted"),
        new Grant(
                "ai.alphacompute.native.reminders",
                "android.permission.SCHEDULE_EXACT_ALARM",
                "android:schedule_exact_alarm",
                "alpha_native_reminders_exact_alarm_default_granted"),
        new Grant(
                "ai.alphacompute.native.reminders",
                "android.permission.USE_FULL_SCREEN_INTENT",
                "android:use_full_screen_intent",
                "alpha_native_reminders_fsi_default_granted"),
        new Grant(
                "ai.alphacompute.os.settings",
                "android.permission.WRITE_SETTINGS",
                "android:write_settings",
                "alpha_native_settings_write_settings_default_granted"),
    };

    private AlphaNativeAppOpsPolicy() {}

    static boolean isAllowedGrant(String packageName, String permission, String op) {
        if (packageName == null || permission == null || op == null) {
            return false;
        }
        for (int i = 0; i < GRANTS.length; i++) {
            Grant g = GRANTS[i];
            if (g.packageName.equals(packageName)
                    && g.permission.equals(permission)
                    && g.op.equals(op)) {
                return true;
            }
        }
        return false;
    }

    static boolean shouldGrant(int userId, String packageName, String permission, String op,
            boolean enabledAndInstalled, boolean preinstalled, boolean requested,
            boolean unconfigured, boolean alreadyApplied) {
        return !alreadyApplied
                && userId == 0
                && isAllowedGrant(packageName, permission, op)
                && enabledAndInstalled
                && preinstalled
                && requested
                && unconfigured;
    }
}
