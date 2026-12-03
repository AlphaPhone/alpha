from pathlib import Path
import json
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
BRANDING_SYSTEM_ENTRY = ROOT.parent / 'branding' / 'system-entry'
sys.path.insert(0, str(BRANDING_SYSTEM_ENTRY))

from portable_tools import android_api_jar, java_binary

API = android_api_jar(36)
ANDROID_NS = '{http://schemas.android.com/apk/res/android}'
RELEASE_SIGNER = ROOT.parent / 'signing' / 'release-signer.json'

SYSTEM_API_STUBS = {
    'android/service/notification/Adjustment.java': (
        'package android.service.notification;'
        'import android.os.Bundle;'
        'import android.os.UserHandle;'
        'public final class Adjustment {'
        '    public static final String KEY_TYPE = "key_type";'
        '    public static final String KEY_SUMMARIZATION = "key_summarization";'
        '    public static final int TYPE_OTHER = 0;'
        '    public static final int TYPE_PROMOTION = 1;'
        '    public static final int TYPE_NEWS = 2;'
        '    public static final int TYPE_SOCIAL_MEDIA = 3;'
        '    public static final int TYPE_CONTENT_RECOMMENDATION = 4;'
        '    private final String mPackage;'
        '    private final String mKey;'
        '    private final Bundle mSignals;'
        '    private final CharSequence mExplanation;'
        '    private final UserHandle mUserHandle;'
        '    public Adjustment(String pkg, String key, Bundle signals,'
        '            CharSequence explanation, UserHandle userHandle) {'
        '        this.mPackage = pkg;'
        '        this.mKey = key;'
        '        this.mSignals = signals;'
        '        this.mExplanation = explanation;'
        '        this.mUserHandle = userHandle;'
        '    }'
        '    public String getPackage() { return mPackage; }'
        '    public String getKey() { return mKey; }'
        '    public Bundle getSignals() { return mSignals; }'
        '    public CharSequence getExplanation() { return mExplanation; }'
        '    public UserHandle getUserHandle() { return mUserHandle; }'
        '}'
    ),
    'android/service/notification/NotificationStats.java': (
        'package android.service.notification;'
        'public final class NotificationStats {}'
    ),
    'android/service/notification/NotificationAssistantService.java': (
        'package android.service.notification;'
        'import android.app.NotificationChannel;'
        'import java.util.List;'
        'public abstract class NotificationAssistantService extends NotificationListenerService {'
        '    public abstract Adjustment onNotificationEnqueued(StatusBarNotification sbn);'
        '    public Adjustment onNotificationEnqueued(StatusBarNotification sbn,'
        '            NotificationChannel channel) {'
        '        return onNotificationEnqueued(sbn);'
        '    }'
        '    public Adjustment onNotificationEnqueued(StatusBarNotification sbn,'
        '            NotificationChannel channel, RankingMap rankingMap) {'
        '        return onNotificationEnqueued(sbn, channel);'
        '    }'
        '    public abstract void onNotificationSnoozedUntilContext('
        '            StatusBarNotification sbn, String snoozeCriterionId);'
        '    public void onNotificationsSeen(List<String> keys) {}'
        '    public void onNotificationRemoved(StatusBarNotification sbn,'
        '            RankingMap rankingMap, NotificationStats stats, int reason) {}'
        '    public final void adjustNotification(Adjustment adjustment) {}'
        '}'
    ),
}


