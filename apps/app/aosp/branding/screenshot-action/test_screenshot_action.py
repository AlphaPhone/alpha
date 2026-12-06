from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent / 'system-entry'))
from portable_tools import android_api_jar, find_repo_root, java_binary, require

DATA = Path(os.environ.get('ALPHA_SCREENSHOT_ACTION_INPUTS', ROOT / '.cache')).resolve()
REPO = find_repo_root(ROOT)
BASE = DATA / 'baseline'
STAGED = DATA / 'staged'
MANIFEST = json.loads((ROOT / 'manifest.json').read_text())
SYSUI = 'packages/SystemUI/'
WINDOW = 'core/java/android/window/'
WM = 'services/core/java/com/android/server/wm/'
API = android_api_jar(36)
ANDROID = '{http://schemas.android.com/apk/res/android}'


def read(root, path):
    return (root / path).read_text()


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class ScreenshotActionPlanTest(unittest.TestCase):
    def test_patch_checks_applies_reverses_and_matches_every_staged_byte(self):
        self.assertEqual(sha(ROOT / MANIFEST['patch']), MANIFEST['patchSha256'])
        with tempfile.TemporaryDirectory(prefix='alpha-screenshot-patch-') as directory:
            target = Path(directory) / 'frameworks-base'
            shutil.copytree(BASE, target)
            patch = str(ROOT / MANIFEST['patch'])
            subprocess.run(['git', 'apply', '--check', patch], cwd=target, check=True)
            subprocess.run(['git', 'apply', patch], cwd=target, check=True)
            for row in MANIFEST['files']:
                self.assertEqual(sha(target / row['path']), row['afterSha256'], row['path'])
                self.assertEqual((target / row['path']).read_bytes(), (STAGED / row['path']).read_bytes())
            with self.assertRaises(subprocess.CalledProcessError):
                subprocess.run(['git', 'apply', '--check', patch], cwd=target, check=True, capture_output=True)
            subprocess.run(['git', 'apply', '--check', '--reverse', patch], cwd=target, check=True)
            victim = target / MANIFEST['files'][0]['path']
            victim.write_text('unreviewed drift')
            with self.assertRaises(subprocess.CalledProcessError):
                subprocess.run(['git', 'apply', '--check', '--reverse', patch], cwd=target, check=True, capture_output=True)

    def test_unchanged_upstream_saving_preview_share_and_module_files_stay_exact(self):
        inputs = json.loads((ROOT / 'SOURCE-INPUTS.json').read_text())
        changed = {r['path'] for r in MANIFEST['files']}
        preserved = []
        for row in inputs['files']:
            self.assertEqual(sha(BASE / row['path']), row['beforeSha256'])
            if row['path'] not in changed:
                self.assertEqual((BASE / row['path']).read_bytes(), (STAGED / row['path']).read_bytes())
                preserved.append(row['path'])
        for required in [
            'ScreenshotActionsController.kt',
            'ReferenceScreenshotModule.java',
            'ScreenshotController.kt',
            'ActionExecutor.kt',
            'ScreenshotSavedResult.kt',
            'ScreenshotData.kt',
        ]:
            self.assertTrue(any(p.endswith('/' + required) for p in preserved), required)

    def test_overlay_flags_resources_and_brand_mark_vector_match_exact_contract(self):
        defaults = ET.fromstring(read(STAGED, SYSUI + 'res/values/alpha_screenshot_action.xml'))
        self.assertEqual(
            [n.text for n in defaults.findall('bool') if n.attrib.get('name') == 'config_alpha_screenshot_action_enabled'],
            ['false'],
        )
        strings = {n.attrib['name']: n.text for n in defaults.findall('string')}
        self.assertEqual(strings['alpha_screenshot_add_to_chat_label'], 'Add to chat')
        self.assertIn('Add screenshot to Alpha chat', strings['alpha_screenshot_add_to_chat_description'])

        overlay = ROOT / MANIFEST['productOverlay']['path']
        self.assertEqual(sha(overlay), MANIFEST['productOverlay']['sha256'])
        self.assertEqual((DATA / MANIFEST['productOverlay']['path']).read_bytes(), overlay.read_bytes())
        branding_overlay = (
            ROOT.parent / 'overlay/frameworks/base/packages/SystemUI/res/values/alpha-screenshot-action.xml'
        )
        self.assertEqual(branding_overlay.read_bytes(), overlay.read_bytes())
        overlay_xml = ET.fromstring(overlay.read_text())
        self.assertEqual(
            {n.attrib['name']: n.text for n in overlay_xml.findall('bool')},
            {'config_alpha_screenshot_action_enabled': 'true'},
        )

        svg = ET.fromstring((REPO / MANIFEST['identity']['source']).read_text())
        vector = ET.fromstring(read(STAGED, SYSUI + 'res/drawable/ic_screenshot_add_to_chat.xml'))
        self.assertEqual(svg.attrib['viewBox'], '0 0 120 120')
        self.assertEqual(vector.attrib[ANDROID + 'viewportWidth'], '120')
        self.assertEqual(vector.attrib[ANDROID + 'viewportHeight'], '120')
        self.assertEqual(vector.find('path').attrib[ANDROID + 'pathData'], next(iter(svg)).attrib['d'])

    def test_systemui_and_wms_patches_preserve_preview_share_and_safety_invariants(self):
        provider = read(STAGED, SYSUI + 'src/com/android/systemui/screenshot/ScreenshotActionsProvider.kt')
        self.assertIn('actionsCallback.providePreviewAction(', provider)
        self.assertIn('actionIntentCreator.createEdit(result.uri)', provider)
        self.assertIn('R.string.screenshot_share_label', provider)
        self.assertIn('actionIntentCreator.resolveAddToChatTarget(', provider)
        self.assertIn('actionIntentCreator.createAddToChat(', provider)
        self.assertIn('R.drawable.ic_screenshot_add_to_chat', provider)
        self.assertIn('R.string.alpha_screenshot_add_to_chat_label', provider)
        self.assertIn('SCREENSHOT_SMART_ACTION_TAPPED', provider)
        self.assertIn('actionExecutor.startSharedTransition(addToChatIntent, result.user, false)', provider)

        creator = read(STAGED, SYSUI + 'src/com/android/systemui/screenshot/ActionIntentCreator.kt')
        for required in [
            'R.bool.config_alpha_screenshot_action_enabled',
            'AlphaScreenshotActionPolicy.ACTION_ADD_SCREENSHOT_TO_CHAT',
            'AlphaScreenshotActionPolicy.EXTRA_SOURCE_PACKAGE',
            'AlphaScreenshotActionPolicy.isAdmittedTarget(',
            'AlphaScreenshotActionPolicy.targetPriority(',
            'packageManager.queryIntentActivitiesAsUser(',
            'uriWithoutUserId(rawUri)',
            'putExtra(Intent.EXTRA_STREAM, uri)',
            'Intent.FLAG_GRANT_READ_URI_PERMISSION',
            'Intent.FLAG_ACTIVITY_NEW_TASK',
            'Intent.FLAG_ACTIVITY_SINGLE_TOP',
        ]:
            self.assertIn(required, creator)
        add_fn = creator[creator.index('fun createAddToChat('):creator.index('fun createLongScreenshotIntent(')]
        self.assertNotIn('FLAG_GRANT_WRITE_URI_PERMISSION', add_fn)
        self.assertNotIn('FLAG_ACTIVITY_CLEAR_TASK', add_fn)

        policy = read(STAGED, SYSUI + 'src/com/android/systemui/screenshot/policy/ScreenshotPolicy.kt')
        self.assertIn('AlphaScreenshotActionPolicy.isChatOverlayTask(it.topActivity?.packageName)', policy)
        self.assertIn('AlphaScreenshotActionPolicy.isChatOverlayTask(it.componentName?.packageName)', policy)

        sci = read(STAGED, WINDOW + 'ScreenCaptureInternal.java')
        self.assertIn('public T addExcludeLayers(@Nullable SurfaceControl[] extraExcludeLayers)', sci)
        self.assertIn('System.arraycopy(mExcludeLayers, 0, merged, 0, mExcludeLayers.length);', sci)

        wms = read(STAGED, WM + 'WindowManagerService.java')
        self.assertIn('AlphaScreenshotExclusionPolicy.shouldExcludeWindow(', wms)
        self.assertIn('AlphaScreenshotExclusionPolicy.isUnderlyingAppWindow(', wms)
        self.assertIn('new SurfaceControl(', wms)
        self.assertIn('WindowManagerService.alphaScreenshotExclude', wms)
        self.assertIn('captureArgs.mUid == -1', wms)
        self.assertIn('builder.addExcludeLayers(alphaExcluded.toArray(new SurfaceControl[0]))', wms)
        self.assertNotIn('builder.setExcludeLayers(alphaExcluded', wms)
        self.assertIn('final ArrayList<SurfaceControl> alphaExcluded = new ArrayList<>();', wms)
        self.assertIn('if (releaseCaptured && layerCaptureArgs != null)', wms)
        self.assertIn('alphaExcluded.get(i).release();', wms)
        self.assertIn('if (releaseCaptured && captureArgs != null)', wms)
        self.assertIn('layerCaptureArgs.release();', wms)
        self.assertNotIn('captureArgs.mExcludeLayers', wms)

    def test_java_policies_compile_against_android_api36_and_pass_exhaustive_matrix(self):
        self.assertTrue(API.exists(), 'Android API 36 SDK required; no silent skip')
        with tempfile.TemporaryDirectory(prefix='alpha-screenshot-policy-') as directory:
            tmp = Path(directory)
            harness = tmp / 'PolicyTest.java'
            harness.write_text('''
import android.view.WindowManager;
import com.android.server.wm.AlphaScreenshotExclusionPolicy;
import com.android.systemui.screenshot.AlphaScreenshotActionPolicy;

public class PolicyTest {
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) {
        String overlay = AlphaScreenshotActionPolicy.PACKAGE_OVERLAY;
        String assistant = AlphaScreenshotActionPolicy.PACKAGE_ASSISTANT;
        String core = AlphaScreenshotActionPolicy.PACKAGE_CORE;

        check(AlphaScreenshotActionPolicy.isChatOverlayTask(overlay), "overlay is chat overlay task");
        check(!AlphaScreenshotActionPolicy.isChatOverlayTask(assistant), "assistant is not overlay task");
        check(!AlphaScreenshotActionPolicy.isChatOverlayTask(core), "core is not overlay task");
        check(!AlphaScreenshotActionPolicy.isChatOverlayTask("com.android.chrome"), "chrome is not overlay task");
        check(!AlphaScreenshotActionPolicy.isChatOverlayTask(null), "null is not overlay task");

        check(AlphaScreenshotActionPolicy.isChatOnlyScreenshot(overlay), "overlay is chat-only");
        check(AlphaScreenshotActionPolicy.isChatOnlyScreenshot(assistant), "assistant is chat-only");
        check(!AlphaScreenshotActionPolicy.isChatOnlyScreenshot(core), "core home/browser is allowed");
        check(!AlphaScreenshotActionPolicy.isChatOnlyScreenshot("com.android.chrome"), "chrome is allowed");
        check(!AlphaScreenshotActionPolicy.isChatOnlyScreenshot(""), "empty source is allowed");

        check(AlphaScreenshotActionPolicy.targetPriority(overlay) == 0, "overlay priority 0");
        check(AlphaScreenshotActionPolicy.targetPriority(assistant) == 1, "assistant priority 1");
        check(AlphaScreenshotActionPolicy.targetPriority(core) == 2, "core priority 2");
        check(AlphaScreenshotActionPolicy.targetPriority("com.evil.clone") == -1, "unknown priority -1");
        check(AlphaScreenshotActionPolicy.targetPriority(null) == -1, "null priority -1");

        check(AlphaScreenshotActionPolicy.isCallablePermission(null), "null permission callable");
        check(AlphaScreenshotActionPolicy.isCallablePermission(""), "empty permission callable");
        check(AlphaScreenshotActionPolicy.isCallablePermission("android.permission.STATUS_BAR_SERVICE"), "status bar perm callable");
        check(!AlphaScreenshotActionPolicy.isCallablePermission("ai.alphacompute.permission.AGENT_IPC"), "agent ipc not callable by SystemUI");

        for (int mask = 0; mask < 128; mask++) {
            boolean enabled = (mask & 1) != 0;
            boolean actEnabled = (mask & 2) != 0;
            boolean exported = (mask & 4) != 0;
            boolean appEnabled = (mask & 8) != 0;
            boolean systemApp = (mask & 16) != 0;
            boolean suspended = (mask & 32) != 0;
            boolean validPkg = (mask & 64) != 0;
            boolean expected = enabled && actEnabled && exported && appEnabled && systemApp && !suspended && validPkg;
            boolean actual = AlphaScreenshotActionPolicy.isAdmittedTarget(
                    enabled, 0, "com.android.chrome",
                    validPkg ? overlay : "com.evil.fake",
                    "ai.alphacompute.os.overlay.AlphaAssistSheetActivity",
                    actEnabled, exported, null, appEnabled, systemApp, suspended);
            check(actual == expected, "matrix mask " + mask);
        }

        check(!AlphaScreenshotActionPolicy.isAdmittedTarget(
                true, -1, "com.android.chrome", overlay, "Activity", true, true, null, true, true, false), "negative user rejected");
        check(!AlphaScreenshotActionPolicy.isAdmittedTarget(
                true, 0, assistant, overlay, "Activity", true, true, null, true, true, false), "chat-only source rejected");
        check(!AlphaScreenshotActionPolicy.isAdmittedTarget(
                true, 0, "com.android.chrome", overlay, "", true, true, null, true, true, false), "blank class rejected");
        check(!AlphaScreenshotActionPolicy.isAdmittedTarget(
                true, 0, "com.android.chrome", core, "Intake", true, true, "ai.alphacompute.permission.AGENT_IPC", true, true, false), "signature perm rejected");
        check(AlphaScreenshotActionPolicy.isAdmittedTarget(
                true, 10, "com.android.chrome", core, "ai.alphacompute.alphaphone.AlphaScreenshotIntakeActivity", true, true, null, true, true, false), "secondary user core admitted");

        check(AlphaScreenshotExclusionPolicy.FIRST_APPLICATION_WINDOW == WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW, "first app matches sdk");
        check(AlphaScreenshotExclusionPolicy.LAST_APPLICATION_WINDOW == WindowManager.LayoutParams.LAST_APPLICATION_WINDOW, "last app matches sdk");
        check(AlphaScreenshotExclusionPolicy.FIRST_SUB_WINDOW == WindowManager.LayoutParams.FIRST_SUB_WINDOW, "first sub matches sdk");
        check(AlphaScreenshotExclusionPolicy.LAST_SUB_WINDOW == WindowManager.LayoutParams.LAST_SUB_WINDOW, "last sub matches sdk");
        check(AlphaScreenshotExclusionPolicy.TYPE_WALLPAPER == WindowManager.LayoutParams.TYPE_WALLPAPER, "wallpaper matches sdk");
        check(AlphaScreenshotExclusionPolicy.TYPE_ACCESSIBILITY_OVERLAY == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, "a11y overlay matches sdk");
        check(AlphaScreenshotExclusionPolicy.TYPE_APPLICATION_OVERLAY == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, "app overlay matches sdk");

        check(AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                overlay, WindowManager.LayoutParams.TYPE_BASE_APPLICATION, true), "overlay base window excluded");
        check(AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                overlay, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, true), "overlay window excluded");
        check(!AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                overlay, WindowManager.LayoutParams.TYPE_BASE_APPLICATION, false), "invisible overlay not excluded");
        check(AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                core, AlphaScreenshotExclusionPolicy.TYPE_VOICE_INTERACTION, true), "core voice overlay excluded");
        check(AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                core, AlphaScreenshotExclusionPolicy.TYPE_VOICE_INTERACTION_STARTING, true), "core voice starting excluded");
        check(AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                core, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, true), "core floating overlay excluded");
        check(AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                core, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, true), "core a11y overlay excluded");
        check(!AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                core, WindowManager.LayoutParams.TYPE_BASE_APPLICATION, true), "core main app window NOT excluded");
        check(!AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                "com.android.chrome", WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, true), "third-party overlay NOT excluded");
        check(!AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                null, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, true), "null package NOT excluded");

        check(AlphaScreenshotExclusionPolicy.isUnderlyingAppWindow(WindowManager.LayoutParams.TYPE_BASE_APPLICATION), "base app is underlying");
        check(AlphaScreenshotExclusionPolicy.isUnderlyingAppWindow(WindowManager.LayoutParams.TYPE_APPLICATION), "app is underlying");
        check(AlphaScreenshotExclusionPolicy.isUnderlyingAppWindow(WindowManager.LayoutParams.TYPE_WALLPAPER), "wallpaper is underlying");
        check(!AlphaScreenshotExclusionPolicy.isUnderlyingAppWindow(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY), "overlay is not underlying");
        check(!AlphaScreenshotExclusionPolicy.isUnderlyingAppWindow(2000), "status bar is not underlying");

        System.out.println("PASS screenshot action and exclusion policies");
    }
}
''')
            files = [
                str(STAGED / WM / 'AlphaScreenshotExclusionPolicy.java'),
                str(STAGED / SYSUI / 'src/com/android/systemui/screenshot/AlphaScreenshotActionPolicy.java'),
                str(harness),
            ]
            subprocess.run(
                [java_binary('javac'), '--release', '17', '-classpath', str(API), '-d', directory, *files],
                check=True,
                capture_output=True,
            )
            result = subprocess.check_output(
                [java_binary('java'), '-cp', f'{directory}:{API}', 'PolicyTest'],
                text=True,
            )
            self.assertIn('PASS screenshot action and exclusion policies', result)

    def test_require_enforced_under_optimize_flag(self):
        with self.assertRaisesRegex(RuntimeError, 'unconditional guard'):
            require(False, 'unconditional guard')


if __name__ == '__main__':
    unittest.main(verbosity=2)