class NotificationAssistantPlanTest(unittest.TestCase):
    def test_aosp_build_manifest_permissions_overlay_and_sepolicy_invariants(self):
        bp = (ROOT / 'Android.bp').read_text()
        self.assertIn('name: "AlphaNotificationAssistant"', bp)
        self.assertIn('privileged: true', bp)
        self.assertIn('system_ext_specific: true', bp)
        self.assertIn('certificate: "platform"', bp)
        self.assertIn('platform_apis: true', bp)
        self.assertIn('name: "AlphaNotificationAssistantPrivappPermissions"', bp)
        self.assertIn('name: "AlphaNotificationAssistantOverlay"', bp)

        mk = (ROOT / 'notification-assistant.mk').read_text()
        self.assertIn('AlphaNotificationAssistant', mk)
        self.assertIn('AlphaNotificationAssistantPrivappPermissions', mk)
        self.assertIn('AlphaNotificationAssistantOverlay', mk)
        self.assertIn('SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(alpha_notification_assistant_dir)/sepolicy', mk)

        manifest = ET.fromstring((ROOT / 'AndroidManifest.xml').read_text())
        self.assertEqual(manifest.attrib['package'], 'ai.alphacompute.notificationassistant')
        perms = {node.attrib[ANDROID_NS + 'name'] for node in manifest.findall('uses-permission')}
        self.assertEqual(perms, {
            'android.permission.STATUS_BAR_SERVICE',
        })
        self.assertNotIn('ai.alphacompute.permission.AGENT_IPC', perms)
        self.assertNotIn('android.permission.INTERNET', perms)
        self.assertNotIn('android.permission.INJECT_EVENTS', perms)
        self.assertNotIn('android.permission.WRITE_SECURE_SETTINGS', perms)

        service = manifest.find('application/service')
        self.assertIsNotNone(service)
        self.assertEqual(
            service.attrib[ANDROID_NS + 'permission'],
            'android.permission.BIND_NOTIFICATION_ASSISTANT_SERVICE',
        )

        privapp = ET.fromstring((ROOT / 'privapp-permissions-alpha-notification-assistant.xml').read_text())
        blocks = privapp.findall('privapp-permissions')
        self.assertEqual(len(blocks), 1)
        self.assertEqual(blocks[0].attrib['package'], 'ai.alphacompute.notificationassistant')
        granted = {p.attrib['name'] for p in blocks[0].findall('permission')}
        self.assertEqual(granted, {
            'android.permission.BIND_NOTIFICATION_ASSISTANT_SERVICE',
            'android.permission.STATUS_BAR_SERVICE',
        })

        overlay_manifest = ET.fromstring((ROOT / 'overlay/AndroidManifest.xml').read_text())
        self.assertEqual(overlay_manifest.attrib['package'], 'ai.alphacompute.alpha.overlay.notificationassistant')
        overlay_tag = overlay_manifest.find('overlay')
        self.assertIsNotNone(overlay_tag)
        self.assertEqual(overlay_tag.attrib[ANDROID_NS + 'targetPackage'], 'android')
        self.assertEqual(overlay_tag.attrib[ANDROID_NS + 'isStatic'], 'true')

        overlay_cfg = ET.fromstring((ROOT / 'overlay/res/values/config.xml').read_text())
        strings = {node.attrib['name']: (node.text or '').strip() for node in overlay_cfg.findall('string')}
        self.assertEqual(
            strings.get('config_defaultAssistantAccessComponent'),
            'ai.alphacompute.notificationassistant/ai.alphacompute.notifications.aosp.AlphaNotificationAssistantService',
        )
        self.assertEqual(
            strings.get('config_systemNotificationIntelligence'),
            'ai.alphacompute.notificationassistant',
        )

        te = (ROOT / 'sepolicy/alpha_notification_assistant.te').read_text()
        self.assertIn('type alpha_notification_assistant, domain, coredomain;', te)
        self.assertIn('app_domain(alpha_notification_assistant)', te)
        self.assertNotIn('net_domain(', te)
        self.assertIn(
            'neverallow alpha_notification_assistant self:{ tcp_socket udp_socket rawip_socket icmp_socket packet_socket }',
            te,
        )
        self.assertIn('notification_service', te)

        seapp = (ROOT / 'sepolicy/seapp_contexts').read_text().strip()
        self.assertIn('seinfo=platform', seapp)
        self.assertIn('name=ai.alphacompute.notificationassistant', seapp)
        self.assertIn('isPrivApp=true', seapp)
        self.assertIn('domain=alpha_notification_assistant', seapp)

        service_src = (ROOT / 'src/ai/alphacompute/notifications/aosp/AlphaNotificationAssistantService.java').read_text()
        self.assertIn('Adjustment.KEY_SUMMARIZATION', service_src)
        self.assertIn('Adjustment.KEY_TYPE', service_src)
        self.assertIn('PackageManager.MATCH_SYSTEM_ONLY', service_src)
        self.assertIn('hasSigningCertificate(', service_src)
        self.assertNotIn('//', service_src)

    def test_service_compiles_with_android_api36_and_policy_runs_on_jvm(self):
        self.assertTrue(API.exists(), 'Android API 36 android.jar required')
        expected_signer = json.loads(RELEASE_SIGNER.read_text())['signerSha256'].lower()
        self.assertRegex(expected_signer, r'^[0-9a-f]{64}$')

        with tempfile.TemporaryDirectory(prefix='alpha-nas-') as directory:
            tmp = Path(directory)
            stub_dir = tmp / 'stubs'
            classes_dir = tmp / 'classes'
            stub_dir.mkdir()
            classes_dir.mkdir()

            compile_files = [
                str(ROOT / 'src/ai/alphacompute/notifications/aosp/AlphaNotificationAssistantService.java'),
            ]
            for rel, content in SYSTEM_API_STUBS.items():
                path = stub_dir / rel
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(content)
                compile_files.append(str(path))

            harness = tmp / 'NasPolicyTest.java'
            harness.write_text(f'''
package ai.alphacompute.notifications.aosp;

import android.app.Notification;
import android.service.notification.Adjustment;
import java.util.Arrays;
import java.util.Collections;

public final class NasPolicyTest {{
    private static void check(boolean condition, String label) {{
        if (!condition) {{
            throw new AssertionError("Failed: " + label);
        }}
    }}

    private static String toHex(byte[] bytes) {{
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {{
            sb.append(String.format("%02x", b & 0xff));
        }}
        return sb.toString();
    }}

    public static void main(String[] args) {{
        check("{expected_signer}".equals(toHex(AlphaNotificationAssistantService.ALPHA_SIGNER_SHA256)),
                "signer digest matches release-signer.json");
        check(AlphaNotificationAssistantService.isAuthorizedSigner(false, true, false),
                "user build accepts release signer");
        check(!AlphaNotificationAssistantService.isAuthorizedSigner(false, false, true),
                "user build rejects debug signer");
        check(AlphaNotificationAssistantService.isAuthorizedSigner(true, false, true),
                "userdebug build accepts debug signer");

        check(AlphaNotificationAssistantService.classifySensitivity(
                "com.example.chat", "Security", "Your verification code is 482910. Do not share this code.", "",
                Notification.CATEGORY_MESSAGE, Notification.VISIBILITY_PUBLIC, false, true)
                == AlphaNotificationAssistantService.Sensitivity.OTP_CODE,
                "OTP code redacted");
        check(AlphaNotificationAssistantService.classifySensitivity(
                "com.x8bit.bitwarden", "Vault", "Unlocked", "",
                null, Notification.VISIBILITY_PUBLIC, false, true)
                == AlphaNotificationAssistantService.Sensitivity.CREDENTIAL,
                "password manager redacted");
        check(AlphaNotificationAssistantService.classifySensitivity(
                "com.chase.sig.android", "Alert", "Deposit posted", "",
                null, Notification.VISIBILITY_PUBLIC, false, true)
                == AlphaNotificationAssistantService.Sensitivity.FINANCIAL,
                "banking package redacted");
        check(AlphaNotificationAssistantService.classifySensitivity(
                "com.example.mail", "Notice", "Wire transfer of $500 authorized from card ending in 4242", "",
                null, Notification.VISIBILITY_PUBLIC, false, true)
                == AlphaNotificationAssistantService.Sensitivity.FINANCIAL,
                "financial content redacted");
        check(AlphaNotificationAssistantService.classifySensitivity(
                "com.example.chat", "Alex", "See you at 6", "",
                Notification.CATEGORY_MESSAGE, Notification.VISIBILITY_PRIVATE, true, true)
                == AlphaNotificationAssistantService.Sensitivity.LOCKSCREEN_PRIVATE,
                "lockscreen-private redacted while locked");
        check(AlphaNotificationAssistantService.classifySensitivity(
                "com.example.chat", "Alex", "See you at 6", "",
                Notification.CATEGORY_MESSAGE, Notification.VISIBILITY_SECRET, false, true)
                == AlphaNotificationAssistantService.Sensitivity.LOCKSCREEN_PRIVATE,
                "VISIBILITY_SECRET always redacted");
        check(AlphaNotificationAssistantService.classifySensitivity(
                "com.example.chat", "Alex", "Are we still on for lunch at noon?", "",
                Notification.CATEGORY_MESSAGE, Notification.VISIBILITY_PUBLIC, false, true)
                == AlphaNotificationAssistantService.Sensitivity.CLEAR,
                "normal chat message is clear");

        check(AlphaNotificationAssistantService.classifyBundleType(
                "com.shop.app", Notification.CATEGORY_PROMO, "Flash Sale", "Save 30% off today only", false)
                == Adjustment.TYPE_PROMOTION,
                "promo classified");
        check(AlphaNotificationAssistantService.classifyBundleType(
                "com.nytimes.android", null, "Morning Briefing", "Top stories today", false)
                == Adjustment.TYPE_NEWS,
                "news classified");
        check(AlphaNotificationAssistantService.classifyBundleType(
                "com.instagram.android", Notification.CATEGORY_SOCIAL, "Maya", "Maya liked your photo", false)
                == Adjustment.TYPE_SOCIAL_MEDIA,
                "social classified");
        check(AlphaNotificationAssistantService.classifyBundleType(
                "com.google.android.youtube", Notification.CATEGORY_RECOMMENDATION, "New video", "Recommended for you", false)
                == Adjustment.TYPE_CONTENT_RECOMMENDATION,
                "recommendation classified");
        check(AlphaNotificationAssistantService.classifyBundleType(
                "org.thoughtcrime.securesms", Notification.CATEGORY_MESSAGE, "Sam", "On my way", true)
                == Adjustment.TYPE_OTHER,
                "conversation stays out of promo/news/social bundles");

        String cleaned = AlphaNotificationAssistantService.sanitizeSummary("Summary:   Hello\\nworld\\tfrom Alpha   ");
        check("Hello world from Alpha".equals(cleaned), "strips slop prefix and newlines: " + cleaned);

        String longInput = "A".repeat(220);
        String bounded = AlphaNotificationAssistantService.sanitizeSummary(longInput);
        check(bounded.length() <= AlphaNotificationAssistantService.MAX_SUMMARY_CHARS,
                "summary length bounded <= 140");

        String det = AlphaNotificationAssistantService.buildDeterministicSummary(
                "Design Chat",
                Arrays.asList("Design Chat: Mockups ready", "Design Chat: Let's review at 3pm"),
                Adjustment.TYPE_OTHER);
        check("Design Chat (2): Let's review at 3pm".equals(det), "deterministic batch summary: " + det);

        check("Single update".equals(AlphaNotificationAssistantService.buildDeterministicSummary(
                "App", Collections.singletonList("Single update"), Adjustment.TYPE_NEWS)),
                "deterministic single summary");
        System.out.println("PASS notification-assistant compile and policy tests");
    }}
}}
''')
            compile_files.append(str(harness))

            subprocess.run(
                [
                    java_binary('javac'),
                    '--release', '17',
                    '-Xlint:all',
                    '-classpath', str(API),
                    '-d', str(classes_dir),
                    *compile_files,
                ],
                check=True,
                capture_output=True,
            )
            output = subprocess.check_output(
                [
                    java_binary('java'),
                    '-cp', f'{classes_dir}:{API}',
                    'ai.alphacompute.notifications.aosp.NasPolicyTest',
                ],
                text=True,
            )
            self.assertIn('PASS notification-assistant compile and policy tests', output)


if __name__ == '__main__':
    unittest.main(verbosity=2)
